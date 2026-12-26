package org.viptv.app.connection

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.viptv.app.EngineRequests
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackClientFactsTest {
    private fun baseFacts(
        platform: String,
        canPlayDirect: Boolean,
        width: Int = 1920,
        height: Int = 1080,
        supportsRequiredAudioIndex: Boolean = canPlayDirect,
    ): JsonObject = buildJsonObject {
        put("platform", platform)
        put("can_play_direct", canPlayDirect)
        if (supportsRequiredAudioIndex) put("supports_required_audio_index", true)
        put("max_width", width)
        put("max_height", height)
        put("video_codecs", JsonArray(listOf(JsonPrimitive("h264"))))
        put("audio_codecs", JsonArray(listOf(JsonPrimitive("aac"))))
    }

    @Test fun androidTv4kHdrAndSurroundAudio() {
        val capability = DeviceCapability(
            videoCodecs = listOf(
                VideoCodecSupport("avc", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = false, maxLevel = 51),
                VideoCodecSupport("hevc", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true, maxLevel = 153),
                VideoCodecSupport("vp9", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true),
                VideoCodecSupport("av1", DecodeSupport.UNSUPPORTED),
            ),
            dolbyVision = DecodeSupport.SUPPORTED,
            displayHdr = listOf(
                HdrSupport("hdr10", DecodeSupport.SUPPORTED),
                HdrSupport("hdr10_plus", DecodeSupport.SUPPORTED),
                HdrSupport("hlg", DecodeSupport.SUPPORTED),
                HdrSupport("dv", DecodeSupport.SUPPORTED),
            ),
            audioCodecs = listOf(
                AudioCodecSupport("ac3", DecodeSupport.SUPPORTED),
                AudioCodecSupport("eac3", DecodeSupport.SUPPORTED),
                AudioCodecSupport("truehd", DecodeSupport.SUPPORTED),
                AudioCodecSupport("dts", DecodeSupport.SUPPORTED),
            ),
        )

        val enriched = enrichPlaybackClientFacts(baseFacts("android_tv", canPlayDirect = true, width = 1920, height = 1080), capability)
        assertEquals("android_tv", enriched.getValue("platform").jsonPrimitive.content)
        assertTrue(enriched.getValue("can_play_direct").jsonPrimitive.boolean)
        assertTrue(enriched.getValue("supports_required_audio_index").jsonPrimitive.boolean)
        assertEquals(3840, enriched.getValue("max_width").jsonPrimitive.int)
        assertEquals(2160, enriched.getValue("max_height").jsonPrimitive.int)
        assertEquals(listOf("hls_fmp4", "hls_ts", "mp4"), enriched.getValue("containers").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("h264", "hevc", "vp9"), enriched.getValue("video_codecs").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("aac", "ac3", "eac3"), enriched.getValue("audio_codecs").jsonArray.map { it.jsonPrimitive.content })

        val video = enriched.getValue("video").jsonArray.map { it.jsonObject }
        assertEquals(3, video.size)

        assertEquals("h264", video[0].getValue("codec").jsonPrimitive.content)
        assertEquals(2160, video[0].getValue("max_height").jsonPrimitive.int)
        assertEquals(51, video[0].getValue("max_level").jsonPrimitive.int)
        assertFalse(video[0].getValue("ten_bit").jsonPrimitive.boolean)
        assertNull(video[0]["hdr"])

        assertEquals("hevc", video[1].getValue("codec").jsonPrimitive.content)
        assertEquals(2160, video[1].getValue("max_height").jsonPrimitive.int)
        assertEquals(153, video[1].getValue("max_level").jsonPrimitive.int)
        assertTrue(video[1].getValue("ten_bit").jsonPrimitive.boolean)
        assertEquals(listOf("hdr10", "hlg", "dolby_vision"), video[1].getValue("hdr").jsonArray.map { it.jsonPrimitive.content })

        assertEquals("vp9", video[2].getValue("codec").jsonPrimitive.content)
        assertEquals(2160, video[2].getValue("max_height").jsonPrimitive.int)
        assertNull(video[2]["max_level"])
        assertTrue(video[2].getValue("ten_bit").jsonPrimitive.boolean)
        assertEquals(listOf("hdr10", "hlg", "dolby_vision"), video[2].getValue("hdr").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun androidPhone1080pSdrDoesNotLeakHdr() {
        val capability = DeviceCapability(
            videoCodecs = listOf(
                VideoCodecSupport("avc", DecodeSupport.SUPPORTED, maxHeight = 1080, tenBit = false, maxLevel = 41),
                VideoCodecSupport("hevc", DecodeSupport.SUPPORTED, maxHeight = 1080, tenBit = true, maxLevel = 123),
                VideoCodecSupport("vp9", DecodeSupport.SUPPORTED, maxHeight = 1080, tenBit = false),
            ),
            dolbyVision = DecodeSupport.UNSUPPORTED,
            displayHdr = listOf(
                HdrSupport("hdr10", DecodeSupport.UNSUPPORTED),
                HdrSupport("hlg", DecodeSupport.UNSUPPORTED),
                HdrSupport("dv", DecodeSupport.UNSUPPORTED),
            ),
            audioCodecs = listOf(
                AudioCodecSupport("ac3", DecodeSupport.UNSUPPORTED),
                AudioCodecSupport("eac3", DecodeSupport.UNSUPPORTED),
            ),
        )

        val enriched = enrichPlaybackClientFacts(baseFacts("android", canPlayDirect = true, width = 1920, height = 1080), capability)
        assertEquals(1920, enriched.getValue("max_width").jsonPrimitive.int)
        assertEquals(1080, enriched.getValue("max_height").jsonPrimitive.int)
        assertEquals(listOf("h264", "hevc", "vp9"), enriched.getValue("video_codecs").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("aac"), enriched.getValue("audio_codecs").jsonArray.map { it.jsonPrimitive.content })

        val video = enriched.getValue("video").jsonArray.map { it.jsonObject }
        video.forEach { entry ->
            assertNull(entry["hdr"], "SDR phone must never advertise HDR on ${entry["codec"]}")
        }
        assertTrue(video[1].getValue("ten_bit").jsonPrimitive.boolean)
        assertFalse(video[2].getValue("ten_bit").jsonPrimitive.boolean)
    }

    @Test fun desktopMpvPreservesDirectPlayAndReportsDetectedDecodersWithoutHdr() {
        val capability = desktopCapability(setOf("h264", "hevc", "vp9", "av1", "aac", "ac3", "eac3", "dts", "truehd", "flac", "opus", "mp3"))
        val enriched = enrichPlaybackClientFacts(baseFacts("desktop", canPlayDirect = true, width = 1920, height = 1080), capability)

        assertEquals("desktop", enriched.getValue("platform").jsonPrimitive.content)
        assertTrue(enriched.getValue("can_play_direct").jsonPrimitive.boolean)
        assertTrue(enriched.getValue("supports_required_audio_index").jsonPrimitive.boolean)
        assertEquals(3840, enriched.getValue("max_width").jsonPrimitive.int)
        assertEquals(2160, enriched.getValue("max_height").jsonPrimitive.int)
        assertEquals(listOf("hls_fmp4", "hls_ts"), enriched.getValue("containers").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("h264", "hevc", "vp9", "av1"), enriched.getValue("video_codecs").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("aac", "ac3", "eac3", "dts", "truehd", "flac", "opus", "mp3"),
            enriched.getValue("audio_codecs").jsonArray.map { it.jsonPrimitive.content })

        val video = enriched.getValue("video").jsonArray.map { it.jsonObject }
        assertEquals(4, video.size)
        for (entry in video) {
            assertEquals(2160, entry.getValue("max_height").jsonPrimitive.int)
            assertTrue(entry.getValue("ten_bit").jsonPrimitive.boolean)
            assertNull(entry["hdr"])
        }
    }

    @Test fun desktopDoesNotAdvertiseAudioDecodersMissingFromTheProbe() {
        val base = baseFacts("desktop", canPlayDirect = true)
        val videoOnly = enrichPlaybackClientFacts(base, desktopCapability(setOf("h264")))
        assertTrue(videoOnly.getValue("audio_codecs").jsonArray.isEmpty())

        val withDts = enrichPlaybackClientFacts(base, desktopCapability(setOf("h264", "dts")))
        assertEquals(listOf("dts"), withDts.getValue("audio_codecs").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun iosHevcMain10HdrAndSurroundAudio() {
        val capability = DeviceCapability(
            videoCodecs = listOf(
                VideoCodecSupport("avc", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = false, maxLevel = 51),
                VideoCodecSupport("hevc", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true, maxLevel = 153),
                VideoCodecSupport("av1", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true),
                VideoCodecSupport("vp9", DecodeSupport.UNSUPPORTED),
            ),
            dolbyVision = DecodeSupport.SUPPORTED,
            displayHdr = listOf(
                HdrSupport("hdr10", DecodeSupport.SUPPORTED),
                HdrSupport("hlg", DecodeSupport.SUPPORTED),
                HdrSupport("dv", DecodeSupport.SUPPORTED),
            ),
            audioCodecs = listOf(
                AudioCodecSupport("aac", DecodeSupport.SUPPORTED),
                AudioCodecSupport("ac3", DecodeSupport.SUPPORTED),
                AudioCodecSupport("eac3", DecodeSupport.SUPPORTED),
            ),
        )

        val enriched = enrichPlaybackClientFacts(baseFacts("ios", canPlayDirect = false, width = 1179, height = 2556), capability)
        assertEquals("ios", enriched.getValue("platform").jsonPrimitive.content)
        assertFalse(enriched.getValue("can_play_direct").jsonPrimitive.boolean)
        assertEquals(1179, enriched.getValue("max_width").jsonPrimitive.int)
        assertEquals(2556, enriched.getValue("max_height").jsonPrimitive.int)
        assertEquals(listOf("h264", "hevc", "av1"), enriched.getValue("video_codecs").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("aac", "ac3", "eac3"), enriched.getValue("audio_codecs").jsonArray.map { it.jsonPrimitive.content })

        val hevc = enriched.getValue("video").jsonArray[1].jsonObject
        assertEquals("hevc", hevc.getValue("codec").jsonPrimitive.content)
        assertEquals(2160, hevc.getValue("max_height").jsonPrimitive.int)
        assertEquals(153, hevc.getValue("max_level").jsonPrimitive.int)
        assertTrue(hevc.getValue("ten_bit").jsonPrimitive.boolean)
        assertEquals(listOf("hdr10", "hlg", "dolby_vision"), hevc.getValue("hdr").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun wasmBrowserSdrVsHdrMonitor() {
        val codecs = listOf(
            VideoCodecSupport("avc", DecodeSupport.SUPPORTED, maxHeight = 1080, tenBit = false, maxLevel = 40),
            VideoCodecSupport("hevc", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true, maxLevel = 150),
            VideoCodecSupport("vp9", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true),
            VideoCodecSupport("av1", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = false),
        )
        val webBase = baseFacts("web", canPlayDirect = false, width = 1920, height = 1080)

        val sdr = enrichPlaybackClientFacts(
            webBase,
            DeviceCapability(
                videoCodecs = codecs,
                displayHdr = listOf(HdrSupport("hdr10", DecodeSupport.UNSUPPORTED), HdrSupport("hlg", DecodeSupport.UNSUPPORTED)),
            ),
        )
        assertEquals("web", sdr.getValue("platform").jsonPrimitive.content)
        assertFalse(sdr.getValue("can_play_direct").jsonPrimitive.boolean)
        assertEquals(listOf("h264", "hevc", "vp9", "av1"), sdr.getValue("video_codecs").jsonArray.map { it.jsonPrimitive.content })
        sdr.getValue("video").jsonArray.forEach { assertNull(it.jsonObject["hdr"]) }

        val hdr = enrichPlaybackClientFacts(
            webBase,
            DeviceCapability(
                videoCodecs = codecs,
                displayHdr = listOf(HdrSupport("hdr10", DecodeSupport.SUPPORTED), HdrSupport("hlg", DecodeSupport.SUPPORTED)),
            ),
        )
        val hdrVideo = hdr.getValue("video").jsonArray.map { it.jsonObject }
        assertNull(hdrVideo[0]["hdr"]) // h264 never carries HDR
        assertEquals(listOf("hdr10", "hlg"), hdrVideo[1].getValue("hdr").jsonArray.map { it.jsonPrimitive.content }) // 10-bit hevc
        assertEquals(listOf("hdr10", "hlg"), hdrVideo[2].getValue("hdr").jsonArray.map { it.jsonPrimitive.content }) // 10-bit vp9
        assertNull(hdrVideo[3]["hdr"]) // 8-bit av1 does not claim HDR
    }

    @Test fun dolbyVisionRequiresBothDisplayAndDecoderSupport() {
        val hevcOnly = listOf(VideoCodecSupport("hevc", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true, maxLevel = 153))
        val base = baseFacts("android", canPlayDirect = true)

        val displayOnly = enrichPlaybackClientFacts(
            base,
            DeviceCapability(
                videoCodecs = hevcOnly,
                dolbyVision = DecodeSupport.UNSUPPORTED,
                displayHdr = listOf(HdrSupport("hdr10", DecodeSupport.SUPPORTED), HdrSupport("dv", DecodeSupport.SUPPORTED)),
            ),
        )
        assertEquals(
            listOf("hdr10"),
            displayOnly.getValue("video").jsonArray[1].jsonObject.getValue("hdr").jsonArray.map { it.jsonPrimitive.content },
        )

        val decoderOnly = enrichPlaybackClientFacts(
            base,
            DeviceCapability(
                videoCodecs = hevcOnly,
                dolbyVision = DecodeSupport.SUPPORTED,
                displayHdr = listOf(HdrSupport("hdr10", DecodeSupport.SUPPORTED), HdrSupport("dv", DecodeSupport.UNSUPPORTED)),
            ),
        )
        assertEquals(
            listOf("hdr10"),
            decoderOnly.getValue("video").jsonArray[1].jsonObject.getValue("hdr").jsonArray.map { it.jsonPrimitive.content },
        )
    }

    @Test fun castReceiverAndExplicitVideoFactsPassThroughUnchanged() {
        val capability = desktopCapability(setOf("h264", "hevc", "vp9", "av1"))

        val cast = buildJsonObject {
            put("kind", "cast_receiver")
            putJsonArray("containers") { add("hls_fmp4"); add("mp4") }
            putJsonArray("video") { addJsonObject { put("codec", "h264"); put("max_height", 1080) } }
            putJsonArray("audio_codecs") { add("aac") }
        }
        assertEquals(cast, enrichPlaybackClientFacts(cast, capability))

        val explicitVideo = buildJsonObject {
            put("platform", "web")
            put("can_play_direct", false)
            putJsonArray("video") { addJsonObject { put("codec", "h264"); put("max_height", 720) } }
            putJsonArray("audio_codecs") { add("aac") }
        }
        assertEquals(explicitVideo, enrichPlaybackClientFacts(explicitVideo, capability))
    }

    @Test fun openPlaybackSendsDetectedDesktopCodecs() = runBlocking {
        val sentClients = EngineRequests<JsonObject>()
        val client = HttpClient(MockEngine { request ->
            if (request.url.encodedPath == "/api/playback") {
                sentClients += Json.parseToJsonElement((request.body as TextContent).text).jsonObject.getValue("client").jsonObject
            }
            respond(
                """{"id":"pb-1","status":"ready","renew_after_seconds":20,"delivery":{"kind":"direct","url":"https://media.example/movie.mp4"}}""",
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }) { configureTransport() }
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        try {
            remote.openPlayback(SourceCandidate("s1", "addon:1", "Movie", delivery = "direct"), "1", torrents = null,
                capability = { desktopCapability(setOf("h264", "hevc", "aac", "eac3", "dts", "truehd", "flac")) })
        } finally {
            remote.close()
        }
        val sent = sentClients.single()
        assertEquals("desktop", sent.getValue("platform").jsonPrimitive.content)
        assertTrue(sent.getValue("can_play_direct").jsonPrimitive.boolean)
        assertEquals(listOf("hls_fmp4", "hls_ts"), sent.getValue("containers").jsonArray.map { it.jsonPrimitive.content })
        val video = sent.getValue("video").jsonArray.map { it.jsonObject }
        assertEquals(listOf("h264", "hevc"), video.map { it.getValue("codec").jsonPrimitive.content })
        assertTrue(video.first().getValue("ten_bit").jsonPrimitive.boolean)
        assertEquals(listOf("h264", "hevc"), sent.getValue("video_codecs").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("aac", "eac3", "dts", "truehd", "flac"),
            sent.getValue("audio_codecs").jsonArray.map { it.jsonPrimitive.content })
    }
}
