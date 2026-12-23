package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class SourceOpenIndicatorTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val title = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "metadata", title = "Movie", badges = emptyList())
    private val source = SourceCandidate("opaque-stream", "addon:1", "Fixture")
    private val facts = buildJsonObject { put("platform", "web"); put("can_play_direct", true) }

    private inner class Host(val openStatus: HttpStatusCode = HttpStatusCode.OK) {
        val gate = CompletableDeferred<Unit>()
        val opens = java.util.concurrent.atomic.AtomicInteger(0)
        private val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            fun json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
                respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
            when {
                path == "/api/playback" && request.method == HttpMethod.Post ->
                    if (openStatus == HttpStatusCode.OK)
                        json("""{"id":"lease-1","status":"ready","renew_after_seconds":20,
                            "delivery":{"kind":"direct","url":"https://media.example/movie.mp4","position":0}}""")
                    else json("""{"error":"source_not_found"}""", openStatus)
                path.endsWith("/first-frame") -> json("{}")
                path.endsWith("/playback-events") -> json("""{"state":"recorded","completed":false,"action":"start"}""")
                path.startsWith("/api/playback/") && request.method == HttpMethod.Delete -> json("{}")
                path.endsWith("/progress") -> json("{}")
                else -> json("{}", HttpStatusCode.NotFound)
            }
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = true)

        fun controller(scope: CoroutineScope): ApplicationController {
            val controller = ApplicationController(scope, store)
            controller.connection = remote
            controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
                gate.await()
                connection.openPlayback(candidate, profile, facts, forceGateway, position, torrents = null, stage = stage)
                    .also { opens.incrementAndGet() }
            }
            controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile",
                sources = listOf(source), sourceTitle = title, preferences = PreferencesSnapshot())
            return controller
        }

        fun close(controller: ApplicationController) {
            controller.job?.cancel()
            controller.cancelSourceDetail()
            controller.releaseRemotePlayback()
            remote.close()
        }
    }

    private suspend fun until(what: String, condition: () -> Boolean) {
        awaitState(what = what) { condition() }
    }

    @Test fun aSlowOpenShowsOpeningStatusFromSelectionThroughFirstFrame() = runBlocking<Unit> {
        val host = Host()
        val controller = host.controller(this)
        try {
            controller.playSource(source)
            val selected = controller.state.value
            assertEquals(source, selected.playingSource, "the tapped source is acknowledged immediately")
            assertEquals(source, selected.openingSource, "and carries an opening state")
            assertTrue(selected.busy, "the open is in flight")
            assertEquals(Screen.Player, selected.screen, "picking a source opens the player immediately")
            assertEquals(StartupStage.Opening, selected.startup?.stage, "showing opening progress on frame 1")
            assertNull(selected.playback)

            host.gate.complete(Unit)
            until("playback") { controller.state.value.playback != null }
            val playing = controller.state.value
            assertEquals(Screen.Player, playing.screen)
            assertEquals(source, playing.openingSource, "the opening state holds through player startup")
            assertEquals(StartupStage.Buffering, playing.startup?.stage)
            assertNotNull(playing.playback)
            assertFalse(playing.busy)

            controller.observePlaybackFor(playing.playback, PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted))
            assertNull(controller.state.value.openingSource, "the first frame clears the opening state")
            assertNull(controller.state.value.startup, "the first frame clears the startup screen")
            assertEquals(1, host.opens.get())
        } finally { host.close(controller) }
    }

    @Test fun duplicateClicksCannotCreateCompetingOpens() = runBlocking<Unit> {
        val host = Host()
        val controller = host.controller(this)
        try {
            controller.playSource(source)
            controller.playSource(source)
            host.gate.complete(Unit)
            until("the player") { controller.state.value.screen == Screen.Player && controller.state.value.playback != null }
            assertEquals(1, host.opens.get(), "a duplicate tap does not start a competing open")
            assertEquals(source, controller.state.value.playingSource)
        } finally { host.close(controller) }
    }

    @Test fun explicitCancelStopsAPendingOpen() = runBlocking<Unit> {
        val host = Host()
        val controller = host.controller(this)
        try {
            controller.playSource(source)
            assertEquals(Screen.Player, controller.state.value.screen)
            assertEquals(source.id, controller.state.value.pendingAction)
            controller.cancelPendingAction()
            val state = controller.state.value
            assertEquals(Screen.Sources, state.screen)
            assertNull(state.pendingAction)
            assertNull(state.openingSource)
            assertNull(state.startup)
            assertFalse(state.busy)
            host.gate.complete(Unit)
            delay(50)
            assertNull(controller.state.value.playback, "the cancelled open never delivers a player")
            assertEquals(0, host.opens.get())
        } finally { host.close(controller) }
    }

    @Test fun leavingTheSelectorCancelsAStaleOpen() = runBlocking<Unit> {
        val host = Host()
        val controller = host.controller(this)
        try {
            controller.playSource(source)
            assertEquals(Screen.Player, controller.state.value.screen)
            assertEquals(source, controller.state.value.openingSource)
            controller.closePlayer()
            val state = controller.state.value
            assertEquals(Screen.Sources, state.screen, "Back during startup returns to the source list")
            assertNull(state.openingSource, "cancelling startup clears the opening state")
            assertNull(state.startup)
            assertFalse(state.busy)
            assertNull(state.playback)

            host.gate.complete(Unit)
            delay(50)
            assertNull(controller.state.value.playback, "the cancelled open never delivers a player")
            assertEquals(0, host.opens.get())
        } finally { host.close(controller) }
    }

    @Test fun aFailedOpenClearsTheOpeningStateAndLeavesControlsUsable() = runBlocking<Unit> {
        val host = Host(openStatus = HttpStatusCode.NotFound)
        val controller = host.controller(this)
        try {
            controller.playSource(source)
            assertEquals(source, controller.state.value.openingSource)
            assertTrue(controller.state.value.busy)
            host.gate.complete(Unit)
            until("the failure") { controller.state.value.openFailure != null }
            val state = controller.state.value
            assertNull(state.openingSource, "a failure clears the opening state")
            assertNull(state.startup, "and clears the startup screen")
            assertFalse(state.busy)
            assertEquals(Screen.Player, state.screen, "the failure page stays on the player")
            assertNotNull(state.playbackFailure)
            assertNull(state.playback)
            controller.closePlayer()
            assertEquals(Screen.Sources, controller.state.value.screen, "Back from the failure page returns to the source list")
        } finally { host.close(controller) }
    }
}