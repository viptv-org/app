package org.viptv.app.connection

import android.media.MediaCodecInfo.CodecProfileLevel
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.viptv.app.EngineRequests
import org.viptv.app.version.BuildVersion
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidPlaybackAdmissionTest {
    @Test fun televisionSendsDecoderLimitsForInspectedMp4AndHls() = runBlocking {
        ViptvClientIdentity.install(ClientPlatform.AndroidTv, BuildVersion.name)
        val server = PlaybackServer(delivery = """{"kind":"gateway","url":"https://media.example/movie.mp4","format":"mp4"}""")
        try {
            server.remote.bootstrap()
            server.remote.rankSources("1", listOf(httpSource), RankingContext())
            val capability = DeviceCapability(videoCodecs = videoCodecSupports(listOf(
                decoder("video/avc", 1080, CodecProfileLevel.AVCProfileHigh, CodecProfileLevel.AVCLevel41),
                decoder("video/hevc", 2160, CodecProfileLevel.HEVCProfileMain10, CodecProfileLevel.HEVCHighTierLevel51),
            )))
            val lease = server.remote.openPlayback(httpSource, "1", torrents = null, capability = { capability })

            val admission = server.admissions.single()
            val client = admission.getValue("client").jsonObject
            assertEquals("android-tv", server.identities.single()?.substringBefore('/'))
            assertEquals("android_tv", client.getValue("platform").jsonPrimitive.content)
            assertTrue(client.getValue("can_play_direct").jsonPrimitive.boolean)
            assertTrue(client.getValue("supports_required_audio_index").jsonPrimitive.boolean)
            assertFalse(admission.getValue("force_gateway").jsonPrimitive.boolean)
            assertEquals("ja", admission.getValue("audio_language").jsonPrimitive.content)
            assertEquals(listOf("hls_fmp4", "hls_ts", "mp4"), client.getValue("containers").jsonArray.map { it.jsonPrimitive.content })
            val (avc, hevc) = client.getValue("video").jsonArray.map { it.jsonObject }
            assertEquals("h264", avc.getValue("codec").jsonPrimitive.content)
            assertEquals(1080, avc.getValue("max_height").jsonPrimitive.int)
            assertEquals(41, avc.getValue("max_level").jsonPrimitive.int)
            assertEquals("hevc", hevc.getValue("codec").jsonPrimitive.content)
            assertEquals(2160, hevc.getValue("max_height").jsonPrimitive.int)
            assertEquals(153, hevc.getValue("max_level").jsonPrimitive.int)
            assertTrue(hevc.getValue("ten_bit").jsonPrimitive.boolean)
            assertEquals("https://media.example/movie.mp4", lease.input.uri)
            assertTrue(lease.gateway)
            assertFalse(lease.reopensForSeek)
            lease.close()
        } finally {
            server.remote.close()
        }
    }

    private fun decoder(mime: String, height: Int, profile: Int, level: Int): DecoderFact {
        val profileLevel = CodecProfileLevel().also {
            it.profile = profile
            it.level = level
        }
        val (tenBit, maxLevel) = profileLevelFacts(mime, arrayOf(profileLevel))
        return DecoderFact(mime, hardware = true, maxHeight = height, tenBit = tenBit, maxLevel = maxLevel)
    }

    private class PlaybackServer(
        delivery: String = """{"kind":"direct","url":"https://media.example/movie.mp4","format":"original","required_audio_index":3}""",
    ) {
        val admissions = EngineRequests<JsonObject>()
        val identities = EngineRequests<String?>()
        val remote = RemoteConnection("https://watch.example", object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }, HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            val body = when {
                path == "/api/bootstrap" -> """{"contract_version":3,"preferred_source_discovery_supported":true,"playback_capabilities":{"required_audio_index":true},"identity":{"profile_id":"1","profiles":[{"id":"1","name":"Viewer"}]}}"""
                path == "/api/profiles/1/source-ranking" -> """{"streams":[{"id":"s1","reuse_audio_language":"ja"}]}"""
                path == "/api/playback" && request.method == HttpMethod.Post -> {
                    identities += request.headers[VIPTV_CLIENT_HEADER]
                    admissions += Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    """{"id":"pb-1","status":"ready","delivery":$delivery}"""
                }
                else -> "{}"
            }
            respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }, browserMode = false)
    }

    private val httpSource = SourceCandidate("s1", "addon:1", "Movie", delivery = "direct")
}
