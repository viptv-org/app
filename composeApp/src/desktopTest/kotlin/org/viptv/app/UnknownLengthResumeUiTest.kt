package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.deviceCapability
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.Screen
import org.viptv.app.state.accept
import org.viptv.app.state.navigate
import org.viptv.app.state.open
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.ContinuationEntry
import org.viptv.engine.wire.ContinuationPage
import org.viptv.engine.wire.ContinuationStatus
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.EpisodeSeason
import org.viptv.engine.wire.HomeBrowseAction
import org.viptv.engine.wire.HomeBrowseTarget
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.PlaybackRecord
import org.viptv.engine.wire.Scope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@RunWith(CaseRunner::class)
internal class UnknownLengthResumeUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private val film = Card(MediaIdentity("harbour-lights", "movie", emptyList()), provider_id = "addon:1", title = "Harbour Lights", badges = emptyList(),
        description = "A lighthouse keeper keeps a coastal town on time.", metadata = CardMetadata(year = 2024, runtime_minutes = 104))
    private val show = Card(MediaIdentity("night-ferry", "series", emptyList()), provider_id = "addon:1", title = "Night Ferry", badges = emptyList(),
        description = "Five strangers share the last crossing.", metadata = CardMetadata(year = 2025, runtime_minutes = 45))
    private val measured = film.copy(identity = MediaIdentity("long-tide", "movie", emptyList()), title = "The Long Tide", subtitle = "1h 2m left", progress = 0.4)

    private fun episode(number: Long) = show.copy(identity = MediaIdentity("night-ferry:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        parent_identity = show.identity)
    private val third = episode(3).copy(subtitle = "S1 E3")
    private val continuing = listOf(third, film, measured)

    private fun MockRequestHandleScope.answer(request: HttpRequestData): HttpResponseData = when (request.url.encodedPath) {
        "/api/v4/boot" -> json(boot())
        "/api/profiles/12/continue" -> json(Json.encodeToJsonElement(ContinuationPage(scope, 1, continuing.map(::entry), complete = true)).jsonObject)
        "/api/v4/profiles/12/detail/movie/harbour-lights" -> json(detail(film))
        "/api/v4/profiles/12/detail/series/night-ferry" -> json(detail(show, (1L..5L).map { episode(it).copy(title = "Crossing $it") }))
        else -> json(JsonObject(emptyMap()), HttpStatusCode.NotFound)
    }

    private fun MockRequestHandleScope.json(body: JsonObject, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(body.toString(), status, headersOf(HttpHeaders.ContentType, "application/json"))

    private fun compact(card: Card) = Json.encodeToJsonElement(card).jsonObject

    private fun boot() = buildJsonObject {
        put("contract_version", 4)
        put("identity", buildJsonObject {
            put("profiles", buildJsonArray { add(buildJsonObject { put("id", "12"); put("name", "Preview") }) })
            put("profile_id", "12")
        })
        put("revisions", JsonObject(listOf("library", "configuration", "addons", "policy", "preferences", "profiles", "home").associateWith { JsonPrimitive("1") }))
        put("origins", JsonArray(emptyList())); put("saved_ids", JsonArray(emptyList()))
        put("home_shell", buildJsonObject {
            put("scope", Json.encodeToJsonElement(scope)); put("revision", 1); put("complete", true)
            put("featured", JsonArray(emptyList()))
            put("rows", buildJsonArray { add(buildJsonObject {
                put("browse", Json.encodeToJsonElement(HomeBrowseAction(HomeBrowseTarget.CONTINUE)))
                put("id", CONTINUE_ROW); put("title", "Continue Watching"); put("provider_id", "library"); put("state", "Ready")
                put("cards", JsonArray(continuing.map { JsonObject(compact(it) + ("resume_ms" to JsonPrimitive(300_000))) }))
            }) })
        })
    }

    private fun detail(item: Card, episodes: List<Card> = emptyList()) = buildJsonObject {
        put("origins", JsonArray(emptyList())); put("item", compact(item)); put("episodes", JsonArray(episodes.map(::compact)))
        put("seasons", Json.encodeToJsonElement(if (episodes.isEmpty()) emptyList() else listOf(EpisodeSeason(1, episodes.size.toLong(), 0))))
    }

    private fun entry(card: Card) = ContinuationEntry(card, PlaybackRecord(identity = card.identity, provider_id = card.provider_id, title = card.title,
        position_millis = 300_000, duration_millis = if (card == measured) 750_000 else 0, updated_at_millis = 1_000, parent_identity = card.parent_identity),
        ContinuationStatus.RESUME)

    private inner class OnScreen(private val surface: TestSurface) : AutoCloseable {
        private val clock = ControllerClock()
        private val remote = RemoteConnection("https://watch.example", NoSession, clock.server { answer(it) }, browserMode = false, preferV4 = true)
        private val controller = ApplicationController(clock.scope, NoSession).also { it.capability = { clock.away { deviceCapability() } } }
        private var frame = 0L
        private val scene by lazy {
            uiScene(surface.width, surface.height, Density(surface.density)) {
                App(television = surface.television, browser = surface.browser, desktopChrome = surface.desktop, providedController = controller,
                    manageControllerLifecycle = false)
            }
        }

        fun starts() {
            val boot = clock.act { remote.bootstrap() }
            controller.connection = remote
            clock.act { controller.accept(boot) }
        }

        fun does(action: ApplicationController.() -> Unit) = clock.act { controller.action() }
        private fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        private fun label(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString(" ")
        fun labels() = nodes().map(::label).filter(String::isNotBlank)
        fun bars() = nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) }.filter { it != ProgressBarRangeInfo.Indeterminate }

        fun until(what: String, condition: () -> Boolean) {
            var waited = Duration.ZERO
            while (true) {
                repeat(2) { scene.renderFrame(frame++ * FRAME_NANOS) }
                if (condition()) return
                check(waited < WAIT_TIMEOUT) { "$surface: timed out waiting for $what: ${labels()}" }
                clock.pass(FRAME)
                waited += FRAME
            }
        }

        private fun settles() = repeat(40) { scene.renderFrame(frame++ * FRAME_NANOS) }

        fun captured(name: String) {
            settles()
            scene.capture(CAPTURE_DIR, surface, name, frame++ * FRAME_NANOS)
        }

        fun returnsToTheTop() {
            settles()
            nodes().filter { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
                .forEach { it.config.getOrNull(SemanticsActions.ScrollToIndex)?.action?.invoke(0) }
            settles()
        }

        override fun close() {
            scene.close(); controller.job?.cancel(); clock.close(); remote.close()
        }
    }

    private fun OnScreen.showsNoLength(place: String) {
        fun card(title: String) = labels().filter { title in it }
        assertTrue(card("Night Ferry").any { "S1 E3" in it }, "$place keeps the episode: ${card("Night Ferry")}")
        for (title in listOf("Night Ferry", "Harbour Lights"))
            assertTrue(card(title).none { TIME_LEFT in it || "% watched" in it }, "$place says nothing about the length: ${card(title)}")
    }

    private val surfaces = listOf(Surfaces.phone, Surfaces.desktop1280, Surfaces.tv)

    @Test @Each("surfaces") fun aPlaceWithoutALengthIsResumedWithoutABarOrATime(surface: TestSurface) = OnScreen(surface).use { app ->
        app.starts()
        app.until("Home's Continue Watching row") { app.labels().any { "Night Ferry" in it } }
        app.captured("home")
        app.showsNoLength("Home")

        app.does { navigate(Screen.ContinueWatching) }
        app.until("the Continue Watching page") { app.labels().count { label -> continuing.any { it.title in label } } >= continuing.size }
        app.captured("continue-watching")
        app.showsNoLength("the Continue Watching page")

        for ((card, resume, loaded) in listOf(Triple(film, "Resume", "A lighthouse keeper"), Triple(third, "Resume S1 E3", "Crossing 3"))) {
            val name = card.title
            app.does { open(card) }
            fun offers(label: String) = app.labels().any { it == label || it.startsWith("$label ") }
            app.until("$name's page") { app.labels().any { loaded in it } && app.labels().none { measured.title in it } }
            app.returnsToTheTop()
            app.until("$name's button") { offers(resume) || offers(resume.replace("Resume", "Play")) }
            app.captured(card.identity.kind)
            assertTrue(offers(resume), "$name: ${app.labels()}")
            assertEquals(emptyList(), app.labels().filter { TIME_LEFT in it || it == "Almost done" }, name)
            assertEquals(emptyList(), app.bars(), name)
        }
    }

    private companion object {
        const val CAPTURE_DIR = "VIPTV_UNKNOWN_LENGTH_CAPTURE_DIR"
        val FRAME = 16.milliseconds
        val TIME_LEFT = Regex("\\d+[smh] left")
        val scope = Scope("server", "owner", "12", 1)
    }
}
