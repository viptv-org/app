package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.viptv.app.connection.AccountAccess
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.answering
import org.viptv.app.state.chooseLiveSources
import org.viptv.app.state.navigateBack
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.IntegrationConnection
import org.viptv.engine.wire.LivePage
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class LiveSourceBackdropTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private val liveTitle = "Fixture news"
    private val liveChannel = org.viptv.engine.wire.LiveChannel(
        "one", "m3u:1",
        Card(MediaIdentity("one", "live", emptyList()), provider_id = "m3u:1", title = liveTitle, badges = emptyList()))
    private val livePage = LivePage(
        channels = listOf(liveChannel),
        groups = emptyList(),
        complete = true,
        availability = Availability.AVAILABLE,
        connections = listOf(IntegrationConnection("m3u:1", "m3u", "7", name = "Playlist", enabled = true, revision = 1, capabilities = emptyList())),
    )
    private val liveSources = """{"streams":[{"id":"live-1","label":"Live 1080p","name":"Live 1080p","quality":"1080p","provider_id":"m3u:1"}]}"""

    private inner class AppScene(
        private val width: Int,
        private val height: Int,
        television: Boolean,
        browser: Boolean,
        state: ApplicationState,
    ) : AutoCloseable {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val client = HttpClient(MockEngine { request ->
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            when (request.url.encodedPath) {
                "/api/profiles/12/live/one/sources" -> respond(liveSources, headers = json)
                else -> respond("{}", HttpStatusCode.NotFound, headers = json)
            }
        }) { configureTransport() }
        private val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(scope, store)
        private var frame = 0L
        private val scene: ImageComposeScene

        init {
            controller.connection = remote
            controller.mutable.value = state
            scene = ImageComposeScene(width, height, Density(1f)) {
                App(television = television, browser = browser, providedController = controller, manageControllerLifecycle = false)
            }
        }

        val state get() = controller.state.value
        fun frames(count: Int = 10) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        fun text(node: SemanticsNode): String = (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).joinToString(" ")
        fun shows(text: String) = nodes().any { this.text(it).contains(text) }
        fun pane(name: String) = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.PaneTitle) == name }
        fun until(what: String, condition: () -> Boolean) {
            val deadline = System.nanoTime() + 10_000_000_000L
            while (!condition()) {
                check(System.nanoTime() < deadline) {
                    "timed out waiting for $what: screen=${state.screen} return=${state.sourceReturnScreen} " +
                        "sources=${state.sources.size} finding=${state.findingSources} texts=${nodes().map(::text).filter { it.isNotBlank() }.take(30)}"
                }
                frames(2)
            }
        }

        override fun close() {
            scene.close()
            controller.job?.cancel()
            scope.cancel()
            remote.close()
        }
    }

    private fun liveState(screen: Screen) = ApplicationState(
        screen = screen,
        selectedProfile = "12",
        profiles = PreviewData.profiles,
        home = PreviewData.home,
        accountAccess = AccountAccess("owner", true),
        livePage = livePage,
        preferences = PreferencesSnapshot(),
    ).answering(Screen.Live)

    @Test fun webLiveSourcesKeepLiveBehindTheDrawerAndCloseReturnsToLive() {
        AppScene(1440, 900, television = false, browser = true, state = liveState(Screen.Live)).use { app ->
            app.until("Live") { app.shows(liveTitle) }
            app.controller.chooseLiveSources("one")
            app.until("the source drawer") { app.pane("Choose a source") != null && app.state.sources.isNotEmpty() }
            assertEquals(Screen.Sources, app.state.screen)
            assertEquals(Screen.Live, app.state.sourceReturnScreen)
            assertTrue(app.shows(liveTitle), "Live stays composed behind the drawer instead of Home")
            assertFalse(app.shows("Continue Watching"), "Home is not the backdrop")

            val close = app.nodes().first { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.contains("Close") }
            }
            assertTrue(close.config[SemanticsActions.OnClick].action!!.invoke())
            app.until("Live after Close") { app.state.screen == Screen.Live && app.pane("Choose a source") == null }
            app.frames(20)
            assertEquals(Screen.Live, app.state.screen)
            assertTrue(app.shows(liveTitle), "Close returns to the Live page")
        }
    }

    @Test fun webDetailsSourcesStayOverDetailReturnScreen() {
        val state = liveState(Screen.Sources).copy(
            sourceReturnScreen = Screen.Details,
            detailReturnScreen = Screen.Live,
            detail = PreviewData.detail,
            sourceTitle = PreviewData.detail.item,
            sources = PreviewData.sources,
        )
        AppScene(1440, 900, television = false, browser = true, state = state).use { app ->
            app.until("the Details drawer") { app.pane("Choose a source") != null && app.pane("The End of Oak Street") != null }
            assertTrue(app.shows(liveTitle), "Details and its Sources drawer still draw over detailReturnScreen")
            assertFalse(app.shows("Continue Watching"), "Home is not the backdrop")

            app.controller.navigateBack()
            app.until("Details after closing the drawer") { app.state.screen == Screen.Details && app.pane("Choose a source") == null }
            assertTrue(app.shows(liveTitle), "the backdrop is still the detailReturnScreen")
            assertNotNull(app.pane("The End of Oak Street"), "the Details dialog stays open")
        }
    }

    @Test fun tvLiveSourcesKeepLiveBehindTheSourceDrawerAndBackReturnsToLive() {
        AppScene(1920, 1080, television = true, browser = false, state = liveState(Screen.Live)).use { app ->
            app.until("Live") { app.shows(liveTitle) }
            app.controller.chooseLiveSources("one")
            app.until("the TV source drawer") { app.shows("Choose a source") && app.state.sources.isNotEmpty() }
            assertEquals(Screen.Sources, app.state.screen)
            assertEquals(Screen.Live, app.state.sourceReturnScreen)
            assertTrue(app.shows(liveTitle), "TV keeps Live mounted behind the source drawer")

            app.controller.navigateBack()
            app.until("Live after Back") { app.state.screen == Screen.Live && !app.shows("Choose a source") }
            app.frames(20)
            assertEquals(Screen.Live, app.state.screen)
            assertTrue(app.shows(liveTitle), "Back returns to the Live page")
        }
    }

    @Test fun tvDetailsSourcesOpenTheSourcePickerOverTheTitle() {
        val state = liveState(Screen.Sources).copy(
            sourceReturnScreen = Screen.Details,
            detailReturnScreen = Screen.Home,
            detail = PreviewData.detail,
            sourceTitle = PreviewData.detail.item,
            sources = PreviewData.sources,
        )
        AppScene(1920, 1080, television = true, browser = false, state = state).use { app ->
            app.until("the TV source picker over Details") {
                app.shows("Choose a source") && app.shows("The End of Oak Street")
            }
            assertEquals(Screen.Sources, app.state.screen)
            assertEquals(Screen.Details, app.state.sourceReturnScreen)
            assertTrue(app.shows("Torrentio"), "the TV source rows are drawn")

            app.controller.navigateBack()
            app.until("Details after closing TV sources") {
                app.state.screen == Screen.Details && !app.shows("Choose a source")
            }
            app.frames(20)
            assertTrue(app.shows("The End of Oak Street"), "Back returns to the VOD Details page")
        }
    }
}
