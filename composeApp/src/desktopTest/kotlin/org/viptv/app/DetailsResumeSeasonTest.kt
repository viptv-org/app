package org.viptv.app

import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.compose.LocalPlatformContext
import io.ktor.client.engine.mock.*
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.viptv.app.connection.*
import org.viptv.app.state.*
import java.io.File
import org.junit.Rule
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalComposeUiApi::class, DelicateCoilApi::class)
class DetailsResumeSeasonTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val show = "tt13293588"
    private val seasons = listOf(0L to 4L, 1L to 23L, 2L to 24L, 3L to 14L)
    private val origin = """{"connection_id":"addon:21","incarnation":"${"c".repeat(32)}","provider_id":"stremio"}"""
    private val parentIdentity = """{"edition":null,"episode":null,"id":"$show","ids":[{"namespace":"imdb","value":"$show"},""" +
        """{"namespace":"tmdb","value":"94664"},{"namespace":"tvdb","value":"371310"}],"kind":"series"}"""
    private fun episodeIdentity(season: Long, episode: Long) =
        """{"edition":null,"episode":{"episode":$episode,"order":"aired","season":$season},"id":"$show:$season:$episode","ids":[],"kind":"series"}"""
    private val all = seasons.flatMap { (season, count) -> (1L..count).map { season to it } }

    private fun metaEpisode(season: Long, episode: Long) = """{"badges":[],"category":"series","description":null,
        "identity":${episodeIdentity(season, episode)},"landscape":null,"logo":null,"metadata_origin":$origin,
        "parent_identity":$parentIdentity,"poster":null,"progress":null,"provider_id":"addon:21","subtitle":null,
        "title":"Episode $season-$episode"}"""

    private fun metaPage(offset: Int, limit: Int): String {
        val window = all.drop(offset).take(limit)
        val next = (offset + window.size).takeIf { it < all.size }?.let { "\"$it\"" } ?: "null"
        var start = 0L
        val index = seasons.joinToString(",") { (season, count) ->
            """{"episode_count":$count,"offset":$start,"season":$season}""".also { start += count }
        }
        return """{"item":{"badges":[],"category":"series","identity":$parentIdentity,"metadata_origin":$origin,"parent_identity":null,
            "provider_id":"addon:21","subtitle":"2021–","title":"Mushoku Tensei: Jobless Reincarnation"},
            "episodes":[${window.joinToString(",") { (s, e) -> metaEpisode(s, e) }}],"next_cursor":$next,"recommendations":[],"seasons":[$index]}"""
    }

    private fun continueCard(season: Long, episode: Long, caughtUp: Boolean = false) = """{"badges":${if (caughtUp) "[\"Watched\"]" else "[]"},"description":null,"identity":${episodeIdentity(season, episode)},
        "landscape":null,"logo":null,"parent_identity":{"edition":null,"episode":null,"id":"$show","ids":[],"kind":"series"},
        "poster":null,"progress":${if (caughtUp) "null" else "0.42"},"provider_id":"library",
        "subtitle":${if (caughtUp) "null" else "\"S$season E$episode · 14m left\""},"title":"Mushoku Tensei: Jobless Reincarnation"}"""

    private fun bootstrap(resume: Pair<Long, Long>, caughtUp: Boolean = false) = """{"contract_version":3,
        "identity":{"account_id":"1","profile_id":"2","profiles":[{"id":"2","name":"Stremio import QA"}]},
        "home":{"complete":true,"featured":[],"hero":null,"revision":1818,
            "scope":{"account_id":"1","connection_id":"server","profile_id":"2","revision":0},
            "rows":[{"browse":{"query":[],"target":"Continue"},"cards":[${continueCard(resume.first, resume.second, caughtUp)}],"id":"continue",
                "message":null,"next_cursor":null,"provider_id":"library","state":"Ready","title":"Continue Watching"}]}}"""

    private val metaOffsets = EngineRequests<Int>()
    private val searched = EngineRequests<String>()

    private fun MockRequestHandleScope.json(text: String) = respond(text, headers = headersOf(HttpHeaders.ContentType, "application/json"))
    private suspend fun MockRequestHandleScope.host(request: HttpRequestData, bootstrapJson: String,
        holdStreams: CompletableDeferred<Unit>?): HttpResponseData = when (request.url.encodedPath) {
        "/api/bootstrap" -> json(bootstrapJson)
        "/api/meta/series/$show" -> {
            val offset = request.url.parameters["offset"]?.toInt() ?: 0
            metaOffsets += offset
            json(metaPage(offset, request.url.parameters["limit"]?.toInt() ?: 24))
        }
        "/api/streams" -> {
            searched += Json.parseToJsonElement((request.body as TextContent).text).jsonObject["id"]?.jsonPrimitive?.content.orEmpty()
            json("""{"id":"job-1"}""")
        }
        "/api/streams/job-1" -> {
            holdStreams?.await()
            json("""{"done":true,"events":[]}""")
        }
        else -> if (request.url.encodedPath.endsWith("/source-ranking")) json("""{"streams":[]}""")
            else respond("{\"error\":\"not in this fixture\"}", HttpStatusCode.NotFound, headersOf(HttpHeaders.ContentType, "application/json"))
    }

    private inner class PhoneApp(resume: Pair<Long, Long>, val capture: String? = null, caughtUp: Boolean = false,
        holdStreams: CompletableDeferred<Unit>? = null,
        capability: suspend () -> DeviceCapability = { DeviceCapability() }) : AutoCloseable {
        val clock = ControllerClock()
        private val client = clock.server { request -> host(request, bootstrap(resume, caughtUp), holdStreams) }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(clock.scope, store).also { it.capability = capability }
        private val captureDir = System.getenv("VIPTV_DETAILS_RESUME_CAPTURE_DIR")?.let(::File)
        val density = if (captureDir != null) 2f else 1f
        private var previousLoader: ImageLoader? = null
        private var appLoader: ImageLoader? = null
        val scene: ImageComposeScene
        private var frame = 0L

        init {
            clock.act {
                val boot = remote.bootstrap()
                controller.connection = remote
                controller.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = boot.selected ?: "2",
                    profiles = boot.profiles, home = boot.home, preferences = PreferencesSnapshot())
            }
            scene = uiScene((390 * density).toInt(), (844 * density).toInt(), Density(density)) {
                val context = LocalPlatformContext.current
                remember { previousLoader = SingletonImageLoader.get(context); SingletonImageLoader.reset() }
                App(providedController = controller, manageControllerLifecycle = false)
                appLoader = SingletonImageLoader.get(context)
            }
        }

        val state get() = controller.state.value
        val continueCard get() = state.home!!.rows.single { it.id == "continue" }.cards.single()
        fun summary() = state.let {
            "screen=${it.screen} detail=${it.detail != null} finding=${it.findingSources} busy=${it.busy} error=${it.error} " +
                "texts=${nodes().map(::text).filter(String::isNotBlank).take(20)}"
        }
        fun frames(count: Int = 10) = repeat(count) {
            clock.settle()
            scene.renderFrame(frame++ * FRAME_NANOS)
            clock.pass(FRAME)
        }
        fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        fun until(what: String, condition: () -> Boolean) {
            frame = scene.renderUntil(clock, from = frame, what = { "$what: ${summary()}" }, condition = condition)
        }
        fun node(label: String) = nodes().firstOrNull { text(it) == label }
        fun save(name: String) {
            val dir = captureDir ?: return
            frames(30); dir.mkdirs()
            scene.render(frame++ * FRAME_NANOS).use { image -> image.encodeToData()!!.use { File(dir, "$name.png").writeBytes(it.bytes) } }
            pumpSceneEvents()
        }
        fun continueThenBack() {
            clock.act { controller.playTitle(continueCard) }
            until("Details behind the selector") { state.let { it.screen == Screen.Sources && it.detail != null && !it.findingSources } }
            frames()
            clock.act { controller.backSources() }
            frames()
            assertEquals(Screen.Details, state.screen)
        }
        fun tapContinueCard() {
            frame = scene.clickWhenReady(what = "the Continue Watching card", from = frame) {
                nodes().firstOrNull { candidate -> candidate.config.contains(SemanticsActions.OnClick) &&
                    flatten(candidate).any { text(it).contains("Mushoku Tensei") } }
            }
        }
        override fun close() {
            scene.close(); clock.close(); remote.close()
            appLoader?.shutdown(); previousLoader?.let { SingletonImageLoader.setUnsafe(it) }
        }
    }

    private fun PhoneApp.assertEpisodeAtTop(label: String) {
        val episode = assertNotNull(node(label), "$label is composed: ${nodes().map(::text).filter { it.isNotBlank() }}")
        val top = episode.boundsInRoot.top / density
        assertTrue(top in 48f..72f, "$label is the list's first item below the 48 dp back bar, not at ${top}dp")
    }

    @Test fun backFromContinueWatchingSourcesShowsTheEpisodesLaterSeasonScrolledToIt() {
        PhoneApp(2L to 8L).use { app ->
            app.until("Home") { app.nodes().any { text(it).contains("Continue Watching") } }
            app.continueThenBack()
            app.until("season 2's episodes") { app.node("8. Episode 2-8") != null }
            app.frames(20)
            assertEquals(1, app.state.detail!!.episodes.count { it.identity.episode?.season == 2L && it.identity.episode?.episode == 8L },
                "S2 E8 came in through the Details pages")
            assertTrue(app.nodes().none { text(it).startsWith("Episode 1-") || text(it).contains(". Episode 1-") },
                "no season 1 episode is on screen: the list shows season 2")
            app.assertEpisodeAtTop("8. Episode 2-8")
            assertTrue(metaOffsets.contains(27),
                "season 2 (offset 27: 4 specials + 23 episodes) came through Details paging: $metaOffsets")
            app.save("phone-details-resume-season")
        }
    }

    @Test fun backFromThePlayerKeepsDetailsOnTheContinuedEpisode() {
        PhoneApp(2L to 8L).use { app ->
            app.until("Home") { app.nodes().any { text(it).contains("Continue Watching") } }
            app.continueThenBack()
            app.until("season 2's episodes") { app.node("8. Episode 2-8") != null }
            app.frames(20)
            app.clock.act { app.controller.mutable.value = app.controller.state.value.copy(screen = Screen.Player) }
            app.frames()
            app.clock.act { app.controller.mutable.value = app.controller.state.value.copy(screen = Screen.Sources) }
            app.frames()
            app.clock.act { app.controller.backSources() }
            app.frames(20)
            assertEquals(Screen.Details, app.state.screen)
            app.assertEpisodeAtTop("8. Episode 2-8")
        }
    }

    @Test fun aCaughtUpCardIsLabelledAndOpensDetailsOnTheFinishedEpisode() {
        PhoneApp(3L to 14L, caughtUp = true).use { app ->
            app.until("Home") { app.nodes().any { text(it).contains("Continue Watching") } }
            app.until("the caught-up label") { app.nodes().any { text(it).contains("S3 E14 · Watched") } }
            app.tapContinueCard()
            app.until("the title's Details") {
                app.state.let { it.screen == Screen.Details && it.detail != null }
            }
            assertNotEquals(Screen.Sources, app.state.screen,
                "a caught-up card never opens the source picker for an episode that is watched")
            app.until("season 3's episodes") { app.node("14. Episode 3-14") != null }
            app.frames(20)
            assertEquals(1, app.state.detail!!.episodes
                .count { it.identity.episode?.season == 3L && it.identity.episode?.episode == 14L },
                "the finished episode came in through the Details pages")
            val top = assertNotNull(app.node("14. Episode 3-14")).boundsInRoot.top / app.density
            assertTrue(top in 48f..800f, "the finished finale is on screen below the back bar, not at ${top}dp")
            assertTrue(app.nodes().none { text(it).contains(". Episode 1-") }, "the list landed on season 3")
            assertFalse("$show:3:14" in searched.snapshot(), "the finished finale is never searched for sources: ${searched.snapshot()}")
            app.save("phone-caught-up-details")
        }
    }

    @Test fun detailsOpenedStraightFromAContinueWatchingCardLandOnTheEpisode() {
        PhoneApp(2L to 8L).use { app ->
            app.until("Home") { app.nodes().any { text(it).contains("Continue Watching") } }
            app.clock.act { app.controller.open(app.continueCard) }
            app.until("season 2's episodes") { app.node("8. Episode 2-8") != null }
            app.frames(20)
            app.assertEpisodeAtTop("8. Episode 2-8")
        }
    }

    @Test fun theHerosResumeOpensSourcesForTheContinuedEpisodeInTheDetailsScope() {
        PhoneApp(2L to 20L).use { app ->
            app.until("Home") { app.nodes().any { text(it).contains("Continue Watching") } }
            app.continueThenBack()
            app.until("season 2's episodes") { app.node("20. Episode 2-20") != null }
            app.frames(20)
            fun hero() = app.nodes().firstOrNull { it.config.contains(SemanticsActions.OnClick) && text(it).startsWith("Resume") }
            app.until("the hero") {
                hero() != null || run { app.scene.sendPointerEvent(PointerEventType.Scroll,
                    Offset(195f * app.density, 400f * app.density), scrollDelta = Offset(0f, -10f)); false }
            }
            val button = assertNotNull(hero())
            assertTrue(text(button).startsWith("Resume S2 E20"), "the hero names S2 E20: ${text(button)}")
            assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
            app.until("Sources for the hero's episode") { app.state.let { it.screen == Screen.Sources && it.sourceTitle != null } }
            val state = app.state
            val playing = assertNotNull(state.sourceTitle)
            assertEquals("$show:2:20", playing.identity.id, "sources are for S2 E20, not S1 E1")
            assertEquals(state.detail?.item?.metadata_origin, playing.metadata_origin, "in the Details' metadata scope")
            assertEquals(state.detail?.item?.provider_id, playing.provider_id)
        }
    }

    @Test fun thePickerFindsSourcesEvenWhileTheCapabilityProbeNeverAnswers() {
        val capabilityGate = CompletableDeferred<Unit>()
        PhoneApp(2L to 20L, capability = { capabilityGate.await(); DeviceCapability(maxHeight = 1080) }).use { app ->
            try {
                app.until("Home") { app.nodes().any { text(it).contains("Continue Watching") } }
                app.clock.act { app.controller.playTitle(app.continueCard) }
                app.clock.pass(2.seconds)
                app.clock.until("Details behind the selector") {
                    app.state.let { it.screen == Screen.Sources && it.detail != null && !it.findingSources }
                }
                assertTrue(app.searched.snapshot().contains("$show:2:20"), "the providers were asked: ${app.searched.snapshot()}")
                app.until("the selector on screen") { app.nodes().any { text(it).contains("Choose a source") } }
            } finally { capabilityGate.complete(Unit) }
        }
    }

    @Test fun theSelectorKeepsFindingSourcesUntilTheProvidersAnswer() {
        val streamsGate = CompletableDeferred<Unit>()
        PhoneApp(2L to 20L, holdStreams = streamsGate).use { app ->
            app.until("Home") { app.nodes().any { text(it).contains("Continue Watching") } }
            app.clock.act { app.controller.playTitle(app.continueCard) }
            app.until("the provider search") { app.searched.snapshot().isNotEmpty() }
            app.frames(2)
            val waiting = app.state
            assertEquals(Screen.Sources, waiting.screen)
            assertNotNull(waiting.detail, "the Details answer is behind the selector while the providers are still answering")
            assertTrue(waiting.findingSources, "the picker says it is finding sources until the providers answer")
            app.clock.act { streamsGate.complete(Unit) }
            app.until("Details behind the selector") { app.state.let { it.screen == Screen.Sources && it.detail != null && !it.findingSources } }
            assertTrue(app.searched.snapshot().all { it == "$show:2:20" }, "the providers were asked for the continued episode: ${app.searched.snapshot()}")
        }
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
}
