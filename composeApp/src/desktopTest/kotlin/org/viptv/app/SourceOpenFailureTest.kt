package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule
import org.viptv.app.connection.*
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.features.sources.SourcesScreen
import org.viptv.app.state.*
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class SourceOpenFailureTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val title = Card(MediaIdentity("tt13293588", "movie", emptyList()), provider_id = "addon:21", title = "Oak Street", badges = emptyList())
    private val sources = listOf("a", "b", "c").map { id ->
        SourceCandidate(id, "addon:$id", "Torrentio 4K $id", detail = "Oak.Street.2026.2160p.WEB-DL #$id", quality_height = 2160, delivery = "direct")
    }
    private val undeliverable = "This source cannot be delivered with this device's playback capabilities."

    private fun TestScope.controller(status: HttpStatusCode, body: String, web: Boolean = false): ApplicationController {
        val facts = buildJsonObject {
            put("platform", if (web) "web" else "android")
            put("can_play_direct", !web)
        }
        val client = HttpClient(MockEngine) {
            engine {
                dispatcher = StandardTestDispatcher(testScheduler)
                addHandler { request ->
                    val reply = if (request.url.encodedPath == "/api/playback" && request.method == HttpMethod.Post) body to status else "{}" to HttpStatusCode.OK
                    respond(reply.first, reply.second, headersOf(HttpHeaders.ContentType, "application/json"))
                }
            }
            configureTransport()
        }
        val controller = ApplicationController(backgroundScope, store, bestMatchNoticeMillis = 20,
            playbackPlatform = if (web) ClientPlatform.Web else ClientPlatform.AndroidPhone)
        controller.connection = RemoteConnection("https://watch.example", store, client, browserMode = web)
        controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
            connection.openPlayback(candidate, profile, facts, forceGateway, position, torrents = null, stage = stage)
        }
        controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile", sources = sources,
            sourceTitle = title, preferences = PreferencesSnapshot())
        return controller
    }

    private fun TestScope.settle() = repeat(5) { runCurrent(); advanceTimeBy(100) }

    private fun undeliverable(open: ApplicationController.() -> Unit): ApplicationState {
        lateinit var state: ApplicationState
        runTest {
            val controller = controller(HttpStatusCode.NotAcceptable, """{"error":"$undeliverable","error_code":"delivery_unsupported"}""")
            controller.open(); settle()
            state = controller.state.value
        }
        return state
    }

    private fun assertVisibleFailure(state: ApplicationState, message: String, expectedScreen: Screen = Screen.Player) {
        assertEquals(expectedScreen, state.screen)
        assertEquals(OpenFailure("a", message), state.openFailure)
        assertNull(state.playback)
        assertNull(state.openingSource, "the opening status ends in the same step")
        assertNull(state.error, "the failure is not a generic error line")
        assertFalse(state.busy)
        assertTrue("a" in state.failedSources(), "the row that failed is marked")
    }

    @Test fun aManualPickThatTheServerRefusesShowsItsMessage() {
        assertVisibleFailure(undeliverable { playSource(sources.first()) }, undeliverable)
    }

    @Test fun aWebGatewayFailureShowsItsMessage() = runTest {
        val controller = controller(HttpStatusCode.BadGateway, """{"error":"The playback gateway is not responding."}""", web = true)
        controller.playSource(sources.first()); settle()
        assertVisibleFailure(controller.state.value, "The playback gateway is not responding.")
        assertEquals(PlaybackFailure.Failed, controller.state.value.playbackFailure)
    }

    @Test fun anOldServerAskingForAGatewayOffersAnotherLocalSource() = runTest {
        val controller = controller(HttpStatusCode.Conflict, """{"error":"Configure a gateway.","error_code":"gateway_required"}""")
        controller.playSource(sources.first()); settle()
        assertVisibleFailure(controller.state.value, "Can’t play this source on this device.")
        assertEquals("Can’t play this source on this device. Choose another source.", controller.state.value.openFailureDescription())
    }

    @Test fun aResumeThatCannotOpenEndsOnThePickerWithTheMessage() {
        val state = undeliverable {
            val only = sources.take(1)
            startBestMatch(RankedSources(only, interimSourceGroups(only)), only.first())
        }
        assertVisibleFailure(state, undeliverable, expectedScreen = Screen.Sources)
        assertTrue(state.bestMatch?.exhausted == true)
    }

    @Test fun thePlayerFailurePageCarriesTheServerMessage() {
        val state = undeliverable { playSource(sources.first()) }.copy(playingSource = sources.first())
        assertEquals("$undeliverable Choose another source.", state.openFailureDescription())
    }

    @Test fun theTvPickerShowsTheFailureAndFocusesTryAnotherSource() {
        val state = undeliverable { playSource(sources.first()) }
        val chosen = mutableListOf<String>()
        render(state, 1920, 1080, television = true, chosen) { nodes, scene ->
            assertFailureShown(nodes)
            val focused = nodes.filter { it.config.getOrNull(SemanticsProperties.Focused) == true }
            assertTrue(focused.any { TRY_ANOTHER_SOURCE in subtree(it) }, "focus stays on the picker, on the failure's action: ${focused.map(::subtree)}")
            tryAnother(nodes)
            scene.renderFrame(0)
            assertEquals(listOf("b"), chosen, "the next source that has not failed opens")
        }
    }

    @Test fun thePhoneAndDesktopPickersShowTheFailure() {
        val state = undeliverable { playSource(sources.first()) }
        for ((width, height) in listOf(390 to 844, 1280 to 800, 1440 to 900)) {
            val chosen = mutableListOf<String>()
            render(state, width, height, television = false, chosen) { nodes, _ ->
                assertFailureShown(nodes)
                tryAnother(nodes)
                assertEquals(listOf("b"), chosen, "at $width")
            }
        }
    }

    private fun render(state: ApplicationState, width: Int, height: Int, television: Boolean, chosen: MutableList<String>,
        check: (List<SemanticsNode>, ImageComposeScene) -> Unit) {
        val scene = uiScene(width, height) {
            ViptvTheme(television) { Box(Modifier.fillMaxSize().background(Palette.background)) {
                SourcesScreen(state.sourceTitle, state.sources, state.busy, state.error, { chosen += it.id }, {}, television = television,
                    failed = state.failedSources(), opening = state.openingSource != null, openFailure = state.openFailure)
            } }
        }
        try {
            repeat(30) { scene.renderFrame(it * 16_666_667L) }
            check(scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }, scene)
        } finally { scene.close() }
    }

    private fun texts(nodes: List<SemanticsNode>) = nodes.flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
    private fun subtree(node: SemanticsNode): List<String> = texts(listOf(node)) + node.children.flatMap(::subtree)

    private fun assertFailureShown(nodes: List<SemanticsNode>) {
        val shown = texts(nodes)
        assertTrue(OPEN_FAILURE_HEADLINE in shown, shown.toString())
        assertTrue(undeliverable in shown, shown.toString())
        assertTrue(TRY_ANOTHER_SOURCE in shown, shown.toString())
        assertFalse(shown.any { it.contains("Opening stream") }, shown.toString())
    }

    private fun tryAnother(nodes: List<SemanticsNode>) {
        val action = nodes.first { it.config.contains(SemanticsActions.OnClick) && TRY_ANOTHER_SOURCE in subtree(it) }
        action.config[SemanticsActions.OnClick].action?.invoke()
    }
}
