package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class DesktopDirectPlayHttpTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private class MemoryStore(var raw: String? = null) : SourceMemoryStore {
        override fun read(): String? = raw
        override fun write(value: String) { raw = value }
    }

    private class TrackingTorrents : LocalTorrents {
        var negotiated = 0
        override val capability = buildJsonObject {
            put("version", 2)
            put("network_policy", NATIVE_TORRENT_POLICY)
        }
        override suspend fun negotiate(remote: RemoteConnection): Boolean {
            negotiated++
            return true
        }
        override suspend fun acquire(remote: RemoteConnection, id: String, request: JsonObject, stage: (String) -> Unit): LocalTorrentPlayback =
            object : LocalTorrentPlayback {
                override val mediaUrl = "http://127.0.0.1:41999/media/torrent"
                override val positionSeconds = 0.0
                override suspend fun renew(stats: JsonObject?) = Unit
                override suspend fun firstFrame() = Unit
                override suspend fun close() = Unit
            }
    }

    @Test fun desktopHttpSourceStaysDirectEvenWhenTheCallerRequestsGatewayFallback() = runBlocking {
        val calls = EngineRequests<String>()
        val admissions = EngineRequests<JsonObject>()
        val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            calls += "${request.method.value} $path"
            val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
            when {
                path == "/api/bootstrap" -> respond(
                    """{"contract_version":3,"preferred_source_discovery_supported":true,"playback_capabilities":{"required_audio_index":true},"identity":{"profile_id":"1","profiles":[{"id":"1","name":"Viewer"}]}}""",
                    headers = jsonHeaders,
                )
                path == "/api/profiles/1/source-ranking" -> respond(
                    """{"streams":[{"id":"vs-http-1","reuse_audio_language":"en"}],"best_match_id":"vs-http-1","best_match_ids":["vs-http-1"],"best_match_fully_matches":true,"source_reuse_supported":true,"source_reuse_ready":true,"source_reuse_ids":["vs-http-1"]}""",
                    headers = jsonHeaders,
                )
                path == "/api/playback" && request.method == HttpMethod.Post -> {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    admissions += body
                    val directEligible = body["client"]?.jsonObject?.get("can_play_direct")?.jsonPrimitive?.booleanOrNull == true &&
                        body["force_gateway"]?.jsonPrimitive?.booleanOrNull != true &&
                        body["audio_language"] == null
                    val delivery = if (directEligible)
                        """{"kind":"direct","url":"https://media.example/viptv-stream.m3u8","position":0,"required_audio_index":1}"""
                    else
                        """{"kind":"gateway","url":"https://gw.example/media/v/pb-1/index.m3u8","format":"hls","position":0}"""
                    respond("""{"id":"pb-1","status":"ready","renew_after_seconds":20,"delivery":$delivery}""", headers = jsonHeaders)
                }
                else -> respond("""{}""", headers = jsonHeaders)
            }
        }) { configureTransport() }

        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        try {
            remote.bootstrap()
            val source = SourceCandidate(
                id = "vs-http-1",
                provider_id = "vsources:1",
                label = "VIPTV 1080p",
                audio_languages = listOf("en"),
                delivery = "direct",
                presentation = SourcePresentation(provider_name = "vSources", source_id = "vidlink"),
            )
            remote.rankSources("1", listOf(source), RankingContext(reuse = SourceReuseContext(title = SourceReuseMemory("vsources:1", listOf("en"), "vSources", "vidlink"))))

            val torrents = TrackingTorrents()
            val lease = remote.openPlayback(source, "1", torrents = torrents)
            assertFalse(lease.gateway)
            assertFalse(lease.reopensForSeek)
            assertFalse(lease.input.localTorrent)
            assertEquals("https://media.example/viptv-stream.m3u8", lease.input.uri)
            assertEquals(1, lease.input.requiredAudioIndex)
            assertEquals(0, torrents.negotiated)

            val admission = admissions[0]
            assertEquals(false, admission["force_gateway"]?.jsonPrimitive?.boolean)
            assertNull(admission["audio_language"])
            val facts = admission.getValue("client").jsonObject
            assertEquals("desktop", facts["platform"]?.jsonPrimitive?.content)
            assertEquals(true, facts["can_play_direct"]?.jsonPrimitive?.boolean)
            assertEquals(true, facts["supports_required_audio_index"]?.jsonPrimitive?.boolean)
            assertNull(facts["native_torrent"])
            assertTrue(facts.getValue("max_width").jsonPrimitive.int in 2..16384)
            assertTrue(facts.getValue("max_height").jsonPrimitive.int in 2..16384)

            lease.firstFrame()
            assertFalse(calls.any { it.endsWith("/first-frame") })
            lease.close()

            val forced = remote.openPlayback(source, "1", forceGateway = true, torrents = torrents)
            assertFalse(forced.gateway)
            assertEquals(false, admissions[1]["force_gateway"]?.jsonPrimitive?.boolean)
            assertNull(admissions[1]["audio_language"])
            assertEquals(true, admissions[1].getValue("client").jsonObject["can_play_direct"]?.jsonPrimitive?.boolean)
            assertEquals(0, torrents.negotiated)
            forced.close()
        } finally {
            remote.close()
        }
    }

    @Test fun desktopRejectsAndReleasesAnUnexpectedGatewayDelivery() = runBlocking {
        val requests = EngineRequests<String>()
        val client = HttpClient(MockEngine { request ->
            requests += "${request.method.value} ${request.url.encodedPath}"
            val body = if (request.method == HttpMethod.Post)
                """{"id":"gateway-lease","status":"starting","delivery":null}"""
            else if (request.method == HttpMethod.Get)
                """{"id":"gateway-lease","status":"ready","delivery":{"kind":"gateway","url":"https://gw.example/media/index.m3u8"}}"""
            else "{}"
            respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        try {
            val source = SourceCandidate("http", "addon:1", "HTTP source", delivery = "direct")
            val failure = assertFailsWith<RemoteFailure> { remote.openPlayback(source, "1", torrents = null, capability = { DeviceCapability() }) }
            assertEquals("delivery_unsupported", failure.code)
            assertEquals(listOf("POST /api/playback", "GET /api/playback/gateway-lease", "DELETE /api/playback/gateway-lease"), requests)
        } finally {
            remote.close()
        }
    }

    private val nativeHosts = listOf("desktop", "android_tv", "android", "ios")
    private fun directClient(platform: String) = buildJsonObject {
        put("platform", platform)
        put("can_play_direct", true)
    }

    @Test fun nativeClientsReleaseUnexpectedGatewayDeliveryOnActiveLeaseRenewal() = runBlocking {
        for (platform in nativeHosts) rejectGatewayRenewal(platform)
    }

    private suspend fun rejectGatewayRenewal(platform: String) {
        val requests = EngineRequests<String>()
        val client = HttpClient(MockEngine { request ->
            val call = "${request.method.value} ${request.url.encodedPath}"
            requests += call
            val body = when (call) {
                "POST /api/playback" ->
                    """{"id":"lease","status":"ready","delivery":{"kind":"direct","url":"https://media.example/original.mkv"}}"""
                "POST /api/playback/lease/heartbeat" ->
                    """{"id":"lease","status":"ready","delivery":{"kind":"gateway","url":"https://gw.example/media/index.m3u8"}}"""
                else -> "{}"
            }
            respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        try {
            val source = SourceCandidate("http", "addon:1", "HTTP source", delivery = "direct")
            val lease = remote.openPlayback(source, "1", directClient(platform), torrents = null)
            assertEquals("delivery_unsupported", assertFailsWith<RemoteFailure> { lease.renew() }.code)
            assertEquals(listOf("POST /api/playback", "POST /api/playback/lease/heartbeat", "DELETE /api/playback/lease"), requests)
        } finally {
            remote.close()
        }
    }

    @Test fun nativeClientsReleaseUnexpectedGatewayPlansDuringPrepareRenewAndPromote() = runBlocking {
        val source = SourceCandidate("next", "addon:1", "Next episode", delivery = "direct")
        for (platform in nativeHosts) for (phase in listOf("prepare", "renew", "promote")) {
            val requests = EngineRequests<String>()
            val client = HttpClient(MockEngine { request ->
                val call = "${request.method.value} ${request.url.encodedPath}"
                requests += call
                val body = when (call) {
                    "POST /api/playback" -> {
                        val admission = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                        assertEquals(JsonPrimitive(false), admission["force_gateway"])
                        assertEquals(JsonPrimitive(true), admission["prepare"])
                        val plan = if (phase == "prepare") "gateway" else "direct"
                        """{"id":"prep","status":"prepared","plan":{"kind":"$plan"},"delivery":null}"""
                    }
                    "POST /api/playback/prep/heartbeat" ->
                        """{"id":"prep","status":"prepared","plan":{"kind":"gateway"},"delivery":null}"""
                    "POST /api/playback/prep/promote" ->
                        """{"id":"prep","status":"ready","delivery":{"kind":"gateway","url":"https://gw.example/media/index.m3u8"}}"""
                    else -> "{}"
                }
                respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
            }) { configureTransport() }
            val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
            try {
                val failure = assertFailsWith<RemoteFailure>(phase) {
                    val prepared = remote.preparePlayback(source, "1", directClient(platform), torrents = null)
                    when (phase) {
                        "renew" -> prepared.renew()
                        "promote" -> prepared.promote("current")
                    }
                }
                assertEquals("delivery_unsupported", failure.code, phase)
                assertEquals("DELETE /api/playback/prep", requests.last(), phase)
                assertEquals(if (phase == "prepare") 2 else 3, requests.size, phase)
            } finally {
                remote.close()
            }
        }
    }

    @Test fun desktopControllerBestMatchResumeDirectPlaysHttpSourceAndAppliesReuseAudioLocally() = runBlocking<Unit> {
        val admissions = EngineRequests<JsonObject>()
        val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
            when {
                path == "/api/bootstrap" -> respond(
                    """{"contract_version":3,"preferred_source_discovery_supported":true,"playback_capabilities":{"required_audio_index":true},"identity":{"profile_id":"1","profiles":[{"id":"1","name":"Viewer"}]}}""",
                    headers = jsonHeaders,
                )
                path == "/api/streams" && request.method == HttpMethod.Post ->
                    respond("""{"id":"job-1"}""", headers = jsonHeaders)
                path == "/api/streams/job-1" && request.method == HttpMethod.Get -> respond(
                    """{"events":[{"seq":1,"phase":"preferred","streams":[]},{"seq":2,"source":"vsources:1","streams":[{"id":"vs-resume-1","source_addon_id":"vsources:1","name":"VidLink 1080p","quality_height":1080,"audio_languages":["ja"],"delivery":"direct","presentation":{"provider_name":"VidLink","source_id":"vidlink"}}]}],"done":true,"phase":"preferred"}""",
                    headers = jsonHeaders,
                )
                path == "/api/profiles/1/source-ranking" -> respond(
                    """{"streams":[{"id":"vs-resume-1","reuse_audio_language":"ja"}],"best_match_id":"vs-resume-1","best_match_ids":["vs-resume-1"],"best_match_fully_matches":true,"source_reuse_supported":true,"source_reuse_ready":true,"source_reuse_preferred":true,"source_reuse_fully_matches":true,"source_reuse_ids":["vs-resume-1"],"automatic_source_ids":["vs-resume-1"]}""",
                    headers = jsonHeaders,
                )
                path == "/api/playback" && request.method == HttpMethod.Post -> {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    admissions += body
                    val directEligible = body["client"]?.jsonObject?.get("can_play_direct")?.jsonPrimitive?.booleanOrNull == true &&
                        body["force_gateway"]?.jsonPrimitive?.booleanOrNull != true &&
                        body["audio_language"] == null
                    val delivery = if (directEligible)
                        """{"kind":"direct","url":"https://media.example/viptv-direct.mp4","position":120.0}"""
                    else
                        """{"kind":"gateway","url":"https://gw.example/media/v/pb-gw/index.m3u8","format":"hls","position":0.0}"""
                    respond("""{"id":"pb-resume","status":"ready","renew_after_seconds":20,"delivery":$delivery}""", headers = jsonHeaders)
                }
                path.endsWith("/segments") -> respond("""{"segments":[]}""", headers = jsonHeaders)
                path.startsWith("/api/subtitles") -> respond(
                    """{"scope":{"account_id":"1","profile_id":"1","kind":"subtitles","revision":1},"candidates":[],"complete":true}""",
                    headers = jsonHeaders,
                )
                else -> respond("""{}""", headers = jsonHeaders)
            }
        }) { configureTransport() }

        val movie = Card(
            MediaIdentity("tt0111161", "movie", listOf(ExternalId("imdb", "tt0111161"))),
            provider_id = "simkl",
            title = "Example Movie",
            badges = emptyList(),
            progress = 0.25,
        )
        val fixture = LocalSetupFixture()
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(fixture.scope, fixture.store, bestMatchNoticeMillis = 1)
        controller.connection = remote
        controller.sourceMemory = SourceMemoryBook(MemoryStore())
        controller.capability = { DeviceCapability(maxHeight = 1080) }
        try {
            remote.bootstrap()
            controller.sourceMemory.remember(
                "1",
                movie,
                SourceCandidate(
                    "prev",
                    "vsources:1",
                    "VidLink 1080p",
                    audio_languages = listOf("ja"),
                    delivery = "direct",
                    presentation = SourcePresentation(provider_name = "VidLink", source_id = "vidlink"),
                ),
            )
            controller.mutable.value = ApplicationState(
                screen = Screen.Details,
                selectedProfile = "1",
                detail = DetailSnapshot(movie, episodes = emptyList()),
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")),
            )

            controller.playTitle(movie)
            withTimeout(WAIT_TIMEOUT) {
                while (controller.state.value.playback == null) delay(5)
            }

            val admission = admissions.single()
            assertEquals("desktop", admission.getValue("client").jsonObject["platform"]?.jsonPrimitive?.content)
            assertEquals(true, admission.getValue("client").jsonObject["can_play_direct"]?.jsonPrimitive?.boolean)
            assertEquals(false, admission["force_gateway"]?.jsonPrimitive?.boolean)
            assertNull(admission["audio_language"])

            val lease = assertNotNull(controller.remotePlayback)
            assertFalse(lease.gateway)
            assertFalse(lease.reopensForSeek)
            val input = assertNotNull(controller.state.value.playback)
            assertEquals("https://media.example/viptv-direct.mp4", input.uri)
            assertNull(input.remoteSeek)
            assertEquals("ja", input.preferences.preferred_audio_language)
        } finally {
            remote.close()
            fixture.close(controller)
        }
    }

    @Test fun gatewayOnlyClientsStillSendForceGatewayAndReuseAudioLanguage() = runBlocking {
        val admissions = EngineRequests<JsonObject>()
        val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
            when {
                path == "/api/bootstrap" -> respond(
                    """{"contract_version":3,"preferred_source_discovery_supported":true,"identity":{"profile_id":"1","profiles":[{"id":"1","name":"Viewer"}]}}""",
                    headers = jsonHeaders,
                )
                path == "/api/profiles/1/source-ranking" -> respond(
                    """{"streams":[{"id":"vs-http-1","reuse_audio_language":"en"}],"source_reuse_supported":true,"source_reuse_ready":true,"source_reuse_ids":["vs-http-1"]}""",
                    headers = jsonHeaders,
                )
                path == "/api/playback" && request.method == HttpMethod.Post -> {
                    admissions += Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    respond(
                        """{"id":"pb-gw","status":"ready","renew_after_seconds":20,"delivery":{"kind":"gateway","url":"https://gw.example/media/v/pb-gw/index.m3u8","format":"hls","position":0}}""",
                        headers = jsonHeaders,
                    )
                }
                else -> respond("""{}""", headers = jsonHeaders)
            }
        }) { configureTransport() }

        val remote = RemoteConnection("https://watch.example", store, client, browserMode = true)
        try {
            remote.bootstrap()
            val source = SourceCandidate("vs-http-1", "vsources:1", "VIPTV 1080p", delivery = "direct")
            remote.rankSources("1", listOf(source), RankingContext(reuse = SourceReuseContext(title = SourceReuseMemory("vsources:1", listOf("en")))))

            val webFacts = buildJsonObject {
                put("platform", "web"); put("can_play_direct", false)
                put("max_width", 1920); put("max_height", 1080)
                put("video_codecs", JsonArray(listOf(JsonPrimitive("h264"))))
                put("audio_codecs", JsonArray(listOf(JsonPrimitive("aac"))))
            }
            val webLease = remote.openPlayback(source, "1", clientFacts = webFacts, torrents = null)
            assertTrue(webLease.gateway)
            assertEquals(true, admissions[0]["force_gateway"]?.jsonPrimitive?.boolean)
            assertEquals("en", admissions[0]["audio_language"]?.jsonPrimitive?.content)

            val castFacts = buildJsonObject {
                put("kind", "cast_receiver")
                putJsonArray("audio_codecs") { add("aac") }
            }
            val castLease = remote.openPlayback(source, "1", clientFacts = castFacts, forceGateway = true, torrents = null)
            assertTrue(castLease.gateway)
            assertEquals(true, admissions[1]["force_gateway"]?.jsonPrimitive?.boolean)
            assertEquals("en", admissions[1]["audio_language"]?.jsonPrimitive?.content)
        } finally {
            remote.close()
        }
    }

    @Test fun desktopTorrentSourceStillNegotiatesNativeTorrentWithoutAudioLanguage() = runBlocking {
        val admissions = EngineRequests<JsonObject>()
        val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
            when {
                path == "/api/bootstrap" -> respond(
                    """{"contract_version":3,"preferred_source_discovery_supported":true,"playback_capabilities":{"required_audio_index":true},"identity":{"profile_id":"1","profiles":[{"id":"1","name":"Viewer"}]}}""",
                    headers = jsonHeaders,
                )
                path == "/api/profiles/1/source-ranking" -> respond(
                    """{"streams":[{"id":"tor-1","reuse_audio_language":"en"}],"source_reuse_supported":true,"source_reuse_ready":true,"source_reuse_ids":["tor-1"]}""",
                    headers = jsonHeaders,
                )
                path == "/api/playback" && request.method == HttpMethod.Post -> {
                    admissions += Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    respond(
                        """{"id":"pb-tor","status":"ready","renew_after_seconds":20,"delivery":{"kind":"native_torrent","live":false,"format":"original","position":0,"grant":{}}}""",
                        headers = jsonHeaders,
                    )
                }
                else -> respond("""{}""", headers = jsonHeaders)
            }
        }) { configureTransport() }

        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        try {
            remote.bootstrap()
            val source = SourceCandidate("tor-1", "addon:1", "Torrent 1080p", delivery = "torrent")
            remote.rankSources("1", listOf(source), RankingContext(reuse = SourceReuseContext(title = SourceReuseMemory("addon:1", listOf("en")))))

            val torrents = TrackingTorrents()
            val lease = remote.openPlayback(source, "1", torrents = torrents)
            assertFalse(lease.gateway)
            assertTrue(lease.input.localTorrent)
            assertEquals(1, torrents.negotiated)

            val admission = admissions.single()
            assertEquals(false, admission["force_gateway"]?.jsonPrimitive?.boolean)
            assertNull(admission["audio_language"])
            assertEquals(torrents.capability, admission.getValue("client").jsonObject["native_torrent"])
        } finally {
            remote.close()
        }
    }
}
