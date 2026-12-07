package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.components.SideNavigation
import org.viptv.app.connection.Profile
import org.viptv.app.features.entry.ProfilesScreen
import org.viptv.app.features.home.DesktopHero
import org.viptv.app.features.search.SearchScreen
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopPolishUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }

    private fun textOf(node: SemanticsNode): String =
        (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).joinToString(" ")

    private fun luminance(argb: Int): Int =
        ((argb shr 16 and 0xFF) + (argb shr 8 and 0xFF) + (argb and 0xFF)) / 3

    @Test fun desktopProfilesWrapMultipleProfilesWithoutHorizontalOverflow() {
        val eight = (1..8).map { Profile("$it", "Member $it", avatar = null, locked = it == 3) }
        val scene = ImageComposeScene(1024, 768, Density(1f)) {
            ViptvTheme(pointer = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    ProfilesScreen(
                        profiles = eight, busy = false, error = null, local = true, managing = false,
                        compact = false, desktop = true,
                        select = {}, edit = {}, manage = {}, done = {}, create = {},
                    )
                }
            }
        }
        try {
            repeat(20) { scene.render(it * 16_666_667L).close() }
            val all = nodes(scene)
            val tiles = eight.map { p ->
                all.single { it.config.contains(SemanticsActions.OnClick) && textOf(it).contains(p.name) }
            }
            for (tile in tiles) {
                assertTrue(tile.boundsInRoot.left >= 24f, "${textOf(tile)} has left padding: ${tile.boundsInRoot}")
                assertTrue(tile.boundsInRoot.right <= 1000f, "${textOf(tile)} stays inside the 1024px window: ${tile.boundsInRoot}")
            }
            val rows = tiles.map { it.boundsInRoot.top.toInt() }.distinct()
            assertTrue(rows.size >= 2, "8 profiles wrap into multiple rows at 1024px instead of overflowing horizontally: $rows")
        } finally { scene.close() }
    }

    @Test fun searchFilterPillFocusRingStaysInsideItsBoundsAndIsNeverClipped() {
        val scene = ImageComposeScene(1024, 600, Density(1f)) {
            ViptvTheme(pointer = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    SearchScreen(
                        term = "dune", results = emptyList(), addons = emptyList(), busy = false, error = null,
                        desktop = true, query = {}, open = {}, editQuery = {},
                    )
                }
            }
        }
        try {
            repeat(15) { scene.render(it * 16_666_667L).close() }
            val moviesTab = nodes(scene).first { it.config.contains(SemanticsActions.OnClick) && textOf(it) == "Movies" }
            assertTrue(moviesTab.config[SemanticsActions.RequestFocus].action!!.invoke(), "Movies tab takes focus")
            val bitmap = scene.render(300_000_000L).use { Bitmap.makeFromImage(it) }
            val b = moviesTab.boundsInRoot
            val cx = b.center.x.toInt()
            val cy = b.center.y.toInt()
            // Top and bottom inset ring edges must be bright white (not clipped by the LazyRow).
            assertTrue(luminance(bitmap.getColor(cx, b.top.toInt() + 1)) > 200, "top focus ring edge is visible inside the LazyRow")
            assertTrue(luminance(bitmap.getColor(cx, b.bottom.toInt() - 1)) > 200, "bottom focus ring edge is visible inside the LazyRow")
            assertTrue(luminance(bitmap.getColor(b.left.toInt() + 1, cy)) > 200, "left focus ring edge is visible")
            assertTrue(luminance(bitmap.getColor(b.right.toInt() - 1, cy)) > 200, "right focus ring edge is visible")
        } finally { scene.close() }
    }

    @Test fun sideNavigationFocusRingStaysInsideBounds() {
        val scene = ImageComposeScene(200, 700, Density(1f)) {
            ViptvTheme(pointer = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    SideNavigation(Screen.Home) {}
                }
            }
        }
        try {
            repeat(15) { scene.render(it * 16_666_667L).close() }
            val live = nodes(scene).first { it.config.contains(SemanticsActions.OnClick) && textOf(it).contains("Live") }
            assertTrue(live.config[SemanticsActions.RequestFocus].action!!.invoke(), "Live rail item takes focus")
            val bitmap = scene.render(300_000_000L).use { Bitmap.makeFromImage(it) }
            val b = live.boundsInRoot
            val cx = b.center.x.toInt()
            val cy = b.center.y.toInt()
            assertTrue(luminance(bitmap.getColor(cx, b.top.toInt() + 1)) > 200, "rail top focus ring is visible inside bounds")
            assertTrue(luminance(bitmap.getColor(cx, b.bottom.toInt() - 1)) > 200, "rail bottom focus ring is visible inside bounds")
            assertTrue(luminance(bitmap.getColor(b.left.toInt() + 1, cy)) > 200, "rail left focus ring is visible inside bounds")
            assertTrue(luminance(bitmap.getColor(b.right.toInt() - 1, cy)) > 200, "rail right focus ring is visible inside bounds")
        } finally { scene.close() }
    }

    @Test fun sideNavigationAddonsButtonCallsOpenAddons() {
        var addonsOpened = 0
        var navigated: Screen? = null
        val scene = ImageComposeScene(200, 700, Density(1f)) {
            ViptvTheme(pointer = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    SideNavigation(Screen.Home, openAddons = { addonsOpened++ }) { navigated = it }
                }
            }
        }
        try {
            repeat(10) { scene.render(it * 16_666_667L).close() }
            val addons = nodes(scene).first { it.config.contains(SemanticsActions.OnClick) && textOf(it).contains("Add-ons") }
            assertTrue(addons.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(1, addonsOpened, "Add-ons rail action opens Add-ons directly")
            assertNull(navigated, "Add-ons rail action does not fall back to generic Settings navigation")
        } finally { scene.close() }
    }

    @Test fun desktopTitleBarHidesUnwiredCastAndRemoteButtons() {
        val scene = ImageComposeScene(1280, 100, Density(1f)) {
            ViptvTheme(pointer = true) {
                DesktopTitleBar(ApplicationState(screen = Screen.Home), mac = false,
                    navigate = {}, search = {}, menu = {}, minimize = {}, maximize = {}, close = {}, Modifier)
            }
        }
        try {
            repeat(10) { scene.render(it * 16_666_667L).close() }
            val labels = nodes(scene).map(::textOf)
            assertTrue(labels.none { it.contains("Watch on TV") }, "unwired Watch on TV button is hidden: $labels")
            assertTrue(labels.none { it.contains("TV remote") }, "unwired TV remote button is hidden: $labels")
        } finally { scene.close() }
    }

    @Test fun desktopHeroKeepsTitleVisibleWhenLogoUrlIsBlank() {
        val card = PreviewData.hero.copy(logo = "")
        val scene = ImageComposeScene(1280, 700, Density(1f)) {
            ViptvTheme(pointer = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    DesktopHero(card, {}, {})
                }
            }
        }
        try {
            repeat(15) { scene.render(it * 16_666_667L).close() }
            assertTrue(nodes(scene).any { textOf(it).contains(card.title) }, "blank logo falls back to the title text")
        } finally { scene.close() }
    }
}
