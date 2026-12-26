@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.compose.LocalPlatformContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.BottomBarHeight
import org.viptv.app.components.LocalBottomClearance
import org.viptv.app.components.LocalKeyboardInsets
import org.viptv.app.components.LocalSystemBarInsets
import org.viptv.app.components.PhoneSheet
import org.viptv.app.components.ScreenRoot
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.AppNotice
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.theme.ViptvTheme
import org.viptv.app.guardrails.TestTimeout
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

@OptIn(DelicateCoilApi::class)
@TestTimeout(600)
@RunWith(CaseRunner::class)
class PhoneSystemBarsUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Bars(val name: String, val width: Int, val height: Int, val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0) {
        val insets = WindowInsets(left, top, right, bottom)
        override fun toString() = name
    }

    private val portrait = listOf(Bars("portrait-gesture", 393, 852, top = 40, bottom = 24), Bars("portrait-buttons", 393, 852, top = 40, bottom = 48))
    private val landscape = listOf(Bars("landscape-gesture-cutout", 852, 393, left = 40, top = 24, bottom = 24),
        Bars("landscape-buttons-cutout", 852, 393, left = 40, top = 24, right = 48))

    private val pages = PageCatalog.on(Surfaces.phone).filter { it.screen != Screen.Player }.map { it.name }

    @Test @Each("pages") fun everyPhonePageScrollsBehindTheSystemBarsAndEndsAboveThem(name: String) {
        val page = PageCatalog.on(Surfaces.phone).single { it.name == name }
        val problems = (portrait + landscape).flatMap { bars ->
            val shown = if (bars in portrait) Surfaces.phone else TestSurface(bars.name, bars.width, bars.height, 1f, FormFactor.Touch)
            val scene = ImageComposeScene(bars.width, bars.height, Density(1f)) {
                CompositionLocalProvider(LocalSystemBarInsets provides bars.insets) {
                    ScreenRoot(television = false, touch = true, fullBleed = false, modifier = Modifier.fillMaxSize()) { page.content(shown) }
                }
            }
            try { problems(scene, bars, bars.height - bars.bottom, "$bars-$name").map { "$bars: $it" } } finally { scene.close() }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "$name meets the system bars ${problems.size} times:\n"))
    }

    @Test fun everyAppPageClearsTheBottomBarAndTheSystemBarTogether() {
        val profile = Profile("qa", "QA profile", null, avatarId = "initial-blue")
        val pages = listOf(Screen.Home, Screen.Library, Screen.History, Screen.Settings, Screen.Details, Screen.Movies, Screen.Search)
        val problems = portrait.flatMap { bars ->
            pages.flatMap { screen ->
                val state = ApplicationState(screen = screen, selectedProfile = profile.id, profiles = listOf(profile), localMode = true,
                    home = PreviewData.home, library = PreviewData.posters, detail = PreviewData.detail, history = PreviewData.history)
                app(bars, state).use { app ->
                    val barTop = bars.height - bars.bottom - if (bottomBarShown(screen, compact = true, browser = false, desktopChrome = false)) BottomBarHeight.value.toInt() else 0
                    problems(app.scene, bars, barTop, "$bars-app-$screen") { app.hold() }.map { "$bars / $screen: $it" }
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "${problems.size} app pages meet the bars:\n"))
    }

    @Test fun theBottomBarAndTheNoticeSitAboveTheSystemBar() {
        val profile = Profile("qa", "QA profile", null, avatarId = "initial-blue")
        for (bars in portrait) {
            val state = ApplicationState(screen = Screen.Home, selectedProfile = profile.id, profiles = listOf(profile), localMode = true,
                home = PreviewData.home, notice = AppNotice("Removed from My List", null, 1L))
            app(bars, state).use { app ->
                app.hold()
                val search = nodes(app.scene).filter { label(it) == "Search" && it.config.contains(SemanticsActions.OnClick) }.maxBy { it.boundsInRoot.top }
                val safe = (bars.height - bars.bottom).toFloat()
                assertTrue(search.boundsInRoot.bottom <= safe, "$bars: Search ends at ${search.boundsInRoot.bottom}, inside the system bar at $safe")
                assertTrue(search.boundsInRoot.bottom > safe - BottomBarHeight.value, "$bars: the bar floats above the system bar twice: ${search.boundsInRoot}")
                val notice = nodes(app.scene).first { label(it) == "Removed from My List" }
                assertTrue(notice.boundsInRoot.bottom <= safe - BottomBarHeight.value, "$bars: the notice covers the bar: ${notice.boundsInRoot}")
                capture(app.scene, "$bars-notice")
            }
        }
    }

    @Test fun theKeyboardReplacesTheSystemBarInsteadOfAddingToIt() {
        val bars = portrait.last()
        val keyboard = mutableIntStateOf(0)
        var page = Rect.Zero
        var clearance = -1f
        val scene = ImageComposeScene(bars.width, bars.height, Density(1f)) {
            CompositionLocalProvider(LocalSystemBarInsets provides bars.insets, LocalKeyboardInsets provides WindowInsets(bottom = keyboard.intValue)) {
                ViptvTheme { ScreenRoot(television = false, touch = true, fullBleed = false, modifier = Modifier.fillMaxSize()) {
                    clearance = LocalBottomClearance.current.value
                    Box(Modifier.fillMaxSize().onGloballyPositioned { page = it.boundsInRoot() })
                } }
            }
        }
        try {
            for ((height, expectedBottom, expectedClearance) in listOf(Triple(0, 852f, 48f), Triple(20, 832f, 28f), Triple(300, 552f, 0f), Triple(0, 852f, 48f))) {
                keyboard.intValue = height; frames(scene, 4)
                assertEquals(expectedBottom, page.bottom, "page bottom with a $height dp keyboard")
                assertEquals(expectedClearance, clearance, "bar clearance with a $height dp keyboard")
                assertEquals(40f, page.top)
            }
        } finally { scene.close() }
    }

    @Test fun aTabletKeepsItsWholePageInsideTheSafeArea() {
        var page = Rect.Zero
        var clearance = -1f
        val scene = ImageComposeScene(1280, 800, Density(1f)) {
            CompositionLocalProvider(LocalSystemBarInsets provides WindowInsets(top = 24, bottom = 48)) {
                ViptvTheme { ScreenRoot(television = false, touch = true, fullBleed = false, modifier = Modifier.fillMaxSize()) {
                    clearance = LocalBottomClearance.current.value
                    Box(Modifier.fillMaxSize().onGloballyPositioned { page = it.boundsInRoot() })
                } }
            }
        }
        try {
            frames(scene, 4)
            assertEquals(Rect(0f, 24f, 1280f, 752f), page)
            assertEquals(0f, clearance)
        } finally { scene.close() }
    }

    @Test fun aSheetReachesTheWindowEdgeAndKeepsItsRowsAboveTheSystemBar() {
        for (bars in portrait + landscape) for (keyboard in listOf(0, 200)) {
            val scene = ImageComposeScene(bars.width, bars.height, Density(1f)) {
                CompositionLocalProvider(LocalSystemBarInsets provides bars.insets, LocalKeyboardInsets provides WindowInsets(bottom = keyboard)) {
                    ViptvTheme { ScreenRoot(television = false, touch = true, fullBleed = false, modifier = Modifier.fillMaxSize()) {
                        PhoneSheet(true, "Sheet", {}, touch = true) { Text("Row"); Text("Last row") }
                    } }
                }
            }
            try {
                frames(scene, 40)
                capture(scene, "$bars-sheet-$keyboard")
                val pane = nodes(scene).first { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Sheet" }.boundsInRoot
                val last = nodes(scene).first { label(it) == "Last row" }.boundsInRoot
                val edge = (bars.height - keyboard).toFloat()
                assertEquals(edge, pane.bottom, .5f, "$bars with a $keyboard dp keyboard: the sheet leaves a strip under it")
                assertEquals(minOf(edge, (bars.height - bars.bottom).toFloat()), last.bottom, 1f, "$bars with a $keyboard dp keyboard: last row")
                assertEquals(bars.left.toFloat(), pane.left, .5f, "$bars: sheet left")
                assertEquals((bars.width - bars.right).toFloat(), pane.right, .5f, "$bars: sheet right")
            } finally { scene.close() }
        }
    }

    private fun problems(scene: ImageComposeScene, bars: Bars, safeBottom: Int, name: String, hold: () -> Unit = {}): List<String> {
        val found = mutableListOf<String>()
        hold(); frames(scene, 24)
        capture(scene, "$name-start")
        pageScrollers(scene).filter { it.boundsInRoot.bottom < bars.height - .5f }.forEach {
            found += "scrolls inside ${it.boundsInRoot}, not down to the window's edge at ${bars.height}"
        }
        content(scene).forEach { node ->
            val bounds = node.boundsInRoot
            if (bounds.top < bars.top - .5f) found += "${label(node)} at $bounds sits under the status bar"
            if (bounds.left < bars.left - .5f || bounds.right > bars.width - bars.right + .5f) found += "${label(node)} at $bounds sits under a side bar"
        }
        scrollToEnd(scene); frames(scene, 24)
        capture(scene, "$name-end")
        content(scene).filter { it.boundsInRoot.top < bars.height && it.boundsInRoot.bottom > safeBottom + .5f && !it.inBottomBar(bars) }
            .forEach { found += "${label(it)} ends at ${it.boundsInRoot.bottom}, past $safeBottom" }
        return found.distinct()
    }

    private fun SemanticsNode.inBottomBar(bars: Bars) = boundsInRoot.top >= bars.height - bars.bottom - BottomBarHeight.value - .5f && boundsInRoot.bottom <= bars.height - bars.bottom + .5f

    private fun pageScrollers(scene: ImageComposeScene) = nodes(scene).filter { it.boundsInRoot.width > 200f && it.boundsInRoot.height > 0f }
        .filter { node -> node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.let { it.maxValue() > 0f } == true }

    private fun content(scene: ImageComposeScene) = nodes(scene).filter { label(it).isNotBlank() && it.boundsInRoot.height > 0f && it.boundsInRoot.width > 0f }
        .filter { it.children.isEmpty() && it.boundsInRoot.height < 300f }

    private fun scrollToEnd(scene: ImageComposeScene) {
        var before = emptyList<Float>()
        repeat(80) {
            val scrollers = pageScrollers(scene)
            val now = scrollers.map { it.config[SemanticsProperties.VerticalScrollAxisRange].value() }
            if (now == before) return
            before = now
            scrollers.forEach { it.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 4000f) }
            frames(scene, 6)
        }
        fail("the page never reached its end")
    }

    private inner class AppScene(bars: Bars, private val state: ApplicationState) : AutoCloseable {
        private val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        private val controller = ApplicationController(scope, store)
        private var previousLoader: ImageLoader? = null
        private var appLoader: ImageLoader? = null
        val scene = ImageComposeScene(bars.width, bars.height, Density(1f)) {
            val context = LocalPlatformContext.current
            remember { previousLoader = SingletonImageLoader.get(context); SingletonImageLoader.reset() }
            CompositionLocalProvider(LocalSystemBarInsets provides bars.insets) {
                App(providedController = controller, manageControllerLifecycle = false)
            }
            appLoader = SingletonImageLoader.get(context)
        }

        fun hold() { controller.mutable.value = state; frames(scene, 24) }

        override fun close() {
            scene.close(); scope.cancel()
            appLoader?.shutdown(); previousLoader?.let { SingletonImageLoader.setUnsafe(it) }
        }
    }

    private fun app(bars: Bars, state: ApplicationState) = AppScene(bars, state)

    private var frame = 0L
    private fun frames(scene: ImageComposeScene, count: Int) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }.filter { it.layoutInfo.isPlaced }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun label(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
        ?: node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()

    private fun capture(scene: ImageComposeScene, name: String) = System.getenv("VIPTV_SYSTEM_BARS_CAPTURE_DIR")?.let { path ->
        File(path).mkdirs()
        scene.render(frame++ * 16_666_667L).use { image -> image.encodeToData()!!.use { File(path, "$name.png").writeBytes(it.bytes) } }
    }
}
