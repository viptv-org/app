package org.viptv.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import org.viptv.app.components.*
import org.viptv.app.connection.Profile
import org.viptv.app.preview.UiPreview
import org.viptv.app.state.Screen
import org.viptv.app.theme.*
import java.io.File
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)
class ProfileMenuUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val profile = Profile("qa", "Stremio import QA", null, avatarId = "initial-blue")

    @Test fun phoneHeaderOpensTheProfileMenuInPortraitAndLandscape() {
        for ((width, height) in listOf(390 to 844, 844 to 390)) checkMenu(width, height) { navigate -> PhoneHeader(Screen.Home, profile, navigate) }
    }

    @Test fun browserTopBarOpensTheSameProfileMenuWideAndCollapsed() {
        for ((width, height) in listOf(1440 to 900, 900 to 600, 390 to 844)) checkMenu(width, height) { navigate -> TopNavigation(Screen.Home, false, navigate, profile) }
    }

    @Test fun withDownloadsThePhoneMenuListsDownloadsFirstAndOpensThePage() {
        val navigated = mutableListOf<Screen>()
        val scene = scene(390, 844, downloads = true) { PhoneHeader(Screen.Home, profile) { navigated += it } }
        try {
            open(scene)
            assertEquals(listOf("Downloads", "Switch profile", "Settings"), actions(scene))
            assertEquals(3, unmergedNodes(scene).count { it.config.getOrNull(SemanticsProperties.TestTag) == PopoverMenuItemIconTag }, "one leading icon per action")
            click(scene, "Downloads")
            assertEquals(listOf(Screen.Downloads), navigated); assertFalse(menuOpen(scene))
        } finally { scene.close() }
    }

    @Test fun downloadsOnTheDownloadsPageOnlyClosesTheMenu() {
        val navigated = mutableListOf<Screen>()
        val scene = scene(390, 844, downloads = true) { PhoneHeader(Screen.Downloads, profile) { navigated += it } }
        try {
            open(scene); click(scene, "Downloads")
            assertEquals(emptyList(), navigated); assertFalse(menuOpen(scene))
        } finally { scene.close() }
    }

    @Test fun platformsWithoutDownloadsLeaveTheRowOut() {
        for ((name, header) in listOf<Pair<String, @Composable ((Screen) -> Unit) -> Unit>>(
            "phone" to { navigate -> PhoneHeader(Screen.Home, profile, navigate) },
            "browser" to { navigate -> TopNavigation(Screen.Home, false, navigate, profile) },
            "tablet" to { navigate -> Row { TabletNavigation(Screen.Home, profile, navigate) } },
            "desktop" to { navigate -> Row { SideNavigation(Screen.Home, profile = profile, navigate = navigate) } },
        )) {
            val scene = scene(1280, 800) { header {} }
            try { open(scene); assertEquals(listOf("Switch profile", "Settings"), actions(scene), name) } finally { scene.close() }
        }
    }

    @Test fun noBarOrRailCarriesADownloadsItem() {
        for ((name, nav) in listOf<Pair<String, @Composable () -> Unit>>(
            "phone bar" to { BottomNavigation(Screen.Home) {} },
            "tablet rail" to { Row { TabletNavigation(Screen.Home, profile) {} } },
            "desktop rail" to { Row { SideNavigation(Screen.Home, profile = profile) {} } },
        )) {
            val scene = scene(1280, 800, downloads = true) { nav() }
            try {
                frames(scene)
                assertTrue(nodes(scene).none { text(it) == "Downloads" || it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Downloads") == true }, name)
            } finally { scene.close() }
        }
        val bar = scene(390, 844, downloads = true) { BottomNavigation(Screen.Downloads) {} }
        try {
            frames(bar)
            assertEquals(phoneTabDestinations.map { it.label }, nodes(bar).filter { it.config.contains(SemanticsActions.OnClick) }.map(::text).filter { it.isNotEmpty() },
                "the bar keeps four tabs and none is current on Downloads")
        } finally { bar.close() }
    }

    @Test fun railAvatarsOpenTheMenuBesideThemBottomAligned() {
        for ((name, size, rail) in listOf<Triple<String, Pair<Int, Int>, @Composable ((Screen) -> Unit) -> Unit>>(
            Triple("tablet", 1280 to 800) { navigate -> Row { TabletNavigation(Screen.Home, profile, navigate) } },
            Triple("short tablet", 1024 to 560) { navigate -> Row { TabletNavigation(Screen.Home, profile, navigate) } },
            Triple("desktop", 1280 to 800) { navigate -> Row { SideNavigation(Screen.Home, profile = profile, navigate = navigate) } },
            Triple("desktop 1440", 1440 to 900) { navigate -> Row { SideNavigation(Screen.Home, profile = profile, navigate = navigate) } },
        )) {
            val navigated = mutableListOf<Screen>()
            val scene = scene(size.first, size.second, downloads = true) { rail { navigated += it } }
            try {
                val avatar = open(scene)
                assertEquals(listOf("Downloads", "Switch profile", "Settings"), actions(scene), name)
                val menu = nodes(scene).filter { text(it) in listOf("Downloads", "Switch profile", "Settings") && it.config.contains(SemanticsActions.OnClick) }.map { it.boundsInRoot }
                assertTrue(menu.all { it.left >= avatar.right }, "$name: the menu opens beside the avatar $avatar: $menu")
                assertTrue(menu.maxOf { it.bottom } <= avatar.bottom + 1f && menu.maxOf { it.bottom } >= avatar.bottom - 24f,
                    "$name: the menu is bottom-aligned with the avatar $avatar: $menu")
                click(scene, "Switch profile")
                assertEquals(listOf(Screen.Profiles), navigated, name)
            } finally { scene.close() }
        }
    }

    @Test fun escapeClosesTheRailMenuAndFocusReturnsToTheAvatar() {
        val scene = scene(1440, 900, downloads = true) { Row { SideNavigation(Screen.Home, profile = profile) {} } }
        try {
            frames(scene)
            assertTrue(trigger(scene).config[SemanticsActions.RequestFocus].action!!.invoke())
            frames(scene)
            open(scene)
            key(scene, Key.Escape)
            assertFalse(menuOpen(scene), "Escape closes the menu")
            assertEquals(true, trigger(scene).config.getOrNull(SemanticsProperties.Focused), "focus returns to the avatar")
        } finally { scene.close() }
    }

    @Test fun theDesktopRailEndsWithTheAvatarUnderSettings() {
        val scene = scene(1440, 900) { Row { SideNavigation(Screen.Home, profile = profile) {} } }
        try {
            frames(scene)
            val settings = nodes(scene).single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("Settings") || (it.config.contains(SemanticsActions.OnClick) && it.config[SemanticsActions.OnClick].label == "Settings") }.boundsInRoot
            val avatar = trigger(scene).boundsInRoot
            assertTrue(avatar.top >= settings.bottom, "the avatar sits under Settings: $avatar vs $settings")
            assertEquals(48f, avatar.width); assertEquals(48f, avatar.height)
        } finally { scene.close() }
    }

    @Test fun withoutAProfileTheMenuKeepsBothActionsAndDropsTheHeader() {
        var navigated: Screen? = null
        val scene = scene(1440, 900) { TopNavigation(Screen.Home, false, { navigated = it }, null) }
        try {
            open(scene)
            assertFalse(nodes(scene).any { text(it).contains("Watching as") })
            assertEquals(listOf("Switch profile", "Settings"), actions(scene))
            click(scene, "Settings"); assertEquals(Screen.Settings, navigated)
        } finally { scene.close() }
    }

    @Test fun clickingOutsideDismissesTheMenuWithoutNavigating() {
        var navigated: Screen? = null
        val scene = scene(1440, 900) { TopNavigation(Screen.Home, false, { navigated = it }, profile) }
        try {
            open(scene)
            scene.sendPointerEvent(PointerEventType.Press, Offset(400f, 600f))
            scene.sendPointerEvent(PointerEventType.Release, Offset(400f, 600f))
            frames(scene, 40)
            assertFalse(menuOpen(scene)); assertNull(navigated)
        } finally { scene.close() }
    }

    @Test fun captureTheMenuOverThePreviewHome() {
        val dir = System.getenv("VIPTV_PROFILE_MENU_CAPTURE_DIR") ?: return
        for (shot in listOf(Shot("phone", 780, 1688, 2f, false), Shot("browser", 1440, 900, 1f, true), Shot("browser-collapsed", 900, 700, 1f, true))) {
            frame = 0
            val scene = ImageComposeScene(shot.w, shot.h, Density(shot.density)) { UiPreview(browser = shot.browser) }
            try {
                frames(scene, 120); open(scene)
                save(scene, dir, shot.name)
                if (shot.browser) {
                    val settings = nodes(scene).single { text(it) == "Settings" && it.config.contains(SemanticsActions.OnClick) }.boundsInRoot.center
                    scene.sendPointerEvent(PointerEventType.Move, settings)
                    frames(scene, 20); save(scene, dir, "${shot.name}-hover")
                }
            } finally { scene.close() }
        }
    }
    private fun save(scene: ImageComposeScene, dir: String, name: String) {
        File(dir).mkdirs()
        scene.render(frame++ * 16_666_667L).use { image -> image.encodeToData()!!.use { File(dir, "$name.png").writeBytes(it.bytes) } }
    }
    private data class Shot(val name: String, val w: Int, val h: Int, val density: Float, val browser: Boolean)

    private fun checkMenu(width: Int, height: Int, header: @Composable ((Screen) -> Unit) -> Unit) {
        val navigated = mutableListOf<Screen>()
        val scene = scene(width, height) { header { navigated += it } }
        try {
            open(scene)
            val headerNode = nodes(scene).single { text(it) == "Watching as Stremio import QA" }
            assertTrue(headerNode.boundsInRoot.width > 0f, "header row at ${width}x$height")
            assertEquals(listOf("Switch profile", "Settings"), actions(scene), "actions at ${width}x$height")
            assertEquals(2, unmergedNodes(scene).count { it.config.getOrNull(SemanticsProperties.TestTag) == PopoverMenuItemIconTag }, "one leading icon per action")
            val menuBounds = nodes(scene).filter { text(it) in listOf("Switch profile", "Settings") }.map { it.boundsInRoot }
            assertTrue(menuBounds.all { it.left >= 0f && it.right <= width && it.bottom <= height }, "menu inside the ${width}x$height window: $menuBounds")
            click(scene, "Switch profile")
            assertEquals(listOf(Screen.Profiles), navigated); assertFalse(menuOpen(scene))
            open(scene); click(scene, "Settings")
            assertEquals(listOf(Screen.Profiles, Screen.Settings), navigated); assertFalse(menuOpen(scene))
        } finally { scene.close() }
    }

    private fun scene(width: Int, height: Int, downloads: Boolean = false, content: @Composable () -> Unit): ImageComposeScene {
        frame = 0
        return ImageComposeScene(width, height, Density(1f)) {
            ViptvTheme(false) { CompositionLocalProvider(LocalDownloadsShown provides downloads) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) { Column { content() } }
            } }
        }
    }
    private fun trigger(scene: ImageComposeScene) =
        nodes(scene).single { it.config.contains(SemanticsActions.OnClick) && it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("Profile menu") && text(it).isEmpty() }
    private fun open(scene: ImageComposeScene): androidx.compose.ui.geometry.Rect {
        frames(scene)
        val trigger = trigger(scene)
        assertTrue(trigger.config[SemanticsActions.OnClick].action!!.invoke())
        frames(scene, 40)
        assertTrue(menuOpen(scene))
        return trigger.boundsInRoot
    }
    private fun menuOpen(scene: ImageComposeScene) = nodes(scene).any { text(it) == "Switch profile" }
    private fun actions(scene: ImageComposeScene) = nodes(scene).filter { it.config.contains(SemanticsActions.OnClick) && text(it) in listOf("Downloads", "Switch profile", "Settings") }
        .sortedBy { it.boundsInRoot.top }.map(::text)
    private fun click(scene: ImageComposeScene, label: String) {
        frame = scene.clickWhenReady(what = "a clickable '$label'", from = frame) {
            nodes(scene).firstOrNull { text(it) == label && it.config.contains(SemanticsActions.OnClick) }
        }
        frames(scene, 40)
    }
    private fun key(scene: ImageComposeScene, key: Key) {
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        frames(scene, 40)
    }
    private var frame = 0L
    private fun frames(s: ImageComposeScene, count: Int = 20) = repeat(count) { s.render(frame++ * 16_666_667L).close() }
    private fun nodes(s: ImageComposeScene) = s.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun unmergedNodes(s: ImageComposeScene) = s.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }
    private fun flatten(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::flatten)
    private fun text(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
}
