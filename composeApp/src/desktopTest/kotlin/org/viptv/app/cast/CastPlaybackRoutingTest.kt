package org.viptv.app.cast

import org.viptv.app.RecordedList

import io.ktor.client.HttpClient
import org.viptv.app.awaitState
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
    private var admitted: String? = "tok-1"
    private var polled: String? = null

    private fun String?.castFields() = this?.let {
        ""","cast_token":"$it","cast_artwork":{"logo":"/api/cast/artwork/cast-1/logo?exp=1&sig=$it"}"""
    }.orEmpty()

    private val client = HttpClient(MockEngine { request ->
        val path = request.url.encodedPath
        fun json(text: String) = respond(text, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        when {
            path == "/api/playback" && request.method == HttpMethod.Post -> {
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                playbacks += body
                if (body["client"]?.jsonObject?.get("kind")?.jsonPrimitive?.content == "cast_receiver")
                    respond("""{"id":"cast-1","status":"starting","renew_after_seconds":20${admitted.castFields()}}""",
                        HttpStatusCode.Accepted, headersOf(HttpHeaders.ContentType, "application/json"))
                else json("""{"id":"local-1","status":"ready","renew_after_seconds":20,
                    "delivery":{"kind":"direct","url":"https://media.example/movie.mp4","position":0}}""")
            }
            path == "/api/playback/cast-1" && request.method == HttpMethod.Get ->
                json("""{"id":"cast-1","status":"ready","renew_after_seconds":20${polled.castFields()},
                    "delivery":{"kind":"gateway","url":"https://gw.example/media/v/cast-1/index.m3u8","format":"hls"}}""")
            request.method == HttpMethod.Delete -> { deletes += path; json("{}") }
            else -> json("{}")
        }
    }) { configureTransport() }

    private class Sender : CastSender {
        override val link = MutableStateFlow<CastLink>(CastLink.Connected(CastDevice("Living Room TV")))
        override val events = MutableSharedFlow<CastEvent>(extraBufferCapacity = 16)
        val loads = RecordedList<CastLoad>()
        val sent = RecordedList<JsonObject>()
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
        awaitState(what = what) { condition() }
    }

    @Test fun desktopPlayStaysLocalUntilCastingIsExplicitlyRequested() = runBlocking<Unit> {
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(this, store)
        controller.connection = remote
        controller.capability = { DeviceCapability() }
        val source = stream.copy(delivery = "direct")
        controller.mutable.value = ApplicationState(screen = Screen.Sources, sourceReturnScreen = Screen.Details, selectedProfile = "2",
            sourceTitle = movie, sources = listOf(source), preferences = PreferencesSnapshot())
        val sender = Sender()
        controller.cast.attach(sender)
        until("connected receiver") { controller.cast.state.value.connected }
        sender.events.emit(CastEvent.Facts(defaultReceiverFacts))
        try {
            controller.playSource(source)
            until("desktop local playback or an unexpected cast") {
                controller.state.value.playback != null || playbacks.isNotEmpty()
            }
            assertEquals(JsonPrimitive(false), playbacks.single()["force_gateway"])
            assertEquals(JsonPrimitive("desktop"), playbacks.single().getValue("client").jsonObject["platform"])
            until("desktop local playback") { controller.state.value.playback != null }
            assertTrue(sender.loads.isEmpty())

            controller.castFromPlayer()
            until("explicit cast load") { sender.loads.isNotEmpty() }
            assertEquals(2, playbacks.size)
            assertEquals(JsonPrimitive(true), playbacks.last()["force_gateway"])
            assertEquals(JsonPrimitive("cast_receiver"), playbacks.last().getValue("client").jsonObject["kind"])
        } finally {
            controller.job?.cancel()
            controller.releaseRemotePlayback()
            coroutineContext.cancelChildren()
            remote.close()
        }
    }

    @Test fun playWhileConnectedGoesToTheTvAndPlayHereComesBack() = runBlocking<Unit> {
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(this, store, playbackPlatform = ClientPlatform.AndroidPhone)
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
            assertEquals("/api/cast/artwork/cast-1/logo?exp=1&sig=tok-1", load.customData["artwork"]?.jsonObject?.get("logo")?.jsonPrimitive?.content)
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

    private suspend fun castOnce(defaultReceiver: Boolean, check: suspend (ApplicationController, Sender) -> Unit) = coroutineScope {
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(this, store, playbackPlatform = ClientPlatform.Web)
        controller.connection = remote
        controller.mutable.value = ApplicationState(screen = Screen.Sources, sourceReturnScreen = Screen.Details, selectedProfile = "2",
            sourceTitle = movie, sources = listOf(stream), preferences = PreferencesSnapshot(preferences = ProfilePreferences()))
        val sender = Sender()
        controller.cast.attach(sender, defaultReceiver = defaultReceiver)
        until("connected") { controller.cast.state.value.connected }
        if (!defaultReceiver) {
            until("hello") { sender.sent.isNotEmpty() }
            sender.events.emit(CastEvent.Facts(defaultReceiverFacts))
            yield()
        }
        try {
            controller.playSource(stream)
            until("cast outcome") { sender.loads.isNotEmpty() || controller.cast.state.value.session?.phase is CastPhase.Refused }
            check(controller, sender)
        } finally {
            controller.job?.cancel(); controller.releaseRemotePlayback()
            coroutineContext.cancelChildren()
            remote.close()
        }
    }

    @Test fun theTvsAnswerIsRecognisedAsThisServersOwnSession() = runBlocking<Unit> {
        castOnce(defaultReceiver = false) { controller, sender ->
            val data = sender.loads.single().customData
            fun answer(server: JsonElement) = assertNotNull(castMessage(buildJsonObject {
                put("type", "state"); put("state", "playing"); put("playback_id", "started-elsewhere"); put("title", "Harbour Lights")
                put("profile_id", data.getValue("profile").jsonObject.getValue("id")); put("profile_name", "Emma"); put("server", server)
            }.toString()))
            sender.events.emit(answer(data.getValue("server")))
            sender.events.emit(CastEvent.Status(positionMillis = 5_000, durationMillis = null, playing = null, volume = null, muted = null))
            until("the TV's status") { controller.cast.state.value.session?.positionMillis == 5_000L }
            assertEquals(CastPhase.Preparing, controller.cast.state.value.session?.phase)
            sender.events.emit(answer(buildJsonObject { put("address", "other.example"); put("id", "other") }))
            until("the other server's session") { controller.cast.state.value.session?.phase == CastPhase.OtherProfile("Emma", "Harbour Lights") }
        }
    }

    private fun assertLoaded(sender: Sender, token: String) {
        val data = sender.loads.single().customData
        assertEquals(token, data["cast_token"]?.jsonPrimitive?.content)
        assertEquals("/api/cast/artwork/cast-1/logo?exp=1&sig=$token", data["artwork"]?.jsonObject?.get("logo")?.jsonPrimitive?.content)
        assertEquals(emptyList(), deletes.snapshot())
    }

    @Test fun aPolledReadyThatOmitsTheTokenKeepsTheOneFromAdmission() = runBlocking<Unit> {
        admitted = "tok-1"; polled = null
        castOnce(defaultReceiver = false) { _, sender -> assertLoaded(sender, "tok-1") }
    }

    @Test fun aPolledReadyTokenWinsOverTheAdmissionOne() = runBlocking<Unit> {
        admitted = "tok-1"; polled = "tok-2"
        castOnce(defaultReceiver = false) { _, sender -> assertLoaded(sender, "tok-2") }
    }

    @Test fun theDefaultMediaReceiverCastsWithoutACastToken() = runBlocking<Unit> {
        admitted = null; polled = null
        castOnce(defaultReceiver = true) { _, sender ->
            val load = sender.loads.single()
            assertTrue(load.defaultReceiver)
            assertEquals("https://gw.example/media/v/cast-1/index.m3u8", load.url)
            assertEquals(JsonObject(emptyMap()), load.customData)
            assertEquals(emptyList(), deletes.snapshot())
        }
    }

    @Test fun theVipTvReceiverRefusesWhenTheServerIssuesNoToken() = runBlocking<Unit> {
        admitted = null; polled = null
        castOnce(defaultReceiver = false) { controller, sender ->
            assertEquals(CastPhase.Refused("This server can't cast yet."), controller.cast.state.value.session?.phase)
            assertEquals(emptyList(), sender.loads)
            until("lease closed") { deletes.snapshot().contains("/api/playback/cast-1") }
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
