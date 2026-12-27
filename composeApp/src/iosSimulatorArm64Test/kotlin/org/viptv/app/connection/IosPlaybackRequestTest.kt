package org.viptv.app.connection

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.viptv.app.EngineRequests
import kotlinx.serialization.json.*
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.*

class IosPlaybackRequestTest {
    private data class Captured(val body: JsonObject, val headers: Headers)

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private fun connection(captured: EngineRequests<Captured>): RemoteConnection {
        val client = HttpClient(MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/auth/device/login" -> respond(
                    """{"access_token":"access-1","refresh_token":"refresh-1","session_id":"session-1"}""",
                    HttpStatusCode.OK, json)
                "/api/bootstrap" -> respond("""{"identity":{"profiles":[],"profile_id":null},"home":null}""", HttpStatusCode.OK, json)
                "/api/playback" -> {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    captured += Captured(body, request.headers)
                    respond("""{"error":"fixture stopped the request"}""", HttpStatusCode.InternalServerError, json)
                }
                else -> if (request.url.encodedPath.startsWith("/api/playback-requests/")) respond("{}", HttpStatusCode.OK, json)
                else error("unexpected ${request.method.value} ${request.url.encodedPath}")
            }
        })
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        return RemoteConnection("https://watch.example", store, client, browserMode = false)
    }

    @Test fun filmAndLiveChannelRequestsCarryIosFactsAndStayOnTheGateway() = runTest {
        withContext(Dispatchers.Default) {
            val captured = EngineRequests<Captured>()
            val connection = connection(captured)
            val capability = DeviceCapability(
                videoCodecs = listOf(VideoCodecSupport("avc", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = false, maxLevel = 51)),
                audioCodecs = listOf(AudioCodecSupport("aac", DecodeSupport.SUPPORTED)))
            try {
                connection.login("viewer", "secret")
                assertFailsWith<RemoteFailure> {
                    connection.openPlayback(SourceCandidate("film-1", "provider", "Film"), "profile-1",
                        positionMillis = 42_000, capability = { capability })
                }
                assertFailsWith<RemoteFailure> {
                    connection.openPlayback(SourceCandidate("live-1", "provider", "Channel"), "profile-1", capability = { capability })
                }
                assertEquals(2, captured.size, "film and live each sent one playback admission")
                val film = captured[0]
                assertEquals("film-1", film.body["stream_id"]?.jsonPrimitive?.content)
                assertEquals(true, film.body["force_gateway"]?.jsonPrimitive?.booleanOrNull)
                assertEquals(42.0, film.body["position"]?.jsonPrimitive?.doubleOrNull)
                assertEquals(false, film.body["resume"]?.jsonPrimitive?.booleanOrNull)
                assertIosFacts(film)
                val live = captured[1]
                assertEquals("live-1", live.body["stream_id"]?.jsonPrimitive?.content)
                assertEquals(true, live.body["force_gateway"]?.jsonPrimitive?.booleanOrNull)
                assertEquals(0.0, live.body["position"]?.jsonPrimitive?.doubleOrNull)
                assertEquals(true, live.body["resume"]?.jsonPrimitive?.booleanOrNull)
                assertIosFacts(live)
            } finally { connection.close() }
        }
    }

    private fun assertIosFacts(captured: Captured) {
        val client = captured.body.getValue("client").jsonObject
        assertEquals("ios", client["platform"]?.jsonPrimitive?.contentOrNull)
        assertEquals(false, client["can_play_direct"]?.jsonPrimitive?.booleanOrNull)
        val containers = client["containers"]?.jsonArray.orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }
        assertEquals(listOf("hls_fmp4", "hls_ts"), containers)
        val video = client["video"]?.jsonArray.orEmpty().mapNotNull { it.jsonObject["codec"]?.jsonPrimitive?.contentOrNull }
        assertTrue("h264" in video, "the iOS client sends its AVPlayer video codec: $video")
        val audio = client["audio_codecs"]?.jsonArray.orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }
        assertTrue("aac" in audio, "the iOS client sends its AVPlayer audio codec: $audio")
        assertNull(client["native_torrent"])
        assertEquals("Bearer access-1", captured.headers[HttpHeaders.Authorization])
        assertEquals("direct", captured.headers["x-viptv-image-delivery"])
        assertEquals("https://watch.example", captured.headers[HttpHeaders.Origin])
    }
}
