package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.headersOf
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Rule
import org.viptv.app.connection.DeviceCapability
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.RankingContext
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.SourcesOutcome
import org.viptv.app.connection.interimSourceGroups
import org.viptv.app.connection.openPlayback
import org.viptv.app.features.details.DetailsScreen
import org.viptv.app.features.details.RESTART_LABEL
import org.viptv.app.features.details.detailItem
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.PlaybackLeaseOpener
import org.viptv.app.state.Screen
import org.viptv.app.state.SourceMemoryBook
import org.viptv.app.state.SourceMemoryStore
import org.viptv.app.state.backSources
import org.viptv.app.state.chooseSource
import org.viptv.app.state.closePlayer
import org.viptv.app.state.observePlaybackFor
import org.viptv.app.state.playSource
import org.viptv.app.state.playTitle
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.ExternalId
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DetailsPlayResumeTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val sessionStore = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private class MemoryStore(var raw: String? = null) : SourceMemoryStore {
        override fun read(): String? = raw
        override fun write(value: String) { raw = value }
    }

    private val movie = Card(
        MediaIdentity("tt1304000", "movie", listOf(ExternalId("imdb", "tt1304000"))),
        provider_id = "simkl",
        title = "Example Film",
        badges = emptyList(),
        metadata = CardMetadata(year = 2025, runtime_minutes = 100),
    )

    private fun settle(clock: ControllerClock, controller: ApplicationController) {
        while (true) {
            controller.sourceDetailJob?.let { read -> clock.until(what = "the source detail read") { read.isCompleted } }
            val job = controller.job ?: break
            clock.until(what = "the controller's job") { job.isCompleted }
            if (controller.job === job && controller.sourceDetailJob?.isActive != true) break
        }
    }

    private fun settleQuiet(clock: ControllerClock, controller: ApplicationController) {
        while (true) {
            controller.progressJob?.let { progress -> clock.until(what = "the progress write") { progress.isCompleted } }
            val quiet = controller.quietJob ?: return
            clock.until(what = "the quiet refresh") { quiet.isCompleted }
            if (controller.quietJob === quiet && controller.progressJob?.isActive != true) return
        }
    }

    private fun ImageComposeScene.merged(): List<SemanticsNode> =
        semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }

    private fun SemanticsNode.texts(): List<String> =
        config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    private fun SemanticsNode.described(): List<String> =
        config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    @Test fun playStartsQuietlyInBestMatchModeWhileChooseSourceOpensPicker() {
        val fixture = LocalSetupFixture()
        val clock = fixture.clock
        val discoveryGate = CompletableDeferred<Unit>()
        val opened = RecordedList<String>()
        val best = SourceCandidate("best-1080", "addon:best", "Best 1080p", quality_height = 1080,
            presentation = SourcePresentation(provider_name = "BestAddon", source_id = "best-src"))
        val other = SourceCandidate("other-720", "addon:other", "Other 720p", quality_height = 720,
            presentation = SourcePresentation(provider_name = "OtherAddon", source_id = "other-src"))

        val device = object : LocalConnection by fixture.local {
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                discoveryGate.await()
                val found = listOf(best, other)
                publish(SourcesOutcome(found))
                return SourcesOutcome(found)
            }
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources =
                RankedSources(sources, interimSourceGroups(sources), bestMatchFullyMatches = true)
            override suspend fun openSource(id: String): PlaybackInput {
                opened += id
                return PlaybackInput(id, "https://media.example/$id", profileId = "default")
            }
        }

        val controller = ApplicationController(fixture.scope, fixture.store, localFactory = { device })
        controller.local = device
        controller.sourceMemory = SourceMemoryBook(MemoryStore())
        controller.capability = { DeviceCapability(maxHeight = 1080) }
        controller.mutable.value = ApplicationState(
            screen = Screen.Details,
            selectedProfile = "default",
            localMode = true,
            detail = DetailSnapshot(movie, episodes = emptyList()),
            preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")),
        )
        try {
            discoveryGate.complete(Unit)
            controller.chooseSource(movie)
            settle(clock, controller)
            assertEquals(Screen.Sources, controller.state.value.screen, "Sources button opens the source picker")
            assertTrue(opened.isEmpty(), "Sources button never auto-starts playback")

            controller.backSources()
            assertEquals(Screen.Details, controller.state.value.screen)

            val hold = CompletableDeferred<Unit>()
            val gatedDevice = object : LocalConnection by device {
                override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                    hold.await()
                    return device.sources(profile, card, publish)
                }
            }
            controller.local = gatedDevice

            controller.playTitle(movie)
            assertEquals(Screen.Player, controller.state.value.screen, "Play in best-match mode enters Screen.Player immediately while resolving")
            assertNotNull(controller.state.value.startup)
            assertTrue(controller.state.value.findingSources)

            hold.complete(Unit)
            settle(clock, controller)
            assertEquals(Screen.Player, controller.state.value.screen)
            assertEquals(listOf("best-1080"), opened)
        } finally {
            fixture.close(controller)
        }
    }

    @Test fun moviePlaybackReturnUpdatesPlayButtonToResumeAndReusesJustPlayedSource() {
        val streamRequests = EngineRequests<JsonObject>()
        var streamJob = 0
        var savedProgress: Double? = null
        val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
        val fixture = LocalSetupFixture()
        val clock = fixture.clock

        val client = clock.server { request ->
            val path = request.url.encodedPath
            when {
                path == "/api/bootstrap" -> {
                    val cards = savedProgress?.let { listOf(movie.copy(progress = it)) }.orEmpty()
                    val home = HomeSnapshot(
                        Scope("server", "owner", "1", if (cards.isEmpty()) 1 else 2),
                        revision = if (cards.isEmpty()) 1 else 2,
                        rows = listOf(HomeRow(id = CONTINUE_ROW, title = "Continue Watching", provider_id = "library",
                            state = if (cards.isEmpty()) RowState.EMPTY else RowState.READY, cards = cards)),
                        complete = true,
                    )
                    respond(buildJsonObject {
                        put("contract_version", 3)
                        put("preferred_source_discovery_supported", true)
                        put("identity", Json.parseToJsonElement("""{"profile_id":"1","profiles":[{"id":"1","name":"Viewer"}]}"""))
                        put("home", Json.encodeToJsonElement(HomeSnapshot.serializer(), home))
                    }.toString(), headers = jsonHeaders)
                }
                path == "/api/profiles/1/progress" && request.method == HttpMethod.Put -> {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    val record = body.getValue("record").jsonObject
                    val pos = record.getValue("position_millis").jsonPrimitive.content.toDouble()
                    val dur = record.getValue("duration_millis").jsonPrimitive.content.toDouble()
                    val ended = body.getValue("ended").jsonPrimitive.booleanOrNull == true
                    savedProgress = if (ended || dur <= 0.0) null else (pos / dur).coerceIn(0.0, 1.0)
                    respond("""{"ok":true}""", headers = jsonHeaders)
                }
                path == "/api/meta/movie/tt1304000" -> {
                    respond(Json.encodeToString(DetailSnapshot.serializer(), DetailSnapshot(movie.copy(progress = null), episodes = emptyList())),
                        headers = jsonHeaders)
                }
                path == "/api/streams" && request.method == HttpMethod.Post -> {
                    streamRequests += Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    streamJob++
                    respond("""{"id":"job-$streamJob"}""", headers = jsonHeaders)
                }
                path.startsWith("/api/streams/job-") && request.method == HttpMethod.Get -> {
                    val id = path.substringAfter("/api/streams/job-").toInt()
                    val req = streamRequests[id - 1]
                    val hasMemory = "remembered_source" in req
                    val payload = if (!hasMemory) {
                        """{"events":[{"seq":1,"source":"addon:top","streams":[{"id":"top-4k","source_addon_id":"addon:top","name":"Top 4K","quality_height":2160,"audio_languages":["en"],"presentation":{"provider_name":"Top","source_id":"top"}}]},{"seq":2,"source":"vsources:1","streams":[{"id":"chosen-1080","source_addon_id":"vsources:1","name":"VidLink 1080p","quality_height":1080,"audio_languages":[],"presentation":{"provider_name":"VidLink","source_id":"vidlink"}}]}],"done":true}"""
                    } else {
                        """{"events":[{"seq":1,"phase":"preferred","streams":[]},{"seq":2,"source":"vsources:1","streams":[{"id":"reused-1080","source_addon_id":"vsources:1","name":"VidLink 1080p","quality_height":1080,"audio_languages":[],"presentation":{"provider_name":"VidLink","source_id":"vidlink"}}]}],"done":true,"phase":"preferred"}"""
                    }
                    respond(payload, headers = jsonHeaders)
                }
                path == "/api/profiles/1/source-ranking" -> {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    val ids = body.getValue("ids").jsonArray.map { it.jsonPrimitive.content }
                    val payload = if ("reused-1080" in ids) {
                        """{"streams":[{"id":"reused-1080"}],"best_match_id":"reused-1080","best_match_ids":["reused-1080"],"best_match_fully_matches":true,"source_reuse_supported":true,"source_reuse_ready":true,"source_reuse_preferred":true,"source_reuse_fully_matches":true,"source_reuse_ids":["reused-1080"],"automatic_source_ids":["reused-1080"]}"""
                    } else {
                        """{"streams":[{"id":"top-4k"},{"id":"chosen-1080"}],"best_match_id":"top-4k","best_match_ids":["top-4k","chosen-1080"],"best_match_fully_matches":true,"source_reuse_supported":true,"source_reuse_ready":false,"source_reuse_preferred":false,"source_reuse_fully_matches":false,"source_reuse_ids":[],"automatic_source_ids":["top-4k","chosen-1080"]}"""
                    }
                    respond(payload, headers = jsonHeaders)
                }
                path == "/api/playback" && request.method == HttpMethod.Post -> {
                    val streamId = Json.parseToJsonElement((request.body as TextContent).text).jsonObject.getValue("stream_id").jsonPrimitive.content
                    respond("""{"id":"pb-$streamId","status":"ready","renew_after_seconds":30,"delivery":{"kind":"direct","url":"https://media.example/$streamId","position":0}}""",
                        headers = jsonHeaders)
                }
                path.startsWith("/api/playback/") && request.method == HttpMethod.Delete -> respond("""{}""", headers = jsonHeaders)
                path.startsWith("/api/playback/") && path.endsWith("/segments") -> respond("""{"segments":[]}""", headers = jsonHeaders)
                path.startsWith("/api/subtitles") -> respond("""{"scope":{"account_id":"1","profile_id":"1","kind":"subtitles","revision":1},"candidates":[],"complete":true}""", headers = jsonHeaders)
                else -> respond("""{}""", headers = jsonHeaders)
            }
        }

        val remote = RemoteConnection("https://watch.example", sessionStore, client, browserMode = false)
        val controller = ApplicationController(fixture.scope, fixture.store, bestMatchNoticeMillis = 1)
        controller.connection = remote
        controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
            connection.openPlayback(candidate, profile, buildJsonObject { put("platform", "desktop"); put("can_play_direct", true) },
                forceGateway, position, torrents = null, stage = stage)
        }
        controller.sourceMemory = SourceMemoryBook(MemoryStore())
        controller.capability = { DeviceCapability(maxHeight = 1080) }
        try {
            val boot = clock.act { remote.bootstrap() }
            controller.mutable.value = ApplicationState(
                screen = Screen.Details,
                selectedProfile = "1",
                home = boot.home,
                detail = DetailSnapshot(movie, episodes = emptyList()),
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")),
            )

            controller.chooseSource(movie)
            settle(clock, controller)
            controller.playSource(controller.state.value.sources.first { it.id == "chosen-1080" })
            settle(clock, controller)
            val input = assertNotNull(controller.state.value.playback)
            controller.observePlaybackFor(input, PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted))
            controller.observePlaybackFor(input, PlayerFact.Progress(2_700_000, 6_000_000))

            controller.closePlayer()
            controller.backSources()
            assertEquals(Screen.Details, controller.state.value.screen)
            assertEquals(0.45, controller.state.value.detail?.item?.progress ?: 0.0, 0.001,
                "movie progress updates immediately on return before quiet refresh completes")

            settleQuiet(clock, controller)
            assertEquals(0.45, controller.state.value.detail?.item?.progress ?: 0.0, 0.001,
                "movie progress stays populated after reloadDetailQuietly")

            val layouts = listOf(
                Triple("desktop", 1280 to 800, Triple(false, false, false)),
                Triple("phone", 390 to 844, Triple(false, false, false)),
                Triple("tablet", 1280 to 800, Triple(false, true, false)),
                Triple("browser", 1280 to 900, Triple(false, false, true)),
                Triple("tv", 1920 to 1080, Triple(true, false, false)),
            )
            for ((name, dims, flags) in layouts) {
                val (television, tablet, browser) = flags
                val scene = ImageComposeScene(dims.first, dims.second, Density(1f)) {
                    ViptvTheme(television = television, pointer = !television) {
                        Box(Modifier.fillMaxSize().background(Palette.background)) {
                            val state by controller.state.collectAsState()
                            val continuing = state.home?.rows?.find { it.id == CONTINUE_ROW }?.cards.orEmpty()
                            DetailsScreen(
                                state.detail,
                                busy = false,
                                error = null,
                                back = {},
                                sources = controller::playTitle,
                                television = television,
                                tablet = tablet,
                                browser = browser,
                                chooseSource = controller::chooseSource,
                                playFromStart = {},
                                continuing = continuing,
                            )
                        }
                    }
                }
                try {
                    repeat(12) { scene.render(it * 16_666_667L).close() }
                    val nodes = scene.merged()
                    val allTexts = nodes.flatMap { it.texts() }
                    assertTrue("Resume" in allTexts, "$name must show Resume after playback return: $allTexts")
                    if (!tablet && !browser) {
                        assertTrue("55m left" in allTexts, "$name must show remaining time: $allTexts")
                    }
                    assertTrue(nodes.any { node ->
                        node.config.contains(SemanticsActions.OnClick) &&
                            (RESTART_LABEL in node.texts() || RESTART_LABEL in node.described())
                    }, "$name must offer Play from the beginning")
                } finally {
                    scene.close()
                }
            }

            controller.playTitle(controller.state.value.detail!!.item)
            settle(clock, controller)
            assertEquals(Screen.Player, controller.state.value.screen)
            assertEquals("reused-1080", controller.state.value.playingSource?.id)
            assertEquals(2, streamRequests.size)
            val remembered = streamRequests.last().getValue("remembered_source").jsonObject
            assertEquals("vsources:1", remembered["provider_id"]?.jsonPrimitive?.content)
            assertEquals("vidlink", remembered["source_id"]?.jsonPrimitive?.content)

            val resumed = assertNotNull(controller.state.value.playback)
            controller.observePlaybackFor(resumed, PlayerFact.Progress(5_900_000, 6_000_000))
            controller.observePlaybackFor(resumed, PlayerFact.Status("Ended"))
            controller.closePlayer()
            controller.backSources()
            settleQuiet(clock, controller)
            assertNull(controller.state.value.detail?.item?.progress, "completed movie clears resume progress")
        } finally {
            remote.close()
            fixture.close(controller)
        }
    }

    @Test fun automaticBestMatchPlaybackIsRememberedForTitleReuseWithoutOverwritingCrossTitleManual() {
        val fixture = LocalSetupFixture()
        val clock = fixture.clock
        val best = SourceCandidate("best-1", "addon:best", "Best 1080p", quality_height = 1080,
            audio_languages = listOf("en"), presentation = SourcePresentation(provider_name = "Best", source_id = "best"))
        val other = SourceCandidate("other-1", "addon:other", "Other 4K", quality_height = 2160,
            audio_languages = listOf("en"), presentation = SourcePresentation(provider_name = "Other", source_id = "other"))
        val opened = RecordedList<String>()
        var capturedContext: RankingContext? = null

        val device = object : LocalConnection by fixture.local {
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                val found = listOf(other, best)
                publish(SourcesOutcome(found))
                return SourcesOutcome(found)
            }
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources {
                capturedContext = context
                val ranked = if (context.reuse.title?.providerId == "addon:best") listOf(best, other) else listOf(best, other)
                return RankedSources(
                    ranked,
                    interimSourceGroups(ranked),
                    bestMatchFullyMatches = true,
                    reuseSupported = true,
                    reuseIds = if (context.reuse.title?.providerId == "addon:best") listOf(best.id) else emptyList(),
                    reuseReady = context.reuse.title?.providerId == "addon:best",
                    reusePreferred = context.reuse.title?.providerId == "addon:best",
                    reuseReadyDeclared = context.reuse.title?.providerId == "addon:best",
                )
            }
            override suspend fun openSource(id: String): PlaybackInput {
                opened += id
                return PlaybackInput(id, "https://media.example/$id", profileId = "default")
            }
        }

        val controller = ApplicationController(fixture.scope, fixture.store, localFactory = { device })
        controller.local = device
        controller.sourceMemory = SourceMemoryBook(MemoryStore())
        controller.sourceMemory.setAcross("default", true)
        controller.capability = { DeviceCapability(maxHeight = 1080) }
        controller.mutable.value = ApplicationState(
            screen = Screen.Details,
            selectedProfile = "default",
            localMode = true,
            detail = DetailSnapshot(movie, episodes = emptyList()),
            preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")),
        )
        try {
            controller.playTitle(movie)
            settle(clock, controller)
            assertEquals(Screen.Player, controller.state.value.screen)
            assertEquals(listOf("best-1"), opened)
            controller.observePlaybackFor(controller.state.value.playback, PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted))
            assertEquals("addon:best", controller.sourceMemory.entry("default", movie)?.provider_id,
                "first-frame automatic start is remembered for this title")
            assertNull(controller.sourceMemory.choice("default", movie.copy(identity = MediaIdentity("tt9999999", "movie", emptyList()))),
                "automatic start does not populate cross-title manual memory")

            controller.closePlayer()
            controller.backSources()
            controller.mutable.value = controller.mutable.value.copy(
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")),
            )
            controller.playTitle(movie)
            settle(clock, controller)
            assertEquals(Screen.Player, controller.state.value.screen)
            assertEquals("addon:best", capturedContext?.reuse?.title?.providerId)
            assertEquals(listOf("best-1", "best-1"), opened)
        } finally {
            fixture.close(controller)
        }
    }

    @Test fun detailItemResolvesMovieProgressFromContinueWatchingAcrossSimklAndImdbIds() {
        val simklMovie = Card(
            MediaIdentity("simkl:movie:42", "movie", listOf(ExternalId("imdb", "tt1304000"))),
            provider_id = "simkl",
            title = "Example Film",
            badges = emptyList(),
            progress = null,
        )
        val continuingImdb = Card(
            MediaIdentity("tt1304000", "movie", listOf(ExternalId("imdb", "tt1304000"))),
            provider_id = "library",
            title = "Example Film",
            badges = emptyList(),
            progress = 0.38,
        )
        val resolved = detailItem(DetailSnapshot(simklMovie, episodes = emptyList()), listOf(continuingImdb))
        assertEquals(0.38, resolved.progress)
        assertEquals("simkl:movie:42", resolved.identity.id)
    }
}
