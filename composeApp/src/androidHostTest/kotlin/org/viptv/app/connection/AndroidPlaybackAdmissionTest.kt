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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.viptv.app.EngineRequests
import org.viptv.app.cast.castClientFacts
import org.viptv.app.cast.defaultMediaReceiverFacts
import org.viptv.app.version.BuildVersion
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidPlaybackAdmissionTest {
    @Test fun televisionSendsDecoderLimitsAndKeepsAudioSelectionLocal() = runBlocking {
        PlaybackServer().use { server ->
            server.remote.bootstrap()
            server.remote.rankSources("1", listOf(httpSource), RankingContext())
            val capability = DeviceCapability(
                videoCodecs = videoCodecSupports(listOf(
                    decoder("video/avc", 1080, CodecProfileLevel.AVCProfileHigh, CodecProfileLevel.AVCLevel41),
                    decoder("video/hevc", 1080, CodecProfileLevel.HEVCProfileMain10, CodecProfileLevel.HEVCHighTierLevel52),
                    decoder("video/hevc", 2160, CodecProfileLevel.HEVCProfileMain, CodecProfileLevel.HEVCHighTierLevel51),
                )),
                displayHdr = listOf(HdrSupport("hdr10", DecodeSupport.SUPPORTED)),
            )
            val lease = server.remote.openPlayback(httpSource, "1", torrents = null, capability = { capability })

            val admission = server.admissions.single()
            val client = admission.getValue("client").jsonObject
            assertEquals("android-tv", server.identities.single()?.substringBefore('/'))
            assertEquals("android_tv", client.getValue("platform").jsonPrimitive.content)
            assertTrue(client.getValue("can_play_direct").jsonPrimitive.boolean)
            assertTrue(client.getValue("supports_required_audio_index").jsonPrimitive.boolean)
            assertFalse(admission.getValue("force_gateway").jsonPrimitive.boolean)
            assertNull(admission["audio_language"])
            assertEquals(hlsContainers + "mp4", client.containers())
            val (avc, hevc) = client.getValue("video").jsonArray.map { it.jsonObject }
            assertEquals("h264", avc.getValue("codec").jsonPrimitive.content)
            assertEquals(1080, avc.getValue("max_height").jsonPrimitive.int)
            assertEquals(41, avc.getValue("max_level").jsonPrimitive.int)
            assertEquals("hevc", hevc.getValue("codec").jsonPrimitive.content)
            assertEquals(2160, hevc.getValue("max_height").jsonPrimitive.int)
            assertEquals(153, hevc.getValue("max_level").jsonPrimitive.int)
            assertFalse(hevc.getValue("ten_bit").jsonPrimitive.boolean)
            assertNull(hevc["hdr"])
            assertEquals("https://media.example/movie.mp4", lease.input.uri)
            assertFalse(lease.gateway)
            assertFalse(lease.reopensForSeek)
            lease.close()
        }
    }

    @Test fun televisionWithNoProbeReportsBaselineHlsAndKeepsAnExactAudioIndex() = runBlocking {
        PlaybackServer().use { server ->
            server.remote.bootstrap()
            val lease = server.remote.openPlayback(httpSource, "1", torrents = null, capability = { DeviceCapability() })

            val client = server.admissions.single().getValue("client").jsonObject
            assertEquals("android_tv", client.getValue("platform").jsonPrimitive.content)
            assertEquals(hlsContainers, client.containers())
            assertNull(client.getValue("video").jsonArray.single().jsonObject["max_level"])
            assertTrue(client.getValue("supports_required_audio_index").jsonPrimitive.boolean)
            assertEquals(3, lease.input.requiredAudioIndex)
            lease.close()
        }
    }

    @Test fun phoneKeepsItsOwnIdentityAndPlaybackCapabilities() = runBlocking {
        PlaybackServer(platform = ClientPlatform.AndroidPhone).use { server ->
            server.remote.bootstrap()
            server.remote.rankSources("1", listOf(httpSource), RankingContext())
            val capability = DeviceCapability(videoCodecs = videoCodecSupports(listOf(
                decoder("video/avc", 1080, CodecProfileLevel.AVCProfileHigh, CodecProfileLevel.AVCLevel41),
            )))
            val lease = server.remote.openPlayback(httpSource, "1", torrents = null, capability = { capability })

            val admission = server.admissions.single()
            val client = admission.getValue("client").jsonObject
            assertEquals("android-phone", server.identities.single()?.substringBefore('/'))
            assertEquals("android", client.getValue("platform").jsonPrimitive.content)
            assertEquals(hlsContainers, client.containers())
            assertTrue(client.getValue("can_play_direct").jsonPrimitive.boolean)
            assertFalse(admission.getValue("force_gateway").jsonPrimitive.boolean)
            assertNull(admission["audio_language"])
            assertFalse(lease.gateway)
            assertEquals(3, lease.input.requiredAudioIndex)
            lease.close()
        }
    }

    @Test fun neitherPhoneNorTelevisionAcceptsGatewayMedia() = runBlocking {
        for (platform in listOf(ClientPlatform.AndroidPhone, ClientPlatform.AndroidTv)) {
            PlaybackServer(platform, """{"kind":"gateway","url":"https://media.example/movie.mp4","format":"mp4"}""").use { server ->
                val failure = assertFailsWith<RemoteFailure> {
                    server.remote.openPlayback(httpSource, "1", forceGateway = true, torrents = null, capability = { DeviceCapability() })
                }
                assertEquals("delivery_unsupported", failure.code)
                assertFalse(server.admissions.single().getValue("force_gateway").jsonPrimitive.boolean)
            }
        }
    }

    @Test fun castingUsesReceiverCapabilitiesEvenOnTelevision() = runBlocking {
        val receiver = castClientFacts(defaultMediaReceiverFacts)
        PlaybackServer(delivery = """{"kind":"gateway","url":"https://media.example/live.m3u8","format":"hls"}""").use { server ->
            val lease = server.remote.openPlayback(httpSource, "1", clientFacts = receiver, forceGateway = true, torrents = null,
                capability = { error("Casting does not probe the sender's decoder") })

            val admission = server.admissions.single()
            assertEquals(receiver, admission.getValue("client").jsonObject)
            assertTrue(admission.getValue("force_gateway").jsonPrimitive.boolean)
            assertTrue(lease.gateway)
            lease.close()
        }
    }

    @Test fun televisionTorrentKeepsNativeAuthorizationWithoutNetworkLanguageIntent() = runBlocking {
        val source = httpSource.copy(delivery = "torrent")
        val torrents = object : LocalTorrents {
            override val capability = buildJsonObject {
                put("version", 2)
                put("network_policy", NATIVE_TORRENT_POLICY)
            }

            override suspend fun negotiate(remote: RemoteConnection) = true

            override suspend fun acquire(remote: RemoteConnection, id: String, request: JsonObject, stage: (String) -> Unit) =
                object : LocalTorrentPlayback {
                    override val mediaUrl = "http://127.0.0.1:41999/media/torrent"
                    override val positionSeconds = 0.0
                    override suspend fun renew(stats: JsonObject?) = Unit
                    override suspend fun firstFrame() = Unit
                    override suspend fun close() = Unit
                }
        }
        PlaybackServer(delivery = """{"kind":"native_torrent"}""").use { server ->
            server.remote.bootstrap()
            server.remote.rankSources("1", listOf(source), RankingContext())
            val lease = server.remote.openPlayback(source, "1", torrents = torrents, capability = { DeviceCapability() })

            val admission = server.admissions.single()
            val client = admission.getValue("client").jsonObject
            assertEquals("android_tv", client.getValue("platform").jsonPrimitive.content)
            assertEquals(torrents.capability, client["native_torrent"])
            assertFalse(admission.getValue("force_gateway").jsonPrimitive.boolean)
            assertNull(admission["audio_language"])
            assertTrue(lease.input.localTorrent)
            assertFalse(lease.gateway)
            lease.close()
        }
    }

    @Test fun aTorrentWithoutItsRuntimeIsNeverRequested() = runBlocking {
        for (platform in listOf(ClientPlatform.AndroidPhone, ClientPlatform.AndroidTv)) PlaybackServer(platform = platform).use { server ->
            server.remote.bootstrap()
            val failure = assertFailsWith<NativeTorrentFailure> {
                server.remote.openPlayback(httpSource.copy(delivery = "torrent"), "1", torrents = null, capability = { DeviceCapability() })
            }
            assertFalse(failure.admitted)
            assertTrue(server.admissions.snapshot().isEmpty())
        }
    }

    private fun JsonObject.containers(): List<String> = getValue("containers").jsonArray.map { it.jsonPrimitive.content }

    private fun decoder(mime: String, height: Int, profile: Int, level: Int): DecoderFact {
        val profileLevel = CodecProfileLevel().also {
            it.profile = profile
            it.level = level
        }
        val (tenBit, maxLevel) = profileLevelFacts(mime, arrayOf(profileLevel))
        return DecoderFact(mime, hardware = true, maxHeight = height, tenBit = tenBit, maxLevel = maxLevel)
    }

    private class PlaybackServer(
        platform: ClientPlatform = ClientPlatform.AndroidTv,
        delivery: String = """{"kind":"direct","url":"https://media.example/movie.mp4","format":"original","required_audio_index":3}""",
    ) : AutoCloseable {
        private val previousPlatform = ViptvClientIdentity.platform
        private val previousVersion = BuildVersion.name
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

        init {
            ViptvClientIdentity.install(platform, previousVersion)
        }

        override fun close() {
            try {
                remote.close()
            } finally {
                ViptvClientIdentity.install(previousPlatform, previousVersion)
            }
        }
    }

    private val httpSource = SourceCandidate("s1", "addon:1", "Movie", delivery = "direct")
    private val hlsContainers = listOf("hls_fmp4", "hls_ts")
}
