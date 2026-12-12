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
class NativeTorrentGatewayFallbackTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val title = Card(MediaIdentity("movie", "tt1727587", emptyList()), provider_id = "addon", title = "Sintel", badges = emptyList())
    private val torrent = SourceCandidate("sintel", "addon:1", "Sintel 1080p", delivery = "torrent")
    private val facts = buildJsonObject { put("platform", "android"); put("can_play_direct", true) }

    private class Server {
        val requests = mutableListOf<String>()
        val failures = mutableListOf<JsonObject>()
        var gatewayFails = false
    }

    private class Torrents(var acquireFails: Boolean) : LocalTorrents {
        var acquired = 0
        override val capability = buildJsonObject { put("version", 2); put("network_policy", NATIVE_TORRENT_POLICY) }
        override suspend fun negotiate(remote: RemoteConnection) = true
        override suspend fun acquire(remote: RemoteConnection, id: String, request: JsonObject, stage: (String) -> Unit): LocalTorrentPlayback {
            acquired++
            if (acquireFails) throw RemoteFailure(502, "This torrent could not be played on this device.", code = NATIVE_TORRENT_FAILURE, detail = "bridge:InvalidInput")
            return object : LocalTorrentPlayback {
                override val mediaUrl = "http://127.0.0.1:40123/media/$id"
                override val positionSeconds = 0.0
                override suspend fun renew(stats: JsonObject?) = Unit
                override suspend fun firstFrame() = Unit
                override suspend fun close() = Unit
            }
        }
    }

    private class Observed(val failures: MutableList<PlaybackFailure?> = mutableListOf())

    private fun TestScope.controller(server: Server, torrents: Torrents, observed: Observed = Observed()): ApplicationController {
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
                            val gateway = body.getValue("force_gateway").jsonPrimitive.boolean
                            val native = body.getValue("client").jsonObject["native_torrent"] != null
                            server.requests += if (gateway) "open:gateway" else if (native) "open:native" else "open:direct"
                            if (gateway && server.gatewayFails)
                                return@addHandler json("""{"error":"delivery_unsupported"}""", HttpStatusCode.BadGateway)
                            opens++
                            val delivery = if (gateway) """{"kind":"gateway","url":"https://media.example/sintel-$opens.mp4","format":"mp4","position":0}"""
                                else """{"kind":"native_torrent","position":0}"""
                            json("""{"id":"lease-$opens","status":"ready","renew_after_seconds":20,"delivery":$delivery}""")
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
        val controller = ApplicationController(backgroundScope, store)
        controller.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        controller.clockMillis = { testScheduler.currentTime }
        controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
            connection.openPlayback(candidate, profile, facts, forceGateway, position, torrents = torrents, stage = stage)
        }
        controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile", sources = listOf(torrent),
            sourceTitle = title, preferences = PreferencesSnapshot())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.state.collect { observed.failures += it.playbackFailure }
        }
        return controller
    }

    @Test fun aNativeOpenFailureReopensTheSameSourceThroughTheGatewayOnce() = runTest {
        val server = Server()
        val torrents = Torrents(acquireFails = true)
        val observed = Observed()
        val controller = controller(server, torrents, observed)
        controller.playSource(torrent); runCurrent()
        assertEquals(listOf("open:native", "close:lease-1", "open:gateway"), server.requests)
        assertEquals(1, torrents.acquired)
        val input = assertNotNull(controller.state.value.playback)
        assertTrue(input.uri.endsWith("sintel-2.mp4"))
        assertFalse(input.localTorrent)
        assertTrue(observed.failures.all { it == null }, "No failure is shown across the fallback")
        val report = server.failures.single()
        assertEquals("open_failed", report.getValue("cause").jsonPrimitive.content)
        assertEquals(NATIVE_TORRENT_FAILURE, report.getValue("operation").jsonPrimitive.content)
        assertEquals("bridge:InvalidInput", report.getValue("detail").jsonPrimitive.content)
        controller.closePlayer()
    }

    @Test fun aNativeStreamThatFailsBeforeItsFirstFrameReopensThroughTheGateway() = runTest {
        val server = Server()
        val torrents = Torrents(acquireFails = false)
        val controller = controller(server, torrents)
        controller.playSource(torrent); runCurrent()
        val native = assertNotNull(controller.state.value.playback)
        assertTrue(native.localTorrent)
        controller.observePlaybackFor(native, PlayerFact.Failed); runCurrent()
        assertEquals(listOf("open:native", "close:lease-1", "open:gateway"), server.requests)
        assertFalse(assertNotNull(controller.state.value.playback).localTorrent)
        assertNull(controller.state.value.playbackFailure)
        controller.closePlayer()
    }

    @Test fun aGatewayRetryThatAlsoFailsShowsTheFailureWithoutAnotherRetry() = runTest {
        val server = Server().apply { gatewayFails = true }
        val torrents = Torrents(acquireFails = true)
        val controller = controller(server, torrents)
        controller.playSource(torrent); runCurrent()
        assertEquals(listOf("open:native", "close:lease-1", "open:gateway"), server.requests)
        assertEquals(PlaybackFailure.Failed, controller.state.value.playbackFailure)
        controller.closePlayer()
    }

    @Test fun aNativeStreamThatFailsAfterItsFirstFrameIsNotReopened() = runTest {
        val server = Server()
        val torrents = Torrents(acquireFails = false)
        val controller = controller(server, torrents)
        controller.playSource(torrent); runCurrent()
        val native = assertNotNull(controller.state.value.playback)
        controller.observePlaybackFor(native, PlayerFact.Presentation(PresentationProof.NativeRendererPresented))
        controller.observePlaybackFor(native, PlayerFact.Status("Playing")); runCurrent()
        controller.observePlaybackFor(native, PlayerFact.Failed); runCurrent()
        assertEquals(listOf("open:native"), server.requests)
        controller.closePlayer()
    }
}
