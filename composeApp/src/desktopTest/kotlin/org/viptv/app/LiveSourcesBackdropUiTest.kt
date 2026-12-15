package org.viptv.app

import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.compose.LocalPlatformContext
import kotlinx.coroutines.*
import org.junit.Rule
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.state.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, DelicateCoilApi::class)
class LiveSourcesBackdropUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val channel = Card(MediaIdentity("ch-1", "channel", emptyList()), provider_id = "m3u:1", title = "News 24", badges = emptyList())
    private val feeds = listOf(SourceCandidate("feed-a", "m3u:1", "Feed A"), SourceCandidate("feed-b", "m3u:2", "Feed B"))
    private fun signedIn(screen: Screen) = ApplicationState(screen = screen, selectedProfile = "1", localMode = true, detailReturnScreen = Screen.Home)

    private inner class Shell(start: ApplicationState, browser: Boolean, television: Boolean) : AutoCloseable {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, store).also { it.mutable.value = start }
        private var previousLoader: ImageLoader? = null
        private var appLoader: ImageLoader? = null
        val scene = ImageComposeScene(if (television) 1920 else 1440, if (television) 1080 else 900, Density(1f)) {
            val context = LocalPlatformContext.current
            remember { previousLoader = SingletonImageLoader.get(context); SingletonImageLoader.reset() }
            App(providedController = controller, manageControllerLifecycle = false, browser = browser, television = television)
            appLoader = SingletonImageLoader.get(context)
        }
        private var frame = 0L
        fun render() = repeat(12) { scene.render(frame++ * 16_666_667L).close() }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        fun texts(): Set<String> = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }.toSet()
        override fun close() {
            scene.close(); scope.cancel()
            appLoader?.shutdown(); previousLoader?.let { SingletonImageLoader.setUnsafe(it) }
        }
    }

    private fun texts(start: ApplicationState, browser: Boolean, television: Boolean, after: (Shell) -> Unit = {}): Set<String> =
        Shell(start, browser, television).use { shell -> shell.render(); shell.texts().also { after(shell) } }

    private fun assertLiveStaysBehindItsSources(browser: Boolean, television: Boolean) {
        val live = texts(signedIn(Screen.Live), browser, television)
        val home = texts(signedIn(Screen.Home), browser, television)
        val liveOnly = live - home
        val homeOnly = home - live
        assertTrue(liveOnly.isNotEmpty(), "the Live page has text of its own")
        val picking = signedIn(Screen.Sources).copy(sourceReturnScreen = Screen.Live, sourceTitle = channel, sources = feeds)
        texts(picking, browser, television) { shell ->
            repeat(3) { shell.render() }
            assertEquals(Screen.Sources, shell.controller.state.value.screen, "the picker stays open")
            val shown = shell.texts()
            assertTrue("Choose a source" in shown, "the source picker is open")
            assertTrue(shown.containsAll(liveOnly), "Live stays behind its source picker; missing ${liveOnly - shown}")
            assertTrue(shown.none { it in homeOnly }, "Home never shows behind Live's source picker: ${shown.intersect(homeOnly)}")
            shell.controller.navigateBack()
            shell.render()
            assertEquals(Screen.Live, shell.controller.state.value.screen, "closing the picker returns to Live")
        }
    }

    @Test fun webKeepsLiveBehindItsSourceDrawer() = assertLiveStaysBehindItsSources(browser = true, television = false)

    @Test fun desktopKeepsLiveBehindItsSourceDrawer() = assertLiveStaysBehindItsSources(browser = false, television = false)

    @Test fun televisionKeepsLiveMountedBehindItsSourcePanel() = assertLiveStaysBehindItsSources(browser = false, television = true)
}
