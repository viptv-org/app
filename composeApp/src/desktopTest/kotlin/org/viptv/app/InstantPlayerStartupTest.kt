package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.viptv.app.connection.DeviceCapability
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.RankingContext
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.SourcesOutcome
import org.viptv.app.connection.configureTransport
import org.viptv.app.connection.interimSourceGroups
import org.viptv.app.connection.openPlayback
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.PlaybackLeaseOpener
import org.viptv.app.state.Screen
import org.viptv.app.state.SourceMemoryBook
import org.viptv.app.state.SourceMemoryStore
import org.viptv.app.state.StartupStage
import org.viptv.app.state.answering
import org.viptv.app.state.chooseSource
import org.viptv.app.state.closePlayer
import org.viptv.app.state.navigateBack
import org.viptv.app.state.observePlaybackFor
import org.viptv.app.state.playLive
import org.viptv.app.state.playSource
import org.viptv.app.state.playTitle
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.LiveChannel
import org.viptv.engine.wire.LivePage
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.MetadataOrigin
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InstantPlayerStartupTest {
    private val origin = MetadataOrigin("stremio", "addon:21", "2ed4f1b83f8ca47b35d2dbd6f579fa92")
    private val show = Card(
        MediaIdentity("tt5607616", "series", emptyList()),
        provider_id = "addon:21",
        title = "Fixture Show",
        logo = "https://art.example/show-logo.png",
        badges = emptyList(),
        metadata_origin = origin,
    )
    private val episode = show.copy(
        identity = MediaIdentity("tt5607616:1:2", "series", emptyList(), EpisodeCoordinates("aired", 1, 2)),
        parent_identity = show.identity,
        title = "Episode 2",
        progress = 0.25,
    )
    private val unscopedResume = Card(
        episode.identity,
        provider_id = "library",
        title = "Fixture Show",
        badges = emptyList(),
        progress = 0.25,
        parent_identity = MediaIdentity("tt5607616", "series", emptyList()),
    )
    private val directMovie = Card(
        MediaIdentity("direct-1", "movie", emptyList()),
        provider_id = "xtream:1",
        title = "Direct Film",
        badges = emptyList(),
        direct_play = true,
    )
    private val detail = DetailSnapshot(show, episodes = listOf(episode))
    private val sourceA = SourceCandidate("source-a", "addon:1", "Torrentio 1080p", quality_height = 1080)
    private val sourceB = SourceCandidate("source-b", "addon:2", "MediaFusion 720p", quality_height = 720)
    private val liveCard = Card(
        MediaIdentity("live-1", "live", emptyList()),
        provider_id = "m3u:1",
        title = "News HD",
        logo = "https://art.example/news-logo.png",
        badges = emptyList(),
    )
    private val liveChannel = LiveChannel("live-1", "m3u:1", liveCard)
    private val liveSource = SourceCandidate("live-stream-1", "m3u:1", "News 1080p")

    private class MemoryStore(var raw: String? = null) : SourceMemoryStore {
        override fun read(): String? = raw
        override fun write(value: String) { raw = value }
    }

    private inner class LocalHarness(
        val detailGate: CompletableDeferred<Unit> = CompletableDeferred(Unit),
        val firstBatchGate: CompletableDeferred<Unit> = CompletableDeferred(Unit),
        val finishDiscoveryGate: CompletableDeferred<Unit> = CompletableDeferred(Unit),
        val openGate: CompletableDeferred<Unit> = CompletableDeferred(Unit),
        val firstBatch: List<SourceCandidate> = listOf(sourceA, sourceB),
        val finalBatch: List<SourceCandidate> = listOf(sourceA, sourceB),
        val fullyMatchOnFirst: Boolean = false,
        val failDetails: Boolean = false,
        val liveSourcesList: List<SourceCandidate> = listOf(liveSource),
        val liveSourcesGate: CompletableDeferred<Unit> = CompletableDeferred(Unit),
    ) {
        val fixture = LocalSetupFixture()
        val detailStarted = CompletableDeferred<Unit>()
        val discoveryStarted = CompletableDeferred<Unit>()
        val openStarted = CompletableDeferred<Unit>()
        val opened = RecordedList<String>()

        val device = object : LocalConnection by fixture.local {
            override suspend fun detail(profile: String, card: Card, offset: Int): DetailSnapshot {
                detailStarted.complete(Unit)
                detailGate.await()
                if (failDetails) throw org.viptv.app.connection.LocalFailure("Title unavailable")
                return if (card.identity.kind == "movie") DetailSnapshot(card, episodes = emptyList()) else detail
            }

            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                discoveryStarted.complete(Unit)
                firstBatchGate.await()
                if (firstBatch.isNotEmpty()) publish(SourcesOutcome(firstBatch))
                finishDiscoveryGate.await()
                if (finalBatch != firstBatch) publish(SourcesOutcome(finalBatch))
                return SourcesOutcome(finalBatch)
            }

            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources {
                val ordered = sources.sortedByDescending { it.quality_height }
                return RankedSources(ordered, interimSourceGroups(ordered), bestMatchFullyMatches = fullyMatchOnFirst && ordered.isNotEmpty())
            }

            override suspend fun liveSources(profile: String, channel: String): List<SourceCandidate> {
                discoveryStarted.complete(Unit)
                liveSourcesGate.await()
                return liveSourcesList
            }

            override suspend fun openSource(id: String): PlaybackInput {
                opened += id
                openStarted.complete(Unit)
                openGate.await()
                val live = id == liveSource.id
                return PlaybackInput("play-$id", "https://media.example/$id.mp4", profileId = "owner", live = live)
            }
        }

        fun controller(
            screen: Screen = Screen.Home,
            selection: String = "best",
            withDetail: DetailSnapshot? = null,
        ): ApplicationController = ApplicationController(fixture.scope, fixture.store, localFactory = { device }).also { controller ->
            controller.local = device
            controller.sourceMemory = SourceMemoryBook(MemoryStore())
            controller.capability = { DeviceCapability(maxHeight = 1080) }
            controller.bestMatchGraceMillis = 60_000
            controller.bestMatchCapMillis = 60_000
            controller.mutable.value = ApplicationState(
                screen = screen,
                selectedProfile = "owner",
                localMode = true,
                detail = withDetail,
                detailReturnScreen = screen,
                livePage = LivePage(listOf(liveChannel), emptyList(), emptyList(), complete = true, availability = Availability.AVAILABLE),
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = selection)),
            ).answering(Screen.Live)
        }

        fun close(controller: ApplicationController) {
            detailGate.complete(Unit)
            firstBatchGate.complete(Unit)
            finishDiscoveryGate.complete(Unit)
            openGate.complete(Unit)
            liveSourcesGate.complete(Unit)
            fixture.close(controller)
        }
    }

    @Test fun bestMatchContinueWatchingEntersPlayerOnFrameOneAndAdvancesThroughEveryRealStage() = runBlocking<Unit> {
        val harness = LocalHarness(
            detailGate = CompletableDeferred(),
            firstBatchGate = CompletableDeferred(),
            finishDiscoveryGate = CompletableDeferred(),
            openGate = CompletableDeferred(),
        )
        val controller = harness.controller(screen = Screen.ContinueWatching, selection = "best")
        try {
            controller.playTitle(unscopedResume)

            val frameOne = controller.state.value
            assertEquals(Screen.Player, frameOne.screen, "frame 1 enters Screen.Player immediately")
            assertNull(frameOne.playback)
            assertEquals(Screen.ContinueWatching, frameOne.playerReturn)
            assertEquals(StartupStage.Discovery, frameOne.startup?.stage)
            assertEquals("Loading title details…", frameOne.startup?.status)

            harness.detailStarted.await()
            harness.detailGate.complete(Unit)
            awaitState(what = "finding sources stage") {
                controller.state.value.startup?.status == "Finding sources"
            }
            assertEquals(Screen.Player, controller.state.value.screen)
            assertNull(controller.state.value.playback)

            harness.firstBatchGate.complete(Unit)
            awaitState(what = "source count status") {
                controller.state.value.startup?.status == "Checking sources (2 found)…"
            }
            assertEquals(StartupStage.Discovery, controller.state.value.startup?.stage)

            harness.finishDiscoveryGate.complete(Unit)
            harness.openStarted.await()
            awaitState(what = "opening stage") {
                controller.state.value.startup?.stage == StartupStage.Opening
            }
            val opening = controller.state.value.startup!!
            assertEquals("Opening Torrentio 1080p…", opening.status)
            assertTrue(opening.fill > 0f)

            harness.openGate.complete(Unit)
            awaitState(what = "buffering stage") {
                controller.state.value.playback != null && controller.state.value.startup?.stage == StartupStage.Buffering
            }
            val bufferingStart = controller.state.value.startup!!
            assertEquals("Buffering…", bufferingStart.status)
            assertTrue(bufferingStart.fill > opening.fill)

            val input = requireNotNull(controller.state.value.playback)
            controller.observePlaybackFor(input, PlayerFact.Startup(0.5f))
            val midBuffer = controller.state.value.startup!!
            assertTrue(midBuffer.fill > bufferingStart.fill, "real buffered fraction moves the fill forward")

            controller.observePlaybackFor(input, PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted))
            assertNull(controller.state.value.startup, "first frame clears startup overlay")

            controller.navigateBack()
            assertEquals(Screen.Details, controller.state.value.screen, "#1492 back path opens Details once playback started")
            controller.navigateBack()
            assertEquals(Screen.ContinueWatching, controller.state.value.screen, "and Back again returns to Continue Watching")
        } finally {
            harness.close(controller)
        }
    }

    @Test fun directPlayAndRememberedSourceEnterPlayerOnFrameOneWhileManualChooseSourceOpensPicker() = runBlocking<Unit> {
        val harness = LocalHarness(
            firstBatchGate = CompletableDeferred(),
            finishDiscoveryGate = CompletableDeferred(),
        )
        val controller = harness.controller(screen = Screen.Home, selection = "ask")
        try {
            controller.playTitle(directMovie)
            assertEquals(Screen.Player, controller.state.value.screen, "direct play enters Screen.Player on frame 1")
            assertNotNull(controller.state.value.startup)
            controller.closePlayer()
            assertEquals(Screen.Home, controller.state.value.screen)

            controller.sourceMemory.remember("owner", episode, sourceA)
            controller.playTitle(episode)
            assertEquals(Screen.Player, controller.state.value.screen, "remembered source enters Screen.Player on frame 1")
            assertNotNull(controller.state.value.startup)
            controller.closePlayer()
            assertEquals(Screen.Home, controller.state.value.screen)

            controller.chooseSource(episode)
            assertEquals(Screen.Sources, controller.state.value.screen, "manual Choose source still opens Screen.Sources")
        } finally {
            harness.close(controller)
        }
    }

    @Test fun backDuringStartupCancelsInFlightWorkAndReturnsToOriginEvenAfterDetailsLoad() = runBlocking<Unit> {
        for (origin in listOf(Screen.Home, Screen.ContinueWatching, Screen.Details)) {
            val harness = LocalHarness(
                detailGate = CompletableDeferred(),
                firstBatchGate = CompletableDeferred(),
                finishDiscoveryGate = CompletableDeferred(),
            )
            val controller = harness.controller(
                screen = origin,
                selection = "best",
                withDetail = detail.takeIf { origin == Screen.Details },
            )
            try {
                controller.playTitle(if (origin == Screen.Details) episode else unscopedResume)
                assertEquals(Screen.Player, controller.state.value.screen)
                assertNotNull(controller.state.value.startup)

                if (origin != Screen.Details) {
                    harness.detailGate.complete(Unit)
                    awaitState(what = "details resolved before cancel") {
                        controller.state.value.detail != null && controller.state.value.startup?.status == "Finding sources"
                    }
                } else {
                    harness.discoveryStarted.await()
                }

                controller.navigateBack()
                val cancelled = controller.state.value
                assertEquals(origin, cancelled.screen, "Back before playback opens returns cleanly to $origin")
                assertNull(cancelled.startup, "startup state clears on Back")
                assertFalse(cancelled.findingSources)
                assertNull(cancelled.openingSource)
                assertNull(cancelled.playback)

                harness.firstBatchGate.complete(Unit)
                harness.finishDiscoveryGate.complete(Unit)
                delay(100)
                assertEquals(origin, controller.state.value.screen)
                assertTrue(harness.opened.isEmpty(), "cancelled startup never opens a stream")
                assertNull(controller.state.value.playback)
            } finally {
                harness.close(controller)
            }
        }
    }

    @Test fun noMatchDiscoveryAndDetailsFailureFallBackSmoothlyToSources() = runBlocking<Unit> {
        val noMatch = LocalHarness(firstBatchGate = CompletableDeferred(), firstBatch = emptyList(), finalBatch = emptyList())
        val noMatchController = noMatch.controller(screen = Screen.Home, selection = "best", withDetail = detail)
        try {
            noMatchController.playTitle(episode)
            assertEquals(Screen.Player, noMatchController.state.value.screen)
            noMatch.firstBatchGate.complete(Unit)
            awaitState(what = "fallback to Sources") {
                noMatchController.state.value.screen == Screen.Sources && !noMatchController.state.value.findingSources
            }
            assertNull(noMatchController.state.value.startup)
            assertNull(noMatchController.state.value.playback)
        } finally {
            noMatch.close(noMatchController)
        }

        val failedDetails = LocalHarness(detailGate = CompletableDeferred(), failDetails = true)
        val failedController = failedDetails.controller(screen = Screen.Home, selection = "best")
        try {
            failedController.playTitle(unscopedResume)
            assertEquals(Screen.Player, failedController.state.value.screen)
            failedDetails.detailGate.complete(Unit)
            awaitState(what = "details failure fallback to Sources") {
                failedController.state.value.screen == Screen.Sources && failedController.state.value.error != null
            }
            assertNull(failedController.state.value.startup)
            assertFalse(failedController.state.value.findingSources)
        } finally {
            failedDetails.close(failedController)
        }
    }

    @Test fun liveChannelTuneEntersPlayerOnFrameOneShowsTuningStatusSupportsBackCancelAndEmptyFallback() = runBlocking<Unit> {
        val harness = LocalHarness(
            liveSourcesGate = CompletableDeferred(),
            openGate = CompletableDeferred(),
        )
        val controller = harness.controller(screen = Screen.Live)
        try {
            controller.playLive(liveChannel.id)
            val tuning = controller.state.value
            assertEquals(Screen.Player, tuning.screen, "tuning a channel opens Screen.Player on frame 1")
            assertNull(tuning.playback)
            assertEquals(StartupStage.Discovery, tuning.startup?.stage)
            assertEquals("Tuning channel…", tuning.startup?.status)

            harness.liveSourcesGate.complete(Unit)
            harness.openStarted.await()
            awaitState(what = "live opening stage") {
                controller.state.value.startup?.stage == StartupStage.Opening
            }
            assertEquals("Opening News 1080p…", controller.state.value.startup?.status)

            harness.openGate.complete(Unit)
            awaitState(what = "live buffering stage") {
                controller.state.value.playback != null && controller.state.value.startup?.stage == StartupStage.Buffering
            }
            controller.observePlaybackFor(controller.state.value.playback, PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted))
            assertNull(controller.state.value.startup)
        } finally {
            harness.close(controller)
        }

        val cancelHarness = LocalHarness(liveSourcesGate = CompletableDeferred())
        val cancelController = cancelHarness.controller(screen = Screen.Live)
        try {
            cancelController.playLive(liveChannel.id)
            assertEquals(Screen.Player, cancelController.state.value.screen)
            cancelController.navigateBack()
            assertEquals(Screen.Live, cancelController.state.value.screen)
            assertNull(cancelController.state.value.startup)
            cancelHarness.liveSourcesGate.complete(Unit)
            delay(100)
            assertEquals(Screen.Live, cancelController.state.value.screen)
            assertTrue(cancelHarness.opened.isEmpty())
        } finally {
            cancelHarness.close(cancelController)
        }

        val emptyLive = LocalHarness(liveSourcesList = emptyList())
        val emptyController = emptyLive.controller(screen = Screen.Live)
        try {
            emptyController.playLive(liveChannel.id)
            awaitState(what = "empty live fallback") {
                emptyController.state.value.screen == Screen.Sources && emptyController.state.value.error != null
            }
            assertNull(emptyController.state.value.startup)
            assertFalse(emptyController.state.value.findingSources)
        } finally {
            emptyLive.close(emptyController)
        }
    }

    @Test fun liveOpeningStageFromLeaseOpenerIsShownOnPlayerStartupOverlay() = runBlocking<Unit> {
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val stageGate = CompletableDeferred<Unit>()
        val stageReported = CompletableDeferred<Unit>()
        val client = HttpClient(MockEngine { request ->
            val body = when {
                request.url.encodedPath == "/api/playback" && request.method == HttpMethod.Post ->
                    """{"id":"lease-1","status":"ready","renew_after_seconds":20,
                        "delivery":{"kind":"direct","url":"https://media.example/movie.mp4","position":0}}"""
                else -> "{}"
            }
            respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(this, store)
        controller.connection = remote
        controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
            stage("Preparing playback…")
            stageReported.complete(Unit)
            stageGate.await()
            connection.openPlayback(
                candidate,
                profile,
                buildJsonObject { put("platform", "desktop"); put("can_play_direct", true) },
                forceGateway,
                position,
                torrents = null,
                stage = stage,
            )
        }
        controller.mutable.value = ApplicationState(
            screen = Screen.Sources,
            selectedProfile = "2",
            sourceTitle = episode,
            sources = listOf(sourceA),
            preferences = PreferencesSnapshot(),
        )
        try {
            controller.playSource(sourceA)
            assertEquals(Screen.Player, controller.state.value.screen)
            assertEquals("Opening Torrentio 1080p…", controller.state.value.startup?.status)

            stageReported.await()
            awaitState(what = "live openingStage") {
                controller.state.value.startup?.status == "Preparing playback…"
            }

            stageGate.complete(Unit)
            awaitState(what = "playback ready") {
                controller.state.value.playback != null && controller.state.value.startup?.stage == StartupStage.Buffering
            }
            assertEquals("Buffering…", controller.state.value.startup?.status)
        } finally {
            stageGate.complete(Unit)
            controller.closePlayer()
            remote.close()
        }
    }
}
