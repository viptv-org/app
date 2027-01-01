package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class LiveGatewayFallbackTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val title = Card(MediaIdentity("channel", "news", emptyList()), provider_id = "live", title = "News", badges = emptyList())
    private val news = SourceCandidate("live-news", "xtream:1", "News")
    private val facts = buildJsonObject { put("platform", "web"); put("can_play_direct", true) }

    private class Server {
        val requests = mutableListOf<String>()
        val failures = mutableListOf<JsonObject>()
        val admissions = EngineRequests<JsonObject>()
        var directFails = false
        var gatewayFails = false
        var noGateway = false
        var inspectTelevision = false
    }

    private class Observed(val failures: MutableList<PlaybackFailure?> = mutableListOf(), val errors: MutableList<String?> = mutableListOf(),
        val openFailures: MutableList<String?> = mutableListOf())

    private fun TestScope.controller(server: Server, observed: Observed = Observed(), clientFacts: JsonObject = facts,
        torrents: LocalTorrents? = null): ApplicationController {
        var opens = 0
        val client = HttpClient(MockEngine) {
            engine {
                dispatcher = StandardTestDispatcher(testScheduler)
                addHandler { request ->
                    val path = request.url.encodedPath
                    fun json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
                        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
                    when {
                        path == "/api/playback" && request.method == HttpMethod.Post -> {
                            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                            server.admissions += body
                            val platform = body.getValue("client").jsonObject["platform"]?.jsonPrimitive?.content
                            val gateway = body.getValue("force_gateway").jsonPrimitive.boolean ||
                                (server.inspectTelevision && platform == "android_tv")
                            val kind = if (gateway) "gateway" else "direct"
                            server.requests += "open:$kind"
                            if (gateway && server.noGateway)
                                return@addHandler json("""{"code":"gateway_required","error":"$GATEWAY_MESSAGE"}""", HttpStatusCode.Conflict)
                            if (if (gateway) server.gatewayFails else server.directFails)
                                return@addHandler json("""{"error":"source_unavailable"}""", HttpStatusCode.BadGateway)
                            opens++
                            json("""{"id":"lease-$opens","status":"ready","renew_after_seconds":20,
                                "delivery":{"kind":"$kind","url":"https://media.example/live-$opens.m3u8","format":"hls","live":true,"position":0}}""")
                        }
                        path.startsWith("/api/playback/") && request.method == HttpMethod.Delete -> {
                            server.requests += "close:${path.removePrefix("/api/playback/")}"
                            json("{}")
                        }
                        path == PLAYBACK_FAILURES_PATH -> {
                            server.failures += Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                            json("{}")
                        }
                        else -> json("{}")
                    }
                }
            }
            configureTransport()
        }
        val platform = when (clientFacts["platform"]?.jsonPrimitive?.content) {
            "web" -> ClientPlatform.Web
            "ios" -> ClientPlatform.Ios
            "android" -> ClientPlatform.AndroidPhone
            else -> ClientPlatform.AndroidTv
        }
        val controller = ApplicationController(backgroundScope, store, playbackPlatform = platform)
        controller.connection = RemoteConnection("https://watch.example", store, client, browserMode = platform == ClientPlatform.Web)
        controller.clockMillis = { testScheduler.currentTime }
        controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
            connection.openPlayback(candidate, profile, clientFacts, forceGateway, position, torrents = torrents, stage = stage)
        }
        controller.livePlaybackChannel = "news"
        controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile", sources = listOf(news),
            sourceTitle = title, preferences = PreferencesSnapshot())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.state.collect { observed.failures += it.playbackFailure; observed.errors += it.error; observed.openFailures += it.openFailure?.message }
        }
        return controller
    }

    private fun TestScope.present(controller: ApplicationController) {
        val input = assertNotNull(controller.state.value.playback)
        controller.observePlaybackFor(input, PlayerFact.Presentation(PresentationProof.NativeRendererPresented))
        controller.observePlaybackFor(input, PlayerFact.Status("Playing")); runCurrent()
    }

    @Test fun aFailedDirectOpenReopensThroughTheGatewayWithoutAnErrorFlash() = runTest {
        val server = Server().apply { directFails = true }
        val observed = Observed()
        val controller = controller(server, observed)
        controller.playSource(news); runCurrent()
        assertEquals(listOf("open:direct", "open:gateway"), server.requests)
        val input = assertNotNull(controller.state.value.playback)
        assertTrue(input.uri.endsWith("live-1.m3u8"))
        assertEquals(news, controller.state.value.openingSource, "The loading state stays up until the gateway's first frame")
        present(controller)
        assertNull(controller.state.value.openingSource)
        assertTrue(observed.failures.all { it == null }, "No failure is shown across the fallback")
        assertTrue(observed.errors.all { it == null })
        assertEquals(listOf("open_failed"), server.failures.map { it.getValue("cause").jsonPrimitive.content })
        controller.closePlayer()
    }

    @Test fun aFailedDirectOpenKeepsTheAskedPositionThroughTheGateway() = runTest {
        val server = Server().apply { directFails = true }
        val controller = controller(server)
        controller.openSource(news, forceGateway = false, positionMillis = 90_000); runCurrent()
        assertEquals(listOf("open:direct", "open:gateway"), server.requests)
        for (admission in server.admissions.snapshot()) {
            assertEquals(90.0, admission.getValue("position").jsonPrimitive.double)
            assertFalse(admission.getValue("resume").jsonPrimitive.boolean)
        }
        controller.closePlayer()
    }

    @Test fun aDirectStreamWithoutAFirstFrameReleasesItsLeaseAndReopensThroughTheGateway() = runTest {
        val server = Server()
        val observed = Observed()
        val controller = controller(server, observed)
        controller.playSource(news); runCurrent()
        assertEquals(listOf("open:direct"), server.requests)
        advanceTimeBy(controller.liveDirectStartMillis - 1); runCurrent()
        assertEquals(listOf("open:direct"), server.requests)
        advanceTimeBy(2); runCurrent()
        assertEquals(listOf("open:direct", "close:lease-1", "open:gateway"), server.requests)
        present(controller)
        advanceTimeBy(60_000); runCurrent()
        assertEquals(listOf("open:direct", "close:lease-1", "open:gateway"), server.requests, "The gateway is tried once")
        assertTrue(observed.failures.all { it == null })
        assertEquals(listOf("start_timeout"), server.failures.map { it.getValue("cause").jsonPrimitive.content })
        controller.closePlayer()
    }

    @Test fun aGatewayThatAlsoFailsShowsOneError() = runTest {
        val server = Server().apply { directFails = true; gatewayFails = true }
        val observed = Observed()
        val controller = controller(server, observed)
        controller.playSource(news); runCurrent()
        assertEquals(listOf("open:direct", "open:gateway"), server.requests)
        assertTrue(controller.state.value.liveReconnecting)
        for (wait in liveRecoveryDelaysMillis) {
            advanceTimeBy(wait + 1); runCurrent()
        }
        assertEquals(listOf("open:direct") + List(1 + liveRecoveryDelaysMillis.size) { "open:gateway" }, server.requests)
        assertEquals(PlaybackFailure.Failed, controller.state.value.playbackFailure)
        assertFalse(controller.state.value.liveReconnecting)
        assertEquals(1, observed.failures.zipWithNext().count { (before, after) -> before == null && after != null }, "The error appears once")
        controller.closePlayer()
    }

    @Test fun aGatewayOpenIsNotRetriedThroughTheGateway() = runTest {
        val server = Server().apply { gatewayFails = true }
        val controller = controller(server)
        controller.openSource(news, forceGateway = true); runCurrent()
        assertEquals(listOf("open:gateway"), server.requests, "No immediate gateway fallback runs for a gateway open")
        for (wait in liveRecoveryDelaysMillis) {
            advanceTimeBy(wait + 1); runCurrent()
        }
        assertTrue(server.requests.all { it == "open:gateway" }, "Recovery retries keep gateway delivery: ${server.requests}")
        assertNotNull(controller.state.value.playbackFailure)
        controller.closePlayer()
    }

    @Test fun aRejectedTvInspectionDoesNotImmediatelyRepeatThroughTheGateway() = runTest {
        val server = Server().apply { inspectTelevision = true; noGateway = true }
        val torrents = object : LocalTorrents {
            override val capability = buildJsonObject {
                put("version", 2)
                put("network_policy", NATIVE_TORRENT_POLICY)
            }

            override suspend fun negotiate(remote: RemoteConnection) = true

            override suspend fun acquire(remote: RemoteConnection, id: String, request: JsonObject, stage: (String) -> Unit): LocalTorrentPlayback =
                error("Live channels do not receive native torrent grants")
        }
        val controller = controller(server, clientFacts = televisionFacts, torrents = torrents)
        controller.playSource(news); runCurrent()
        assertEquals(listOf("open:gateway"), server.requests)
        val admission = server.admissions.single()
        assertFalse(admission.getValue("force_gateway").jsonPrimitive.boolean)
        assertEquals(torrents.capability, admission.getValue("client").jsonObject["native_torrent"])
        assertFalse(controller.state.value.liveReconnecting)
        controller.closePlayer()
    }

    @Test fun nativeFirstFrameFailuresRetryDirectlyWithoutAskingForAGateway() = runTest {
        for (platform in listOf("android_tv", "android", "ios")) {
            val server = Server()
            val native = buildJsonObject { put("platform", platform); put("can_play_direct", true) }
            val controller = controller(server, clientFacts = native)
            controller.playSource(news); runCurrent()
            val direct = assertNotNull(controller.state.value.playback)
            controller.observePlaybackFor(direct, PlayerFact.Failed); runCurrent()
            assertEquals(listOf("open:direct"), server.requests, platform)
            advanceTimeBy(liveRecoveryDelaysMillis.first() + 1); runCurrent()
            assertEquals(listOf("open:direct", "close:lease-1", "open:direct"), server.requests, platform)
            assertTrue(server.admissions.snapshot().all { it["force_gateway"] == JsonPrimitive(false) }, platform)
            present(controller)
            controller.closePlayer()
        }
    }

    @Test fun withoutAGatewayTheDirectFailureIsShownInsteadOfTheGatewayError() = runTest {
        val server = Server().apply { noGateway = true }
        val observed = Observed()
        val controller = controller(server, observed)
        controller.playSource(news); runCurrent()
        val direct = assertNotNull(controller.state.value.playback)
        controller.observePlaybackFor(direct, PlayerFact.Failed); runCurrent()
        assertEquals(listOf("open:direct", "close:lease-1", "open:gateway"), server.requests)
        val state = controller.state.value
        assertEquals(PlaybackFailure.Failed, state.playbackFailure)
        assertNull(state.openFailure)
        assertNull(state.openFailureDescription())
        assertNull(state.openingSource)
        assertFalse(state.liveReconnecting)
        assertTrue(observed.openFailures.none { it == GATEWAY_MESSAGE } && observed.errors.none { it == GATEWAY_MESSAGE },
            "The gateway error never reaches the screen")
        for (wait in liveRecoveryDelaysMillis) {
            advanceTimeBy(wait + 1); runCurrent()
        }
        assertEquals(listOf("open:direct", "close:lease-1", "open:gateway"), server.requests, "A missing gateway is not retried")
        assertEquals(listOf("renderer"), server.failures.map { it.getValue("cause").jsonPrimitive.content })
        controller.closePlayer()
    }

    @Test fun aDirectOpenThatTimesOutWithoutAGatewayShowsTheTimeout() = runTest {
        val server = Server().apply { noGateway = true }
        val controller = controller(server)
        controller.playSource(news); runCurrent()
        advanceTimeBy(controller.liveDirectStartMillis + 1); runCurrent()
        assertEquals(listOf("open:direct", "close:lease-1", "open:gateway"), server.requests)
        assertEquals(PlaybackFailure.Timeout, controller.state.value.playbackFailure)
        assertNull(controller.state.value.openFailure)
        controller.closePlayer()
    }

    @Test fun retryingAfterAMissingGatewayTriesDirectPlaybackAgain() = runTest {
        val server = Server().apply { noGateway = true }
        val controller = controller(server)
        controller.playSource(news); runCurrent()
        controller.observePlaybackFor(assertNotNull(controller.state.value.playback), PlayerFact.Failed); runCurrent()
        server.requests.clear()
        controller.retrySource(news); runCurrent()
        assertEquals(listOf("open:direct"), server.requests)
        controller.observePlaybackFor(assertNotNull(controller.state.value.playback), PlayerFact.Failed); runCurrent()
        assertEquals(listOf("open:direct", "close:lease-2", "open:gateway"), server.requests)
        assertEquals(PlaybackFailure.Failed, controller.state.value.playbackFailure)
        assertNull(controller.state.value.openFailure)
        controller.closePlayer()
    }

    private companion object {
        const val GATEWAY_MESSAGE = "This device or source requires a playback gateway. Configure one in account settings or ask the server operator."
        val televisionFacts = buildJsonObject { put("platform", "android_tv"); put("can_play_direct", true) }
    }
}
