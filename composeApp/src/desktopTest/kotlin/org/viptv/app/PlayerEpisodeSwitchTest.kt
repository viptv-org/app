package org.viptv.app

import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import org.viptv.app.downloads.*
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.viptv.app.connection.*
import org.viptv.app.player.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class PlayerEpisodeSwitchTest {
    private val series = Card(MediaIdentity("series", "series", emptyList()), provider_id = "test", title = "Series", badges = emptyList())
    private fun episode(number: Long) = series.copy(identity = MediaIdentity("episode-$number", "series", emptyList(),
        EpisodeCoordinates("aired", 1, number)), parent_identity = series.identity, title = "Episode $number", direct_play = true)
    private val second = episode(2)
    private val source = SourceCandidate("episode-2-release", "test", "Episode two release")
    private val old = PlaybackInput("old", "file:///old.mp4", profileId = "default")
    private fun setup(fixture: LocalSetupFixture, downloads: Downloads? = null, subtitleBytes: ByteArray? = null, open: suspend (String) -> PlaybackInput): ApplicationController {
        val device = object : LocalConnection by fixture.local {
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome =
                SourcesOutcome(listOf(source))
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources =
                RankedSources(sources)
            override suspend fun openSource(id: String): PlaybackInput = open(id)
            override suspend fun subtitleContent(id: String, input: PlaybackInput): ByteArray =
                subtitleBytes ?: fixture.local.subtitleContent(id, input)
        }
        return ApplicationController(fixture.scope, fixture.store, localFactory = { device }, downloads = downloads).also {
            it.local = device
            it.mutable.value = ApplicationState(screen = Screen.Player, selectedProfile = "default", localMode = true,
                playback = old, playingSource = SourceCandidate("episode-1-release", "test", "First release"), sourceTitle = episode(1), detail = DetailSnapshot(series, episodes = listOf(episode(1), second)),
                preferences = PreferencesSnapshot())
        }
    }

    @Test fun cancellationFencesLateAdmissionAndLeavesCurrentPicture() {
        val fixture = LocalSetupFixture()
        val resolve = CompletableDeferred<PlaybackInput>()
        var count = 0
        val controller = setup(fixture) { count++; withContext(NonCancellable) { resolve.await() } }
        try {
            fixture.clock.act { controller.choosePlayerEpisode(second) }
            assertSame(old, controller.state.value.playback)
            assertEquals(EpisodeSwitchPhase.Opening, controller.episodeSwitch.value?.phase)
            fixture.clock.act { controller.choosePlayerEpisode(second) }
            assertEquals(1, count)
            fixture.clock.act {
                controller.cancelEpisodeSwitch()
                resolve.complete(PlaybackInput("late", "file:///late.mp4", profileId = "default"))
            }
            assertNull(controller.episodeSwitch.value)
            assertSame(old, controller.state.value.playback)
            assertEquals("episode-1", controller.state.value.sourceTitle?.identity?.id)
        } finally { fixture.close(controller) }
    }

    @Test fun aFailedAdmissionKeepsTheOldPlaybackAndTheSameRowCanRetry() {
        val fixture = LocalSetupFixture()
        var count = 0
        val controller = setup(fixture) {
            if (++count == 1) error("Unavailable")
            PlaybackInput("second", "file:///new.mp4", profileId = "default")
        }
        try {
            fixture.clock.act { controller.choosePlayerEpisode(second) }
            assertEquals(EpisodeSwitchPhase.Failed, controller.episodeSwitch.value?.phase)
            assertSame(old, controller.state.value.playback)
            fixture.clock.act { controller.choosePlayerEpisode(second) }
            assertEquals(EpisodeSwitchPhase.Starting, controller.episodeSwitch.value?.phase)
            assertEquals("episode-2", controller.state.value.sourceTitle?.identity?.id)
            val secondPlayback = assertNotNull(controller.state.value.playback)
            assertEquals("second", secondPlayback.id)
            fixture.clock.act {
                controller.observePlaybackFor(secondPlayback, PlayerFact.Presentation(org.viptv.app.player.PresentationProof.DesktopDrawCompleted))
            }
            assertNull(controller.episodeSwitch.value)
            assertEquals(2, count)
        } finally { fixture.close(controller) }
    }

    @Test fun aPickedEpisodePlaysWhateverTheOldOneDid() {
        val before = mapOf<String, ApplicationController.() -> Unit>(
            "playing" to {},
            "paused" to { setPlaybackPaused(true) },
            "ended" to { observePlaybackFor(old, PlayerFact.Status("Ended")) },
        )
        for ((what, stop) in before) for (asks in listOf(false, true)) {
            val fixture = LocalSetupFixture()
            val controller = setup(fixture) { id -> PlaybackInput(id, "file:///$id.mp4", profileId = "default") }
            try {
                fixture.clock.act {
                    controller.updateState { it.copy(preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = if (asks) "ask" else "best"))) }
                    controller.observePlaybackFor(old, PlayerFact.Progress(36_500, 120_000))
                    controller.stop()
                }
                fixture.clock.act { controller.choosePlayerEpisode(second.copy(direct_play = !asks)) }
                if (asks) {
                    assertEquals(EpisodeSwitchPhase.Choosing, controller.episodeSwitch.value?.phase, what)
                    fixture.clock.act { controller.pickEpisodeSource(source) }
                }
                assertEquals("episode-2-release", controller.state.value.playback?.id, what)
                assertFalse(controller.state.value.paused, "$what, asks for the source: $asks")
            } finally { fixture.close(controller) }
        }
    }

    @Test fun aPausedEpisodeIsStillPausedWhenThePickedOneFails() {
        val fixture = LocalSetupFixture()
        val controller = setup(fixture) { id -> PlaybackInput(id, "file:///$id.mp4", profileId = "default") }
        try {
            fixture.clock.act {
                controller.observePlaybackFor(old, PlayerFact.Progress(36_500, 120_000))
                controller.setPlaybackPaused(true)
                controller.choosePlayerEpisode(second)
            }
            val attempted = assertNotNull(controller.state.value.playback)
            fixture.clock.act { controller.observePlaybackFor(attempted, PlayerFact.Failed) }
            assertSame(old, controller.state.value.playback)
            assertTrue(controller.state.value.paused)
        } finally { fixture.close(controller) }
    }

    @Test fun aDecoderFailureBeforePresentationReopensThePreviousEpisodeAtItsPlace() {
        val fixture = LocalSetupFixture()
        val controller = setup(fixture) { id -> PlaybackInput(id, "file:///$id.mp4", profileId = "default") }
        try {
            fixture.clock.act {
                controller.observePlaybackFor(old, PlayerFact.Progress(36_500, 120_000))
                controller.choosePlayerEpisode(second)
            }
            val attempted = assertNotNull(controller.state.value.playback)
            assertEquals("episode-2-release", attempted.id)
            fixture.clock.act { controller.observePlaybackFor(attempted, PlayerFact.Failed) }
            val restored = assertNotNull(controller.state.value.playback)
            assertSame(old, restored)
            assertEquals(36_500L, restored.positionMillis)
            assertEquals(EpisodeSwitchPhase.Failed, controller.episodeSwitch.value?.phase)
            assertTrue(restored.viewing.returnToEpisodePicker)
        } finally { fixture.close(controller) }
    }

    @Test fun backAfterAdmissionWhileProgressIsStillSavingLeavesTheOldEpisodeInPlace() {
        val fixture = LocalSetupFixture()
        val saved = CompletableDeferred<Unit>()
        val admitted = CompletableDeferred<Unit>()
        val controller = setup(fixture) {
            admitted.complete(Unit)
            PlaybackInput("candidate", "file:///candidate.mp4", profileId = "default")
        }
        try {
            fixture.clock.act {
                controller.progressJob = fixture.scope.launch { saved.await() }
                controller.choosePlayerEpisode(second)
            }
            assertTrue(admitted.isCompleted)
            assertEquals(EpisodeSwitchPhase.Opening, controller.episodeSwitch.value?.phase)
            assertSame(old, controller.state.value.playback)
            assertEquals("episode-1", controller.state.value.sourceTitle?.identity?.id)
            fixture.clock.act { controller.cancelEpisodeSwitch(); saved.complete(Unit) }
            assertSame(old, controller.state.value.playback)
            assertNull(controller.episodeSwitch.value)
            assertEquals(Screen.Player, controller.state.value.screen)
        } finally { fixture.close(controller) }
    }

    @Test fun backDuringDecoderStartupRestoresThePriorInputAndFencesLatePresentation() {
        val fixture = LocalSetupFixture()
        val controller = setup(fixture) { id -> PlaybackInput(id, "file:///$id.mp4", profileId = "default") }
        try {
            fixture.clock.act { controller.choosePlayerEpisode(second) }
            val superseded = assertNotNull(controller.state.value.playback)
            assertEquals(EpisodeSwitchPhase.Starting, controller.episodeSwitch.value?.phase)
            fixture.clock.act {
                controller.cancelEpisodeSwitch()
                controller.observePlaybackFor(superseded, PlayerFact.Presentation(org.viptv.app.player.PresentationProof.DesktopDrawCompleted))
            }
            assertSame(old, controller.state.value.playback)
            assertNull(controller.episodeSwitch.value)
            assertNull(controller.state.value.presentation)
        } finally { fixture.close(controller) }
    }

    @Test fun delayedRenewalCannotCommitRejectedRendererFactsToThePreviousEpisode() {
        val fixture = LocalSetupFixture()
        val renewing = CompletableDeferred<Unit>()
        val renewal = CompletableDeferred<Unit>()
        val remote = RemoteConnection("https://watch.example", fixture.store, fixture.clock.server { request ->
            if (request.url.encodedPath == "/api/playback/old/heartbeat") { renewing.complete(Unit); renewal.await() }
            respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }, browserMode = false)
        val controller = setup(fixture) { id -> PlaybackInput(id, "file:///$id.mp4", profileId = "default") }
        val dub = PlaybackTrack(2, "Japanese", true, "ja")
        val subtitle = PlaybackTrack(5, "Full Subtitles", true, "en")
        try {
            fixture.clock.act {
                controller.connection = remote
                controller.remotePlayback = RemotePlaybackLease(old, 20, remote)
                old.reportTimingTracks(PlaybackTracks(listOf(dub), listOf(subtitle)))
                controller.observePlaybackFor(old, PlayerFact.Progress(36_500, 120_000))
                controller.choosePlayerEpisode(second)
            }
            val rejected = assertNotNull(controller.state.value.playback)
            fixture.clock.act { controller.observePlaybackFor(rejected, PlayerFact.Failed) }
            assertTrue(renewing.isCompleted)
            assertEquals("episode-1", controller.state.value.sourceTitle?.identity?.id)
            assertNull(controller.state.value.playback)
            fixture.clock.act {
                controller.observePlaybackFor(rejected, PlayerFact.Presentation(org.viptv.app.player.PresentationProof.DesktopDrawCompleted))
                controller.observePlaybackFor(rejected, PlayerFact.Progress(750, 120_000))
                renewal.complete(Unit)
            }
            assertSame(old, controller.state.value.playback)
            assertEquals(36_500L, old.positionMillis)
            assertEquals(listOf(PlayerCommand.SelectTrack(PlaybackTrackKind.Audio, 2), PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, 5)),
                old.restoredTrackCommands(PlaybackTracks(listOf(dub.copy(selected = false)), listOf(subtitle.copy(selected = false)))))
            assertNull(controller.state.value.presentation)
        } finally { fixture.close(controller); remote.close() }
    }

    @Test fun closingDuringAnUnconfirmedEpisodeWaitsForBothLeaseReleases() {
        val fixture = LocalSetupFixture()
        val parkedDelete = CompletableDeferred<Unit>()
        val currentDelete = CompletableDeferred<Unit>()
        val requests = EngineRequests<String>()
        val remote = RemoteConnection("https://watch.example", fixture.store, fixture.clock.server { request ->
            if (request.method == HttpMethod.Delete) {
                requests += request.url.encodedPath
                when (request.url.encodedPath) {
                    "/api/playback/old" -> parkedDelete.await()
                    "/api/playback/candidate" -> currentDelete.await()
                }
            }
            respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }, browserMode = false)
        val controller = setup(fixture) { id -> PlaybackInput(id, "file:///$id.mp4", profileId = "default") }
        val candidate = PlaybackInput("candidate", "https://media.example/candidate.m3u8", profileId = "default")
        var exited = false
        try {
            fixture.clock.act {
                controller.connection = remote
                controller.episodeRollback = EpisodeSwitchRollback(controller.state.value, second, candidate.id, 36_500,
                    RemotePlaybackLease(old, 20, remote))
                controller.remotePlayback = RemotePlaybackLease(candidate, 20, remote)
                controller.mutable.value = controller.state.value.copy(playback = candidate, sourceTitle = second)
                fixture.scope.launch { controller.closeForExit(5_000) { exited = true } }
            }
            assertEquals(setOf("/api/playback/old", "/api/playback/candidate"), requests.snapshot().toSet())
            assertFalse(exited)
            fixture.clock.act { currentDelete.complete(Unit) }
            assertFalse(exited)
            fixture.clock.act { parkedDelete.complete(Unit) }
            assertTrue(exited)
        } finally { fixture.close(controller); remote.close() }
    }

    @Test fun failedParkedRenewalRestoresUnambiguousTrackChoicesOnTheReopenedSource() {
        val fixture = LocalSetupFixture()
        val remote = RemoteConnection("https://watch.example", fixture.store, fixture.clock.server { request ->
            respond("{}", if (request.url.encodedPath.endsWith("/heartbeat")) io.ktor.http.HttpStatusCode.Gone else io.ktor.http.HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, "application/json"))
        }, browserMode = false)
        val controller = setup(fixture) { id -> PlaybackInput(id, "file:///$id.mp4", profileId = "default") }
        val dub = PlaybackTrack(2, "Japanese", true, "ja")
        val subtitle = PlaybackTrack(5, "Full Subtitles", true, "en")
        try {
            fixture.clock.act {
                controller.connection = remote
                controller.remotePlayback = RemotePlaybackLease(old, 20, remote)
                old.reportTimingTracks(PlaybackTracks(listOf(dub), listOf(subtitle)))
                controller.choosePlayerEpisode(second)
            }
            val rejected = assertNotNull(controller.state.value.playback)
            fixture.clock.act { controller.observePlaybackFor(rejected, PlayerFact.Failed) }
            val fresh = assertNotNull(controller.state.value.playback)
            assertNotSame(old, fresh)
            assertEquals("episode-1-release", fresh.id)
            assertEquals(listOf(PlayerCommand.SelectTrack(PlaybackTrackKind.Audio, 7), PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, 9)),
                fresh.restoredTrackCommands(PlaybackTracks(listOf(dub.copy(id = 7, selected = false)), listOf(subtitle.copy(id = 9, selected = false)))))
        } finally { fixture.close(controller); remote.close() }
    }

    @Test fun failedParkedRenewalRevalidatesProviderContentBeforeRestoringTheRelease() {
        val fixture = LocalSetupFixture()
        val original = "canonical caption".encodeToByteArray()
        val previousCaption = SubtitleCandidate("old-caption", "provider", "en", "Full")
        val nextCaption = previousCaption.copy(id = "new-caption")
        val originalInput = PlaybackInput("original", "file:///old.mp4", profileId = "default", providerSubtitles = listOf(previousCaption),
            subtitleContent = { original })
        val remote = RemoteConnection("https://watch.example", fixture.store, fixture.clock.server { request ->
            respond("{}", if (request.url.encodedPath.endsWith("/heartbeat")) io.ktor.http.HttpStatusCode.Gone else io.ktor.http.HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, "application/json"))
        }, browserMode = false)
        val controller = setup(fixture, subtitleBytes = original) { id -> PlaybackInput(id, "file:///$id.mp4", profileId = "default") }
        val dub = PlaybackTrack(5, "Japanese", true, "ja", timingIdentity = "exact:fixture-japanese")
        try {
            fixture.clock.act {
                val state = controller.state.value
                controller.mutable.value = state.copy(playback = originalInput)
                originalInput.timingRelease = playbackTimingRelease("default", episode(1), assertNotNull(state.playingSource))
                originalInput.stableFileTracks = true
                originalInput.loadProviderSubtitle(previousCaption.id)
                originalInput.reportTimingTracks(PlaybackTracks(listOf(dub), originalInput.providerTracks(previousCaption.id)))
                originalInput.subtitleSync.manualDelay(-200_000)
                originalInput.subtitleSync.subtitleTimeUs(2_000_000)
                controller.connection = remote
                controller.remotePlayback = RemotePlaybackLease(originalInput, 20, remote)
                controller.choosePlayerEpisode(second)
            }
            val rejected = assertNotNull(controller.state.value.playback)
            fixture.clock.act { controller.observePlaybackFor(rejected, PlayerFact.Failed) }
            val fresh = assertNotNull(controller.state.value.playback)
            assertNotSame(originalInput, fresh)
            fresh.updateProviderSubtitles(listOf(nextCaption))
            fresh.reportTimingTracks(PlaybackTracks(listOf(dub.copy(id = 8)), fresh.providerTracks(null)))
            fixture.clock.act {
                val command = assertNotNull(fresh.restoreProviderCommand())
                assertEquals(fresh.providerTrackId(nextCaption.id), command.id)
                assertContentEquals(original, fresh.loadProviderSubtitle(nextCaption.id, assertNotNull(command.providerRestore)))
                fresh.reportTimingTracks(PlaybackTracks(listOf(dub.copy(id = 8)), fresh.providerTracks(nextCaption.id)))
                fresh.subtitleSync.subtitleTimeUs(2_000_000)
            }
            assertEquals(-200_000L, fresh.subtitleSync.ui.value.appliedUs)
        } finally { fixture.close(controller); remote.close() }
    }

    @Test fun rejectingADownloadedReplacementClearsItsPlayingMarker() {
        for (failure in listOf(false, true)) {
            val fixture = LocalSetupFixture()
            val record = DownloadRecord(downloadId("default", second), "default", second, state = DownloadState.Completed,
                bytesDone = 10, bytesTotal = 10, url = "https://media.example/local.mp4", addedAtMillis = 1)
            val files = MemoryDownloadFiles().apply {
                write(record.fileName, ByteArray(10))
                writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(record))))
            }
            val client = fixture.clock.server { respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json")) }
            val engine = DownloadEngine(files, client, MutableStateFlow(DownloadNetwork.Unmetered), fixture.scope,
                clock = { FakeDownloads.NOW })
            val controller = setup(fixture, engine) { id -> PlaybackInput(id, "https://media.example/$id.mp4", profileId = "default") }
            try {
                fixture.clock.act { controller.choosePlayerEpisode(second) }
                val candidate = assertNotNull(controller.state.value.playback)
                assertEquals(record.id, engine.playingId)
                fixture.clock.act {
                    if (failure) controller.observePlaybackFor(candidate, PlayerFact.Failed) else controller.cancelEpisodeSwitch()
                }
                assertNull(engine.playingId)
                assertSame(old, controller.state.value.playback)
            } finally { fixture.close(controller); client.close() }
        }
    }

}
