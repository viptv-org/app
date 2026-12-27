package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.features.entry.OFFLINE_PROFILES
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.canNavigateBack
import org.viptv.app.state.navigateBack
import org.viptv.app.state.selectProfile
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class OfflineProfilePickerTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val me = Profile("p1", "Chance", null)
    private val kids = Profile("p2", "Kids", null, locked = true)
    private val guest = Profile("p3", "Guest", null)

    private data class Layout(val name: String, val width: Int, val height: Int, val television: Boolean = false,
        val browser: Boolean = false, val desktop: Boolean = false)
    private val layouts = listOf(Layout("phone", 390, 844), Layout("web", 1280, 800, browser = true),
        Layout("desktop", 1280, 800, desktop = true), Layout("desktop", 1440, 900, desktop = true),
        Layout("tv", 1920, 1080, television = true))

    @Test fun aColdOfflineStartShowsTheRememberedProfileAndOpensDownloadsFromItInEveryLayout() {
        for (layout in layouts) picker(layout, ApplicationState(screen = Screen.Profiles, offline = true, lastProfile = me)) { controller, scene, clock ->
            val nodes = nodes(scene)
            assertTrue(nodes.any { text(it) == OFFLINE_PROFILES }, "$layout: says switching needs a connection")
            assertFalse(nodes.any { text(it) == "Manage profiles" || text(it) == "Add a profile" }, "$layout: no profile management offline")
            val tile = tile(nodes, me.name)
            assertFalse(tile.config.contains(SemanticsProperties.Disabled), "$layout: the remembered profile stays usable")
            tile.config[SemanticsActions.OnClick].action!!.invoke()
            clock.settle()
            assertEquals(Screen.Downloads, controller.state.value.screen, "$layout: choosing it opens Downloads at once")
        }
    }

    @Test fun midSessionOfflineDimsEveryOtherProfileAndChoosingOneBrightensTheConnectionLine() {
        val state = ApplicationState(screen = Screen.Profiles, offline = true, selectedProfile = me.id, profiles = listOf(guest, me, kids))
        for (layout in layouts) picker(layout, state) { controller, scene, clock ->
            val nodes = nodes(scene)
            assertTrue(nodes.any { text(it) == OFFLINE_PROFILES }, "$layout: says switching needs a connection")
            assertTrue(brightNotePixels(scene) == 0, "$layout: the line starts in the secondary ink")
            for (other in listOf(guest, kids)) {
                val tile = tile(nodes(scene), other.name)
                assertFalse(tile.config.contains(SemanticsProperties.Disabled), "$layout: ${other.name} still answers a tap")
                tile.config[SemanticsActions.OnClick].action!!.invoke()
                clock.settle()
                assertEquals(Screen.Profiles, controller.state.value.screen, "$layout: ${other.name} never switches offline")
                assertTrue(brightNotePixels(scene) > 20, "$layout: choosing ${other.name} brightens the line on the next frame")
                val deadline = System.nanoTime() + WAIT_TIMEOUT.inWholeNanoseconds
                while (brightNotePixels(scene) > 0) assertTrue(System.nanoTime() < deadline, "$layout: the line settles back")
            }
            if (layout.television) scene.renderUntil(what = "focus on the current profile") {
                nodes(scene).any { it.config.getOrNull(SemanticsProperties.Focused) == true && labels(it).contains(me.name) }
            }
            controller.selectProfile(kids.id)
            clock.settle()
            assertEquals(Screen.Profiles, controller.state.value.screen, "$layout: another profile never asks for a PIN or the server offline")
            tile(nodes(scene), me.name).config[SemanticsActions.OnClick].action!!.invoke()
            clock.settle()
            assertEquals(Screen.Downloads, controller.state.value.screen, "$layout: the current profile opens Downloads at once")
        }
    }

    @Test fun backFromTheColdOfflinePickerReturnsToDownloads() {
        val clock = ControllerClock()
        val scope = clock.scope
        val controller = ApplicationController(scope, store)
        try {
            controller.mutable.value = ApplicationState(screen = Screen.Profiles, offline = true, lastProfile = me)
            assertTrue(controller.state.value.canNavigateBack(), "Back stays in the app")
            controller.navigateBack()
            assertEquals(Screen.Downloads, controller.state.value.screen)
        } finally { clock.close() }
    }

    private fun picker(layout: Layout, state: ApplicationState, check: (ApplicationController, ImageComposeScene, ControllerClock) -> Unit) {
        val clock = ControllerClock()
        val scope = clock.scope
        val controller = ApplicationController(scope, store)
        controller.mutable.value = state
        val scene = uiScene(layout.width, layout.height) {
            ViptvTheme(television = layout.television, pointer = layout.desktop || layout.browser) {
                App(television = layout.television, browser = layout.browser, desktopChrome = layout.desktop,
                    providedController = controller, manageControllerLifecycle = false)
            }
        }
        try {
            scene.renderUntil(clock, what = { "the offline picker at $layout" }) { nodes(scene).any { text(it) == OFFLINE_PROFILES } }
            check(controller, scene, clock)
        } finally {
            scene.close()
            clock.close()
        }
    }

    private var clock = 0L
    private fun brightNotePixels(scene: ImageComposeScene): Int {
        val bounds = nodes(scene).first { text(it) == OFFLINE_PROFILES }.boundsInRoot
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        val time = ++clock * 16_666_667L + 1_000_000_000_000L
        scene.renderFrame(time)
        val shot = scene.render(time).use { org.jetbrains.skia.Bitmap.makeFromImage(it) }
        var bright = 0
        for (y in bounds.top.toInt() until bounds.bottom.toInt()) for (x in bounds.left.toInt() until bounds.right.toInt())
            if ((shot.getColor(x, y) and 0xFF) > 0xD8) bright++
        return bright
    }

    private fun tile(nodes: List<SemanticsNode>, name: String) =
        nodes.single { it.config.contains(SemanticsActions.OnClick) && labels(it).contains(name) }
    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
    private fun text(node: SemanticsNode): String = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    private fun labels(node: SemanticsNode): String =
        (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + listOf(text(node))).joinToString(" ")
}
