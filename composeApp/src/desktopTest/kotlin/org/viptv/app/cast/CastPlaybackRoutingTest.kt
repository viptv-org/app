package org.viptv.app.cast

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*
import org.viptv.app.EngineRequests
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class CastPlaybackRoutingTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val movie = Card(MediaIdentity("tt0111161", "movie", emptyList()), provider_id = "library", title = "A Movie", badges = emptyList())
    private val stream = SourceCandidate("opaque-stream", "addon:7", "1080p WEB")
    private val playbacks = EngineRequests<JsonObject>()
    private val deletes = EngineRequests<String>()

    private val client = HttpClient(MockEngine { request ->
        val path = request.url.encodedPath
        fun json(text: String) = respond(text, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        when {
            path == "/api/playback" && request.method == HttpMethod.Post -> {
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                playbacks += body
                if (body["client"]?.jsonObject?.get("kind")?.jsonPrimitive?.content == "cast_receiver")
                    json("""{"id":"cast-1","status":"ready","renew_after_seconds":20,"cast_token":"tok-1",
                        "cast_artwork":{"logo":"/api/cast/artwork/cast-1/logo?exp=1&sig=a"},
                        "delivery":{"kind":"gateway","url":"https://gw.example/media/v/cast-1/index.m3u8","format":"hls"}}""")
                else json("""{"id":"local-1","status":"ready","renew_after_seconds":20,
                    "delivery":{"kind":"direct","url":"https://media.example/movie.mp4","position":0}}""")
            }
            request.method == HttpMethod.Delete -> { deletes += path; json("{}") }
            else -> json("{}")
        }
    }) { configureTransport() }

    private class Sender : CastSender {
        override val link = MutableStateFlow<CastLink>(CastLink.Connected(CastDevice("Living Room TV")))
        override val events = MutableSharedFlow<CastEvent>(extraBufferCapacity = 16)
        val loads = mutableListOf<CastLoad>()
        val sent = mutableListOf<JsonObject>()
        override fun choose() {}
        override suspend fun load(load: CastLoad) { loads += load }
        override fun send(message: JsonObject) { sent += message }
        override fun play() {}
        override fun pause() {}
        override fun seek(positionMillis: Long) {}
        override fun volume(level: Float) {}
        override fun mute(muted: Boolean) {}
        override fun tracks(active: List<Long>) {}
        override fun unload() {}
        override fun end() {}
        override fun leave() {}
        override fun reconnect() {}
    }

    private suspend fun until(what: String, condition: () -> Boolean) {
        try { withTimeout(5_000) { while (!condition()) delay(5) } } catch (_: TimeoutCancellationException) { fail("timed out waiting for $what") }
    }

    @Test fun playWhileConnectedGoesToTheTvAndPlayHereComesBack() = runBlocking<Unit> {
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(this, store)
        controller.connection = remote
        controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
            connection.openPlayback(candidate, profile, buildJsonObject { put("platform", "android"); put("can_play_direct", true) },
                forceGateway, position, torrents = null, stage = stage)
        }
        controller.mutable.value = ApplicationState(screen = Screen.Sources, sourceReturnScreen = Screen.Details, selectedProfile = "2",
            sourceTitle = movie, sources = listOf(stream), preferences = PreferencesSnapshot(preferences = ProfilePreferences()))
        val sender = Sender()
        controller.cast.attach(sender)
        until("hello") { sender.sent.isNotEmpty() }
        assertEquals(castHello(deviceDisplayName()), sender.sent.single())
        sender.events.emit(CastEvent.Facts(buildJsonObject {
            put("kind", "cast_receiver"); putJsonArray("containers") { add("hls_fmp4") }
            putJsonArray("video") { addJsonObject { put("codec", "h264"); put("max_height", 1080) } }
            putJsonArray("audio_codecs") { add("aac") }; putJsonArray("text_formats") { add("webvtt") }
        }))
        yield()
        try {
            controller.playSource(stream)
            assertEquals(Screen.Details, controller.state.value.screen)
            assertTrue(controller.cast.state.value.expanded)
            until("cast load") { sender.loads.isNotEmpty() }
            assertNull(controller.state.value.playback)
            val admission = playbacks.snapshot().single()
            assertEquals(true, admission["force_gateway"]?.jsonPrimitive?.boolean)
            val client = admission.getValue("client").jsonObject
            assertEquals("cast_receiver", client["kind"]?.jsonPrimitive?.content)
            assertNull(client["platform"])
            assertNull(client["can_play_direct"])
            val load = sender.loads.single()
            assertEquals("https://gw.example/media/v/cast-1/index.m3u8", load.url)
            assertEquals("tok-1", load.customData["cast_token"]?.jsonPrimitive?.content)
            assertEquals("/api/cast/artwork/cast-1/logo?exp=1&sig=a", load.customData["artwork"]?.jsonObject?.get("logo")?.jsonPrimitive?.content)
            assertEquals("2", load.customData["progress"]?.jsonObject?.get("profile_id")?.jsonPrimitive?.content)

            sender.events.emit(CastEvent.Status(positionMillis = 600_000, durationMillis = 7_000_000, playing = true, volume = 1f, muted = false))
            sender.events.emit(CastEvent.FirstFrame("cast-1"))
            until("playing on TV") { controller.cast.state.value.session?.phase == CastPhase.Playing }
            controller.cast.playHere()
            assertEquals(castRelease("cast-1"), sender.sent.last())
            until("local playback") { controller.state.value.playback != null }
            assertEquals(600_000L, playbacks.snapshot().last()["position"]?.jsonPrimitive?.double?.times(1000)?.toLong())
            assertEquals("android", playbacks.snapshot().last()["client"]?.jsonObject?.get("platform")?.jsonPrimitive?.content)
            until("cast lease released") { deletes.snapshot().contains("/api/playback/cast-1") }
        } finally {
            controller.job?.cancel(); controller.releaseRemotePlayback()
            coroutineContext.cancelChildren()
            remote.close()
        }
    }
}

class CastIdleScopeTest {
    @Test fun withoutAReceiverAppIdTheControllerLeavesNothingRunning() {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        })
        controller.allowCast(true)
        controller.refreshCastSender()
        assertEquals(CastLink.None, controller.cast.state.value.link)
        assertEquals(emptyList(), job.children.filter { it.isActive }.toList())
        job.cancel()
    }
}
