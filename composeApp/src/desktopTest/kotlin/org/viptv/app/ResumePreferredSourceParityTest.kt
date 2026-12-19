package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.player.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class ResumePreferredSourceParityTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private val movie = Card(
        MediaIdentity("tt1234567", "movie", listOf(ExternalId("imdb", "tt1234567"))),
        provider_id = "simkl",
        title = "Example Movie",
        badges = emptyList(),
        progress = 0.4,
    )

    private class MemoryStore(var raw: String? = null) : SourceMemoryStore {
        override fun read(): String? = raw
        override fun write(value: String) { raw = value }
    }

    private suspend fun settle(controller: ApplicationController) = withTimeout(WAIT_TIMEOUT) {
        while (true) {
            controller.sourceDetailJob?.join()
            val job = controller.job ?: return@withTimeout
            job.join()
            if (controller.job === job && controller.sourceDetailJob?.isActive != true) return@withTimeout
        }
    }

    @Test fun manualUnmarkedSourceSelectionIsReusedOnResumeAndExpandsWithExcludePreferredOnFailure() = runBlocking<Unit> {
        val streamRequests = EngineRequests<JsonObject>()
        val rankRequests = EngineRequests<JsonObject>()
        val playbackRequests = EngineRequests<JsonObject>()
        var streamJob = 0

        val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
            when {
                path == "/api/bootstrap" -> respond(
                    """{"contract_version":3,"preferred_source_discovery_supported":true,"identity":{"profile_id":"1","profiles":[{"id":"1","name":"Viewer"}]}}""",
                    headers = jsonHeaders,
                )
                path == "/api/streams" && request.method == HttpMethod.Post -> {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    streamRequests += body
                    streamJob++
                    respond("""{"id":"job-$streamJob"}""", headers = jsonHeaders)
                }
                path.startsWith("/api/streams/job-") && request.method == HttpMethod.Get -> {
                    val id = path.substringAfter("/api/streams/job-").toInt()
                    val req = streamRequests[id - 1]
                    val excluded = req["exclude_preferred_source"]?.jsonPrimitive?.booleanOrNull == true
                    val hasMemory = "remembered_source" in req
                    val payload = when {
                        !hasMemory -> """{"events":[{"seq":1,"source":"addon:other","streams":[{"id":"other-4k","source_addon_id":"addon:other","name":"Other 4K","quality_height":2160,"audio_languages":["en"],"presentation":{"provider_name":"Other","source_id":"other"}}]},{"seq":2,"source":"vsources:1","streams":[{"id":"vidlink-1","source_addon_id":"vsources:1","name":"VidLink 1080p","quality_height":1080,"audio_languages":[],"presentation":{"provider_name":"VidLink","source_id":"vidlink"}}]}],"done":true}"""
                        !excluded -> """{"events":[{"seq":1,"phase":"preferred","streams":[]},{"seq":2,"source":"vsources:1","streams":[{"id":"vidlink-resume","source_addon_id":"vsources:1","name":"VidLink 1080p","quality_height":1080,"audio_languages":[],"presentation":{"provider_name":"VidLink","source_id":"vidlink"}}]}],"done":true,"phase":"preferred"}"""
                        else -> """{"events":[{"seq":1,"phase":"fallback","streams":[]},{"seq":2,"source":"addon:other","streams":[{"id":"fallback-high","source_addon_id":"addon:other","name":"Other 4K","quality_height":2160,"audio_languages":["en"],"presentation":{"provider_name":"Other","source_id":"other"}},{"id":"fallback-reuse","source_addon_id":"addon:backup","name":"Backup 1080p","quality_height":1080,"audio_languages":["en"],"presentation":{"provider_name":"Backup","source_id":"backup"}}]}],"done":true,"phase":"fallback"}"""
                    }
                    respond(payload, headers = jsonHeaders)
                }
                path == "/api/profiles/1/source-ranking" -> {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    rankRequests += body
                    val ids = body.getValue("ids").jsonArray.map { it.jsonPrimitive.content }
                    val response = when {
                        "vidlink-resume" in ids -> """{"streams":[{"id":"vidlink-resume"}],"best_match_id":"vidlink-resume","best_match_ids":["vidlink-resume"],"best_match_fully_matches":true,"source_reuse_supported":true,"source_reuse_ready":true,"source_reuse_preferred":true,"source_reuse_fully_matches":true,"source_reuse_ids":["vidlink-resume"],"automatic_source_ids":["vidlink-resume"]}"""
                        "fallback-reuse" in ids -> """{"streams":[{"id":"fallback-high"},{"id":"fallback-reuse"}],"best_match_id":"fallback-high","best_match_ids":["fallback-high","fallback-reuse"],"best_match_fully_matches":true,"source_reuse_supported":true,"source_reuse_ready":true,"source_reuse_preferred":false,"source_reuse_fully_matches":true,"source_reuse_ids":["fallback-reuse","fallback-high"],"automatic_source_ids":["fallback-high","fallback-reuse"]}"""
                        else -> """{"streams":[{"id":"other-4k"},{"id":"vidlink-1"}],"best_match_id":"other-4k","best_match_ids":["other-4k","vidlink-1"],"best_match_fully_matches":true,"source_reuse_supported":true,"source_reuse_ready":false,"source_reuse_preferred":false,"source_reuse_fully_matches":false,"source_reuse_ids":[],"automatic_source_ids":["other-4k","vidlink-1"]}"""
                    }
                    respond(response, headers = jsonHeaders)
                }
                path == "/api/playback" && request.method == HttpMethod.Post -> {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    playbackRequests += body
                    val streamId = body.getValue("stream_id").jsonPrimitive.content
                    respond(
                        """{"id":"pb-$streamId","status":"ready","renew_after_seconds":30,"delivery":{"kind":"direct","url":"https://media.example/$streamId","position":120.0,"audio_tracks":[{"index":0,"language":"en","selected":true}]}}""",
                        headers = jsonHeaders,
                    )
                }
                path.startsWith("/api/playback/") && request.method == HttpMethod.Delete ->
                    respond("""{}""", headers = jsonHeaders)
                path.startsWith("/api/playback/") && path.endsWith("/segments") ->
                    respond("""{"segments":[]}""", headers = jsonHeaders)
                path.startsWith("/api/subtitles") ->
                    respond("""{"scope":{"account_id":"1","profile_id":"1","kind":"subtitles","revision":1},"candidates":[],"complete":true}""", headers = jsonHeaders)
                path.startsWith("/api/meta/") ->
                    respond("""{"item":{"identity":{"id":"tt1234567","kind":"movie","ids":[{"namespace":"imdb","value":"tt1234567"}]},"provider_id":"simkl","title":"Example Movie","badges":[],"progress":0.4},"episodes":[],"seasons":[],"recommendations":[]}""", headers = jsonHeaders)
                else -> respond("""{}""", headers = jsonHeaders)
            }
        }) { configureTransport() }

        val fixture = LocalSetupFixture()
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(fixture.scope, fixture.store, bestMatchNoticeMillis = 1)
        controller.connection = remote
        controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
            connection.openPlayback(candidate, profile, buildJsonObject { put("platform", "desktop"); put("can_play_direct", true) },
                forceGateway, position, torrents = null, stage = stage)
        }
        controller.sourceMemory = SourceMemoryBook(MemoryStore())
        controller.capability = { DeviceCapability(maxHeight = 1080) }
        try {
            remote.bootstrap()
            assertTrue(remote.preferredSourceDiscoverySupported)
            assertTrue(remote.sourceReuseSupported, "bootstrap must prime sourceReuseSupported from preferred_source_discovery_supported")

            controller.mutable.value = ApplicationState(
                screen = Screen.Details,
                selectedProfile = "1",
                detail = DetailSnapshot(movie, episodes = emptyList()),
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")),
            )

            // 1. User opens source picker and manually selects unmarked VidLink source (not the top-ranked 4K source).
            controller.chooseSource(movie)
            settle(controller)
            assertEquals(Screen.Sources, controller.state.value.screen)
            val chosen = controller.state.value.sources.first { it.id == "vidlink-1" }
            controller.playSource(chosen)
            settle(controller)

            // Player probes an audio language ("en") on the unmarked stream and presents a frame.
            val playing = controller.state.value.playback ?: fail("expected playback to open")
            controller.observePlaybackFor(
                playing,
                PlayerFact.Tracks(PlaybackTracks(audio = listOf(PlaybackTrack(0, "English", true, "en")))),
            )
            controller.observePlaybackFor(playing, PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted))

            val saved = controller.sourceMemory.entry("1", movie) ?: fail("manual pick must be remembered")
            assertEquals("vsources:1", saved.provider_id)
            assertEquals("vidlink", saved.source_id)
            assertEquals("VidLink", saved.provider_name)
            assertEquals(emptyList(), saved.languages, "unmarked sources must stay unmarked so preferred reuse never self-rejects them")

            // 2. User returns to the info page and clicks Resume.
            controller.closePlayer()
            controller.backSources()
            assertEquals(Screen.Details, controller.state.value.screen)

            val rankCountBeforeResume = rankRequests.size
            controller.playTitle(movie)
            settle(controller)

            // Resume must reuse the originally selected source without querying other providers or probing ranking twice.
            assertEquals(Screen.Player, controller.state.value.screen)
            assertEquals("vidlink-resume", controller.state.value.playingSource?.id)
            assertEquals(2, streamRequests.size)
            val resumeStream = streamRequests.last()
            val rememberedWire = resumeStream.getValue("remembered_source").jsonObject
            assertEquals("vsources:1", rememberedWire["provider_id"]?.jsonPrimitive?.content)
            assertEquals("vidlink", rememberedWire["source_id"]?.jsonPrimitive?.content)
            assertEquals(emptyList(), rememberedWire["audio_languages"]?.jsonArray?.map { it.jsonPrimitive.content })
            assertNull(resumeStream["exclude_preferred_source"])
            assertEquals(1, rankRequests.size - rankCountBeforeResume, "primed sourceReuseSupported avoids an un-contextualized ranking probe")
            assertTrue("remembered_source" in rankRequests.last())

            // 3. If the preferred source fails before first frame, expansion sends exclude_preferred_source=true
            //    and walks server source_reuse_ids order ("fallback-reuse") even though ranked.rows lists "fallback-high" first.
            controller.observePlaybackFor(controller.state.value.playback, PlayerFact.Failed)
            val recovered = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback?.id == "pb-fallback-reuse" } }
            assertEquals("fallback-reuse", recovered.playingSource?.id)
            assertEquals(3, streamRequests.size)
            assertEquals(true, streamRequests.last()["exclude_preferred_source"]?.jsonPrimitive?.boolean)
        } finally {
            remote.close()
            fixture.close(controller)
        }
    }

    @Test fun resumeMatchesRememberedSourceAcrossSimklAndImdbCardIdentities() = runBlocking<Unit> {
        val fixture = LocalSetupFixture()
        val simklShow = Card(
            MediaIdentity("simkl:42", "series", listOf(ExternalId("imdb", "tt1561755"))),
            provider_id = "simkl",
            title = "Cross-Provider Show",
            badges = emptyList(),
        )
        val simklEpisode = simklShow.copy(
            identity = MediaIdentity("simkl:42:1:1", "series", emptyList(), EpisodeCoordinates("aired", 1, 1)),
            parent_identity = simklShow.identity,
            title = "Episode 1",
        )
        val imdbShow = Card(
            MediaIdentity("tt1561755", "series", emptyList()),
            provider_id = "addon:cinemeta",
            title = "Cross-Provider Show",
            badges = emptyList(),
        )
        val imdbEpisode = imdbShow.copy(
            identity = MediaIdentity("tt1561755:1:1", "series", emptyList(), EpisodeCoordinates("aired", 1, 1)),
            parent_identity = imdbShow.identity,
            title = "Episode 1",
            progress = 0.5,
        )
        val preferred = SourceCandidate(
            "pref-1",
            "vsources:1",
            "VidLink",
            audio_languages = emptyList(),
            presentation = SourcePresentation(provider_name = "VidLink", source_id = "vidlink"),
        )
        val other = SourceCandidate(
            "other-1",
            "addon:other",
            "Other 4K",
            quality_height = 2160,
            audio_languages = listOf("en"),
            presentation = SourcePresentation(provider_name = "Other", source_id = "other"),
        )
        val opened = EngineRequests<String>()
        var capturedReuse: SourceReuseContext? = null

        val device = object : LocalConnection by fixture.local, PreferredSourceDiscovery {
            override suspend fun discoverSources(profile: String, card: Card, context: RankingContext, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                capturedReuse = context.reuse
                return SourcesOutcome(listOf(other, preferred), discoveryPhase = "preferred").also(publish)
            }
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources =
                RankedSources(
                    sources,
                    interimSourceGroups(sources),
                    reuseSupported = true,
                    reuseIds = listOf(preferred.id, other.id),
                    reuseReady = true,
                    reusePreferred = true,
                    reuseReadyDeclared = true,
                )
            override suspend fun openSource(id: String): PlaybackInput {
                opened += id
                return PlaybackInput(id, "https://media.example/$id", profileId = "default")
            }
        }

        val controller = ApplicationController(fixture.scope, fixture.store, bestMatchNoticeMillis = 1)
        controller.local = device
        controller.sourceMemory = SourceMemoryBook(MemoryStore())
        controller.capability = { DeviceCapability(maxHeight = 1080) }
        try {
            // Manually pick and play preferred source via the Simkl-backed episode card.
            controller.mutable.value = ApplicationState(
                screen = Screen.Sources,
                selectedProfile = "default",
                localMode = true,
                sourceTitle = simklEpisode,
                sources = listOf(other, preferred),
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")),
            )
            controller.playSource(preferred)
            settle(controller)
            controller.observePlaybackFor(controller.state.value.playback, PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted))

            // Return to Details now backed by the IMDb/Cinemeta identity and click Resume.
            controller.closePlayer()
            controller.mutable.value = controller.state.value.copy(
                screen = Screen.Details,
                detail = DetailSnapshot(imdbShow, episodes = listOf(imdbEpisode)),
            )
            controller.playTitle(imdbEpisode)
            settle(controller)

            assertEquals("vidlink", capturedReuse?.title?.sourceId)
            assertEquals("vsources:1", capturedReuse?.title?.providerId)
            assertEquals(listOf("pref-1", "pref-1"), opened)
            assertEquals("pref-1", controller.state.value.playingSource?.id)
        } finally {
            fixture.close(controller)
        }
    }

    @Test fun legacyServerWaitsForPreferredSourceInsteadOfStartingNonPreferredEarly() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        val firstBatchRanked = CompletableDeferred<Unit>()
        val streamRequests = EngineRequests<JsonObject>()
        val rankRequests = EngineRequests<JsonObject>()
        val opened = EngineRequests<String>()
        var poll = 0

        val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
            when {
                path == "/api/bootstrap" -> respond(
                    """{"contract_version":3,"preferred_source_discovery_supported":false,"identity":{"profile_id":"1","profiles":[{"id":"1","name":"Viewer"}]}}""",
                    headers = jsonHeaders,
                )
                path == "/api/streams" && request.method == HttpMethod.Post -> {
                    streamRequests += Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    respond("""{"id":"legacy-job"}""", headers = jsonHeaders)
                }
                path == "/api/streams/legacy-job" && request.method == HttpMethod.Get -> {
                    poll++
                    if (poll == 1) {
                        respond(
                            """{"events":[{"seq":1,"source":"addon:other","streams":[{"id":"other-early","source_addon_id":"addon:other","name":"Other 4K","quality_height":2160,"audio_languages":["en"]}]}],"done":false}""",
                            headers = jsonHeaders,
                        )
                    } else {
                        gate.await()
                        respond(
                            """{"events":[{"seq":2,"source":"addon:chosen","streams":[{"id":"chosen-late","source_addon_id":"addon:chosen","name":"Chosen 1080p","quality_height":1080,"audio_languages":["en"],"presentation":{"provider_name":"Chosen","source_id":"chosen-src"}}]}],"done":true}""",
                            headers = jsonHeaders,
                        )
                    }
                }
                path == "/api/profiles/1/source-ranking" -> {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    rankRequests += body
                    val ids = body.getValue("ids").jsonArray.map { it.jsonPrimitive.content }
                    if ("chosen-late" in ids) {
                        respond(
                            """{"streams":[{"id":"other-early"},{"id":"chosen-late"}],"best_match_id":"other-early","best_match_ids":["other-early","chosen-late"],"best_match_fully_matches":true,"source_reuse_supported":true,"source_reuse_ready":true,"source_reuse_preferred":true,"source_reuse_fully_matches":true,"source_reuse_ids":["chosen-late","other-early"],"automatic_source_ids":["other-early","chosen-late"]}""",
                            headers = jsonHeaders,
                        )
                    } else {
                        if ("remembered_source" in body) firstBatchRanked.complete(Unit)
                        respond(
                            """{"streams":[{"id":"other-early"}],"best_match_id":"other-early","best_match_ids":["other-early"],"best_match_fully_matches":true,"source_reuse_supported":true,"source_reuse_ready":true,"source_reuse_preferred":false,"source_reuse_fully_matches":true,"source_reuse_ids":["other-early"],"automatic_source_ids":["other-early"]}""",
                            headers = jsonHeaders,
                        )
                    }
                }
                path == "/api/playback" && request.method == HttpMethod.Post -> {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    val streamId = body.getValue("stream_id").jsonPrimitive.content
                    opened += streamId
                    respond(
                        """{"id":"pb-$streamId","status":"ready","renew_after_seconds":30,"delivery":{"kind":"direct","url":"https://media.example/$streamId","position":60.0}}""",
                        headers = jsonHeaders,
                    )
                }
                path.startsWith("/api/playback/") && request.method == HttpMethod.Delete ->
                    respond("""{}""", headers = jsonHeaders)
                path.startsWith("/api/playback/") && path.endsWith("/segments") ->
                    respond("""{"segments":[]}""", headers = jsonHeaders)
                path.startsWith("/api/subtitles") ->
                    respond("""{"scope":{"account_id":"1","profile_id":"1","kind":"subtitles","revision":1},"candidates":[],"complete":true}""", headers = jsonHeaders)
                else -> respond("""{}""", headers = jsonHeaders)
            }
        }) { configureTransport() }

        val fixture = LocalSetupFixture()
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(fixture.scope, fixture.store, bestMatchNoticeMillis = 1)
        controller.connection = remote
        controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
            connection.openPlayback(candidate, profile, buildJsonObject { put("platform", "desktop"); put("can_play_direct", true) },
                forceGateway, position, torrents = null, stage = stage)
        }
        controller.sourceMemory = SourceMemoryBook(MemoryStore())
        controller.capability = { DeviceCapability(maxHeight = 1080) }
        try {
            remote.bootstrap()
            assertFalse(remote.preferredSourceDiscoverySupported)
            assertFalse(remote.sourceReuseSupported)

            controller.sourceMemory.remember(
                "1",
                movie,
                SourceCandidate(
                    "prev",
                    "addon:chosen",
                    "Chosen 1080p",
                    audio_languages = listOf("en"),
                    presentation = SourcePresentation(provider_name = "Chosen", source_id = "chosen-src"),
                ),
            )
            controller.mutable.value = ApplicationState(
                screen = Screen.Details,
                selectedProfile = "1",
                detail = DetailSnapshot(movie, episodes = emptyList()),
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")),
            )

            controller.playTitle(movie)
            withTimeout(WAIT_TIMEOUT) { firstBatchRanked.await() }
            delay(50)
            // Legacy server stripped source_reuse_ready; non-preferred batch must NOT start early.
            assertTrue(opened.isEmpty(), "must wait for preferred source instead of starting non-preferred early batch")
            assertFalse("remembered_source" in streamRequests.single(), "legacy server must not receive remembered_source on /api/streams")
            assertNull(rankRequests.last().getValue("remembered_source").jsonObject["source_id"], "legacy server must strip source_id")

            gate.complete(Unit)
            settle(controller)

            assertEquals(listOf("chosen-late"), opened)
            assertEquals("chosen-late", controller.state.value.playingSource?.id)
        } finally {
            gate.complete(Unit)
            remote.close()
            fixture.close(controller)
        }
    }
}
