package org.viptv.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.viptv.app.connection.*
import org.viptv.app.features.player.TvSkipKind
import org.viptv.app.features.player.TvSkipRange
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class LateDetailPlaybackTest {
    private val origin = MetadataOrigin("stremio", "addon:7", "a".repeat(32))
    private val series = Card(MediaIdentity("tt1234567", "series", emptyList()), metadata = CardMetadata(), provider_id = "addon:7", title = "Series",
        badges = emptyList(), metadata_origin = origin)
    private fun Card.episode(number: Long) = copy(identity = MediaIdentity("tt1234567:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        parent_identity = identity, title = "Episode $number")
    private fun Card.detail(minutes: Long?) = DetailSnapshot(this, episodes = listOf(episode(10), episode(11)).map { it.copy(metadata = CardMetadata(runtime_minutes = minutes)) })
    private val continued = series.episode(11).copy(title = "Series", progress = 0.2)

    private val enriched = series.copy(identity = series.identity.copy(ids = listOf(ExternalId("tmdb", "99"))))
    private val delegated = enriched.copy(provider_id = "addon:8", metadata_origin = MetadataOrigin("stremio", "addon:8", "b".repeat(32)))
    private val credits = listOf(TvSkipRange(80_000, 100_000, TvSkipKind.Credits))
    private val rows = listOf(SourceCandidate("plain", "addon:7", "Plain", quality_height = 720), SourceCandidate("best", "addon:7", "Best", quality_height = 2160))

    private inner class Device(fixture: LocalSetupFixture, private val answer: DetailSnapshot) : LocalConnection by fixture.local {
        val details = CompletableDeferred<Unit>()
        val saved = EngineRequests<Pair<Long?, Long>>()
        @Volatile var searching: CompletableDeferred<Unit>? = null
        override suspend fun detail(profile: String, card: Card, offset: Int): DetailSnapshot { details.await(); return answer }
        override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
            searching?.await()
            return SourcesOutcome(rows).also(publish)
        }
        override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources {
            val ranked = sources.sortedByDescending { it.quality_height }
            return RankedSources(ranked, interimSourceGroups(ranked), bestMatchFullyMatches = true)
        }
        override suspend fun openSource(id: String) = PlaybackInput(id, "https://media.example/$id.mp4", profileId = "owner")
        override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) {
            saved += card.identity.episode?.episode to positionMillis
        }
    }

    private inner class Run(val controller: ApplicationController, val device: Device, val input: PlaybackInput) {
        val state get() = controller.state.value
        fun at(positionMillis: Long) = controller.observePlaybackFor(input, PlayerFact.Progress(positionMillis, 100_000))
        suspend fun saved(): Pair<Long?, Long>? { controller.progressJob?.join(); return device.saved.snapshot().lastOrNull() }
    }

    private fun watching(minutes: Long? = null, check: suspend Run.() -> Unit) {
        val wrong = listOf("an enriched parent" to enriched, "another origin" to delegated).flatMap { (answer, item) ->
            listOf("ask", "best").mapNotNull { selection ->
                runCatching { watch(item.detail(minutes), selection, check) }.exceptionOrNull()?.let { "$answer, $selection: ${it.message}" }
            }
        }
        if (wrong.isNotEmpty()) fail(wrong.joinToString("\n"))
    }

    private fun watch(answer: DetailSnapshot, selection: String, check: suspend Run.() -> Unit) = runBlocking {
        val fixture = LocalSetupFixture()
        val device = Device(fixture, answer)
        val controller = fixture.controller { device }
        controller.local = device
        controller.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "owner", localMode = true,
            preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = selection)))
        try {
            controller.playTitle(continued)
            if (selection == "ask") {
                awaitState(what = "the source list") { controller.state.value.run { screen == Screen.Sources && !findingSources && sources.size == 2 } }
                controller.playSource(rows.last())
            }
            awaitState(what = "playback") { controller.state.value.run { screen == Screen.Player && playback != null } }
            val run = Run(controller, device, requireNotNull(controller.state.value.playback))
            controller.observePlaybackFor(run.input, PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted))
            awaitState(what = "the segment lookup") { controller.playbackSegmentsJob != null }
            controller.playbackSegmentsJob?.join()
            controller.updateState { it.copy(playbackSegments = PlaybackSegments(run.input, credits)) }
            val before = run.state.currentPlayback()
            assertSame(run.input, before.input)
            device.details.complete(Unit)
            awaitState(what = "the late detail answer") { run.state.detail?.item?.identity == answer.item.identity }
            assertNotEquals(cardLookupKey(continued), run.state.sourceTitle?.let(::cardLookupKey), "The answer must change the lookup key")
            run.check()
        } finally { fixture.close(controller) }
    }

    @Test fun aLateDetailAnswerKeepsSavingProgress() = watching {
        at(40_000)
        controller.saveProgress(completed = false)
        assertEquals(11L to 40_000L, saved())
    }

    @Test fun leavingAfterALateDetailAnswerSavesThePosition() = watching {
        at(50_000)
        controller.closePlayer()
        assertEquals(11L to 50_000L, saved())
    }

    @Test fun leavingInTheCreditsAfterALateDetailAnswerFinishesTheEpisode() = watching {
        at(85_000)
        controller.closePlayer()
        assertEquals(11L to 100_000L, saved())
    }

    @Test fun theEndAfterALateDetailAnswerFinishesTheEpisode() = watching {
        at(99_000)
        controller.observePlaybackFor(input, PlayerFact.Status("Ended"))
        assertEquals(11L to 100_000L, saved())
    }

    @Test fun aLateDetailAnswerKeepsTheVideoAndItsSegments() = watching {
        val current = state.currentPlayback()
        assertSame(input, current.input, "the video")
        assertEquals(credits, current.segments, "the skip segments")
        assertEquals(input.owner, current.key, "the player keeps its state")
    }

    @Test fun aLateDetailAnswerNeverBringsTheOpeningScreenBack() = watching {
        device.searching = CompletableDeferred()
        controller.chooseAnotherSource()
        controller.retryPlayerSources()
        assertTrue(state.findingSources)
        assertNull(state.startup, "the opening screen over the playing video")
    }

    @Test fun aStandInClipIsRefusedOnceALateDetailAnswerBringsTheRuntime() = watching(minutes = 24) {
        controller.observePlaybackFor(input, PlayerFact.Progress(30_000, 30_000))
        assertNotNull(controller.refusedPlayback(), "the clip is refused")
        controller.closePlayer()
        assertNull(saved(), "a clip's progress")
    }
}
