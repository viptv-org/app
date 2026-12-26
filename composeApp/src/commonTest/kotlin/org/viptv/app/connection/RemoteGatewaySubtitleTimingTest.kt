package org.viptv.app.connection

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.viptv.app.RecordedList
import org.viptv.app.player.SubtitleSyncAvailability
import kotlin.test.*

class RemoteGatewaySubtitleTimingTest {
    private val delivery = Json.parseToJsonElement("""{
      "kind":"gateway","format":"hls","mode":"remux","audio_mode":"copy","live":false,
      "timeline_offset_seconds":0,"duration":120,"external_subtitles_supported":true,
      "selected_audio":{"input_index":3,"output_audio_ordinal":0,"language":"jpn"},
      "audio_tracks":[{"input_index":1,"selected":false},{"input_index":3,"selected":true}]
    }""").jsonObject
    private val hash = "a".repeat(64)
    private val vtt = "WEBVTT\n\n00:01.000 --> 00:02.000\nDialogue\n"

    @Test fun oneExistingAuthenticatedLeaseCarriesTheExactCaptionAndRevocation() = runTest {
        val sync = "/api/playback/lease/subtitle-sync"
        val attach = "/api/playback/lease/subtitles"
        val requests = RecordedList<Pair<String, String?>>()
        val client = HttpClient(MockEngine { req ->
            val path = req.url.encodedPath
            val body = (req.body as? TextContent)?.text
            requests += "${req.method.value} $path" to body
            if (path != "/api/auth/me") assertEquals("session-csrf", req.headers["x-csrf-token"])
            val reply = when (path) {
                "/api/auth/me" -> """{"csrf_token":"session-csrf"}"""
                attach -> buildJsonObject {
                    put("format", "srt"); put("timeline_offset_seconds", 0); put("canonical_vtt", vtt); put("subtitle_hash", hash)
                    put("url", "https://gateway.example/private-caption")
                }.toString()
                sync -> when (req.method) {
                    HttpMethod.Post -> record("observing")
                    HttpMethod.Get -> record("accepted")
                    HttpMethod.Delete -> """{"ok":true}"""
                    else -> error("Unexpected timing method")
                }
                else -> error("Unexpected request outside the current playback lease: $path")
            }
            respond(reply, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        })
        val session = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val browser = RemoteConnection("https://watch.example", session, client, browserMode = true)
        val native = RemoteConnection("https://watch.example", session, client, browserMode = false)
        try {
            assertNull(native.gatewaySubtitleTiming("lease", delivery))
            val lease = assertNotNull(browser.gatewaySubtitleTiming("lease", delivery))
            assertTrue(requests.toList().isEmpty())
            browser.identityCall()
            val asset = lease.transport.attach("caption")
            assertEquals(hash, asset.hash)
            assertEquals(vtt, asset.canonicalVtt)
            assertEquals(SubtitleSyncAvailability.Observing, lease.transport.start("caption").state)
            val accepted = lease.transport.read()
            assertEquals(SubtitleSyncAvailability.Accepted, accepted.state)
            assertEquals(25_000_000L, accepted.correction?.offsetUs)
            lease.transport.stop(accepted.generation)
            assertEquals(listOf(
                "GET /api/auth/me" to null,
                "POST $attach" to """{"subtitle_id":"caption"}""",
                "POST $sync" to """{"subtitle_id":"caption"}""",
                "GET $sync" to null,
                "DELETE $sync" to """{"playback_generation":"record"}""",
            ), requests.toList())
        } finally {
            browser.close()
            native.close()
        }
    }

    @Test fun onlyAnInspectedOriginalManagedHlsVodCanOfferCalculation() {
        assertEquals("jpn", assertNotNull(gatewaySubtitleAudio(delivery)).language)
        val unsupported = mapOf(
            "mode" to JsonPrimitive("direct"),
            "format" to JsonPrimitive("mp4"),
            "live" to JsonPrimitive(true),
            "timeline_offset_seconds" to JsonPrimitive(0.001),
            "duration" to JsonPrimitive(61.9),
            "external_subtitles_supported" to JsonPrimitive(false),
            "selected_audio" to JsonNull,
            "audio_tracks" to JsonArray(emptyList()),
        )
        unsupported.forEach { (field, value) -> assertNull(gatewaySubtitleAudio(JsonObject(delivery + (field to value))), field) }
    }

    @Test fun onlyASelectedInputMappedToOneManagedSubtitleRenditionIsEvidence() {
        val subtitle = buildJsonObject {
            put("input_index", 9)
            put("output_index", 0)
            put("output_stream_index", 0)
            put("language", "eng")
        }
        val tracks = listOf(buildJsonObject { put("input_index", 9); put("selected", true); put("supported", true) })
        val rebased = JsonObject(delivery + mapOf(
            "timeline_offset_seconds" to JsonPrimitive(42.5),
            "selected_subtitle" to subtitle,
            "subtitle_tracks" to JsonArray(tracks),
        ))
        val proven = assertNotNull(gatewayPlaybackEmbeddedSubtitleIdentity(rebased))
        assertEquals(9, proven.inputIndex)
        assertEquals("en", proven.language)
        assertNull(gatewayPlaybackEmbeddedSubtitleIdentity(JsonObject(rebased + ("mode" to JsonPrimitive("direct")))))
        assertNull(gatewayPlaybackEmbeddedSubtitleIdentity(JsonObject(rebased + ("audio_mode" to JsonPrimitive("none")))))
        assertNull(gatewayPlaybackEmbeddedSubtitleIdentity(JsonObject(rebased + ("selected_subtitle" to JsonObject(subtitle - "output_index")))))
        assertNull(gatewayPlaybackEmbeddedSubtitleIdentity(JsonObject(rebased + ("subtitle_tracks" to JsonArray(tracks + tracks)))))
    }

    @Test fun serverAffineCorrectionRemainsUnapplied() {
        val response = Json.parseToJsonElement(record("accepted", scale = 1.012)).jsonObject
        assertNull(gatewaySubtitleRecord(response).correction)
    }

    @Test fun unavailableRetainedAudioKeepsItsProtocolReasonSeparateFromWorkerFailure() {
        val response = Json.parseToJsonElement(record("unavailable")).jsonObject
        val retained = JsonObject(response + ("reason" to JsonPrimitive("retained_audio_or_worker_unavailable")))
        assertEquals(SubtitleSyncAvailability.RetainedAudioUnavailable, gatewaySubtitleRecord(retained).state)
        assertEquals(SubtitleSyncAvailability.Unavailable, gatewaySubtitleRecord(response).state)
    }

    private fun record(state: String, scale: Double = 1.0): String =
        """{"version":1,"algorithm_version":"activity-offset-affine-v1","playback_generation":"record",
            "revision":2,"media_identity":"media","audio_identity":"audio","subtitle_hash":"$hash","manual":false,
            "state":"$state","correction":{"anchorUs":0,"offsetUs":25000000,"scale":$scale}}"""
}
