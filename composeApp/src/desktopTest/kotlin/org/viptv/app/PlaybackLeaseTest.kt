package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackLeaseTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val title = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "metadata", title = "Movie", badges = emptyList())
    private val source = SourceCandidate("opaque-stream", "addon:1", "Fixture")
    private val facts = buildJsonObject { put("platform", "android"); put("can_play_direct", true) }

    private class Server {
        val opens = EngineRequests<JsonObject>()
        val heartbeats = mutableListOf<String>()
        var heartbeat: (String) -> HttpStatusCode = { HttpStatusCode.OK }
        var open: (Int) -> HttpStatusCode = { HttpStatusCode.OK }
    }

    private fun TestScope.controller(server: Server): ApplicationController {
        val client = HttpClient(MockEngine) {
            engine {
                dispatcher = StandardTestDispatcher(testScheduler)
                addHandler { request ->
                    val path = request.url.encodedPath
                    fun json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
                        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
                    when {
                        path == "/api/playback" && request.method == HttpMethod.Post -> {
                            server.opens += Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                            val status = server.open(server.opens.size)
                            if (status != HttpStatusCode.OK) json("""{"error":"source_not_found"}""", status)
                            else json("""{"id":"lease-${server.opens.size}","status":"ready","renew_after_seconds":20,
                                "delivery":{"kind":"direct","url":"https://media.example/movie-${server.opens.size}.mp4","position":${server.opens.last()["position"]}}}""")
                        }
                        path.endsWith("/heartbeat") -> {
                            val lease = path.removePrefix("/api/playback/").removeSuffix("/heartbeat")
                            server.heartbeats += lease
                            val status = server.heartbeat(lease)
                            json(if (status == HttpStatusCode.OK) "{}" else """{"error":"playback_expired"}""", status)
                        }
                        path.startsWith("/api/playback/") && request.method == HttpMethod.Delete -> json("{}")
                        path.endsWith("/progress") -> json("{}")
                        else -> json("{}", HttpStatusCode.NotFound)
                    }
                }
            }
            configureTransport()
        }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(backgroundScope, store)
        controller.connection = remote
        controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
            connection.openPlayback(candidate, profile, facts, forceGateway, position, torrents = null, stage = stage)
        }
        controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile", sources = listOf(source),
            sourceTitle = title, preferences = PreferencesSnapshot())
        return controller
    }

    private fun TestScope.play(controller: ApplicationController, positionMillis: Long = 754_000) {
        controller.playSource(source); runCurrent()
        val input = assertNotNull(controller.state.value.playback)
        controller.observePlaybackFor(input, PlayerFact.Status("Playing"))
        controller.observePlaybackFor(input, PlayerFact.Progress(positionMillis, 1_400_000)); runCurrent()
    }

    private fun ApplicationController.leaveApp() { suspendPlayback(); appForeground(false) }
    private fun ApplicationController.returnToApp() { resumePlayback(); appForeground(true) }

    @Test fun anExpiredLeaseIsReacquiredForTheSameSourceAtTheLastPosition() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        val first = controller.state.value.playback
        server.heartbeat = { lease -> if (lease == "lease-1") HttpStatusCode.Gone else HttpStatusCode.OK }
        advanceTimeBy(20_001); runCurrent()
        assertEquals(2, server.opens.size)
        assertEquals(listOf("opaque-stream", "opaque-stream"), server.opens.map { it.getValue("stream_id").jsonPrimitive.content })
        assertEquals(754.0, server.opens[1].getValue("position").jsonPrimitive.double)
        assertFalse(server.opens[1].getValue("resume").jsonPrimitive.boolean)
        val state = controller.state.value
        assertEquals(Screen.Player, state.screen)
        assertNull(state.error)
        assertNotSame(first, state.playback)
        assertEquals("lease-2", state.playback?.id)
        assertEquals(754_000L, state.playback?.positionMillis)
        assertFalse(state.paused, "Playback that was playing keeps playing")
        advanceTimeBy(20_001); runCurrent()
        assertEquals("lease-2", server.heartbeats.last())
        controller.closePlayer()
    }

    @Test fun aNetworkOutageWithinTheLeasesLifeIsRetriedWithoutReopening() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        val input = controller.state.value.playback
        server.heartbeat = { if (testScheduler.currentTime < 45_000) throw java.io.IOException("offline") else HttpStatusCode.OK }
        advanceTimeBy(55_000); runCurrent()
        assertEquals(1, server.opens.size, "An outage the lease outlives must not reopen the source")
        assertEquals(6, server.heartbeats.size, "Backoff 1, 2, 4, 8, 15 s after the first failure")
        assertSame(input, controller.state.value.playback)
        assertNull(controller.state.value.error)
        controller.closePlayer()
    }

    @Test fun aResumeWithoutLeavingTheFrontConfirmsTheLeaseAtOnce() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        val input = controller.state.value.playback
        advanceTimeBy(5_000)
        controller.suspendPlayback(); advanceTimeBy(1_000)
        controller.resumePlayback(); runCurrent()
        assertEquals(listOf("lease-1"), server.heartbeats)
        assertSame(input, controller.state.value.playback)
        assertFalse(controller.state.value.paused)
        controller.closePlayer()
    }

    @Test fun aSourceThatCannotBeReacquiredReturnsToSourcesWithAnExplanation() = runTest {
        val server = Server()
        server.open = { attempt -> if (attempt == 1) HttpStatusCode.OK else HttpStatusCode.NotFound }
        server.heartbeat = { HttpStatusCode.Gone }
        val controller = controller(server)
        play(controller)
        advanceTimeBy(20_001); runCurrent()
        assertEquals(2, server.opens.size, "A missing source is not retried")
        val state = controller.state.value
        assertEquals(Screen.Sources, state.screen)
        assertNull(state.playback)
        assertFalse(state.busy)
        assertContains(state.error.orEmpty(), "Choose the source again")
        assertNull(controller.playbackRenewal)
        val heartbeats = server.heartbeats.size
        advanceTimeBy(120_000); runCurrent()
        assertEquals(heartbeats, server.heartbeats.size, "No lease is left renewing")
    }

    @Test fun aPausedAppBehindTheHomeScreenSendsNoRenewalsAndRenewsAtOnceOnReturn() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        val input = controller.state.value.playback
        advanceTimeBy(5_000)
        controller.leaveApp()
        advanceTimeBy(10 * 60_000); runCurrent()
        assertEquals(emptyList(), server.heartbeats)
        controller.returnToApp(); runCurrent()
        assertEquals(listOf("lease-1"), server.heartbeats, "Returning renews immediately")
        assertSame(input, controller.state.value.playback)
        assertFalse(controller.state.value.paused, "Playback resumes once the lease is confirmed")
        assertEquals(1, server.opens.size)
        controller.closePlayer()
    }

    @Test fun returningAfterTheLeaseLapsedHoldsThePlayerUntilTheSourceIsReacquired() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        controller.leaveApp()
        advanceTimeBy(5 * 60_000); runCurrent()
        server.heartbeat = { lease -> if (lease == "lease-1") HttpStatusCode.Gone else HttpStatusCode.OK }
        controller.resumePlayback()
        assertTrue(controller.state.value.paused, "The player must not use a stream whose lease may have lapsed")
        controller.appForeground(true); runCurrent()
        assertEquals(2, server.opens.size)
        assertEquals(754.0, server.opens[1].getValue("position").jsonPrimitive.double)
        val state = controller.state.value
        assertEquals(Screen.Player, state.screen)
        assertEquals("lease-2", state.playback?.id)
        assertFalse(state.paused)
        assertNull(state.error)
        controller.closePlayer()
    }

    @Test fun aViewerWhoPausedBeforeLeavingStaysPausedAfterReacquisition() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        controller.pausePlayback()
        controller.leaveApp()
        advanceTimeBy(5 * 60_000); runCurrent()
        server.heartbeat = { lease -> if (lease == "lease-1") HttpStatusCode.Gone else HttpStatusCode.OK }
        controller.returnToApp(); runCurrent()
        assertEquals("lease-2", controller.state.value.playback?.id)
        assertTrue(controller.state.value.paused)
        controller.closePlayer()
    }

    @Test fun mediaStillPlayingBehindAnotherWindowKeepsItsLease() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        controller.appForeground(false)
        advanceTimeBy(60_001); runCurrent()
        assertEquals(listOf("lease-1", "lease-1", "lease-1"), server.heartbeats)
        controller.closePlayer()
    }

    @Test fun aLeaseLostWhileNoPlayerCanOpenKeepsThePlaybackAndReopensAtTheLastPositionOnReturn() = runTest {
        val server = Server()
        val controller = controller(server)
        controller.reopensInBackground = false
        play(controller)
        val input = controller.state.value.playback
        controller.appForeground(false)
        server.heartbeat = { lease -> if (lease == "lease-1") HttpStatusCode.Gone else HttpStatusCode.OK }
        advanceTimeBy(120_001); runCurrent()
        assertEquals(1, server.opens.size, "Nothing could play a new source yet")
        assertSame(input, controller.state.value.playback)
        controller.observePlaybackFor(input, PlayerFact.Progress(870_000, 1_400_000)); runCurrent()
        assertEquals(870_000L, controller.lastProgress?.positionMillis, "The player that still runs keeps reporting")
        controller.appForeground(true); runCurrent()
        assertEquals(2, server.opens.size)
        assertEquals(870.0, server.opens[1].getValue("position").jsonPrimitive.double)
        assertEquals("lease-2", controller.state.value.playback?.id)
        assertFalse(controller.state.value.paused)
        controller.closePlayer()
    }

    @Test fun aLiveStreamReacquiresWithAFreshGrantAndStreamId() = runTest {
        val channel = LiveChannel("channel-1", "m3u:1", Card(MediaIdentity("channel-1", "live", emptyList()), provider_id = "m3u:1", title = "Channel", badges = emptyList()))
        var granted = "stream-1"
        val grants = EngineRequests<String>()
        val opens = EngineRequests<String>()
        val deletes = EngineRequests<String>()
        val client = HttpClient(MockEngine) {
            engine {
                dispatcher = StandardTestDispatcher(testScheduler)
                addHandler { request ->
                    val path = request.url.encodedPath
                    fun json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
                        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
                    when {
                        path == "/api/profiles/profile/live/channel-1/sources" && request.method == HttpMethod.Post -> {
                            grants += granted
                            json("""{"streams":[{"id":"$granted","provider_id":"m3u:1","label":"Channel"}]}""")
                        }
                        path == "/api/playback" && request.method == HttpMethod.Post -> {
                            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                            val used = body.getValue("stream_id").jsonPrimitive.content
                            opens += used
                            if (used == "stream-1" && granted != "stream-1")
                                json("""{"error":"source_not_found"}""", HttpStatusCode.NotFound)
                            else json("""{"id":"lease-${if (used == "stream-1") "1" else "2"}","status":"ready","renew_after_seconds":20,
                                "delivery":{"kind":"direct","live":true,"url":"https://media.example/live-${used}.m3u8","position":0}}""")
                        }
                        path.endsWith("/heartbeat") -> {
                            val lease = path.removePrefix("/api/playback/").removeSuffix("/heartbeat")
                            json(if (lease == "lease-1") """{"error":"playback_expired"}""" else "{}",
                                if (lease == "lease-1") HttpStatusCode.Gone else HttpStatusCode.OK)
                        }
                        path.startsWith("/api/playback/") && request.method == HttpMethod.Delete -> {
                            deletes += path.removePrefix("/api/playback/")
                            json("{}")
                        }
                        else -> json("{}", HttpStatusCode.NotFound)
                    }
                }
            }
            configureTransport()
        }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(backgroundScope, store)
        controller.connection = remote
        controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
            connection.openPlayback(candidate, profile, facts, forceGateway, position, torrents = null, stage = stage)
        }
        controller.mutable.value = ApplicationState(screen = Screen.Live, selectedProfile = "profile",
            livePage = LivePage(channels = listOf(channel), groups = emptyList(), connections = emptyList(), complete = true, availability = Availability.AVAILABLE), preferences = PreferencesSnapshot())
        try {
            controller.playLive("channel-1"); runCurrent()
            assertEquals(listOf("channel-1"), controller.sourceMemory.recentChannels("profile"), "a tuned channel joins the profile's Recent")
            val input = assertNotNull(controller.state.value.playback)
            assertTrue(input.live)
            assertEquals("lease-1", input.id)
            controller.observePlaybackFor(input, PlayerFact.Presentation(PresentationProof.NativeRendererPresented))
            controller.observePlaybackFor(input, PlayerFact.Status("Playing"))
            assertEquals(listOf("stream-1"), opens)
            granted = "stream-2"
            advanceTimeBy(20_001); runCurrent()
            assertEquals(listOf("stream-1", "stream-2"), grants, "Reacquiring a live channel re-fetches its sources")
            assertEquals(listOf("stream-1", "stream-2"), opens, "The fresh stream id opens, not the expired one")
            val state = controller.state.value
            assertEquals(Screen.Player, state.screen)
            assertEquals("lease-2", state.playback?.id)
            assertTrue(state.playback?.live == true)
            assertFalse(state.paused)
            assertNull(state.error)
            assertEquals(listOf("lease-1"), deletes, "The expired lease is released")
        } finally {
            controller.closePlayer()
            remote.close()
        }
    }
}
