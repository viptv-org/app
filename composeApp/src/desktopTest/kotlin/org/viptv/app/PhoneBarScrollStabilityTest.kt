package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.viptv.app.components.FocusLazyVerticalGrid
import org.viptv.app.components.LocalBarsFadeContent
import org.viptv.app.components.LocalBottomBarFades
import org.viptv.app.components.LocalBottomClearance
import org.viptv.app.components.LocalPhoneScroll
import org.viptv.app.components.PhoneBottomBar
import org.viptv.app.components.PhoneScroll
import org.viptv.app.components.bottomBarClearance
import org.viptv.app.components.bottomBarSlide
import org.viptv.app.features.library.LibraryScreen
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class PhoneBarScrollStabilityTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun phoneScroll() = PhoneScroll().apply { thresholdsPx(24f, 48f) }

    @Test fun wobbleBelowTheHideThresholdKeepsTheBar() {
        val scroll = phoneScroll()
        repeat(20) { scroll.onScrollDelta(-0.5f); scroll.onScrollDelta(0.5f) }
        scroll.onScrollDelta(-23f)
        assertFalse(scroll.barHidden, "less than 24 dp of continuous downward scroll keeps the bar")
        scroll.onScrollDelta(-1f)
        assertTrue(scroll.barHidden, "24 dp of real downward scroll hides it")
        scroll.onScrollDelta(30f)
        scroll.onScrollDelta(-0.5f)
        scroll.onScrollDelta(30f)
        assertTrue(scroll.barHidden, "a down frame restarts the reveal distance")
        scroll.onScrollDelta(18f)
        assertFalse(scroll.barHidden, "48 dp of continuous upward scroll reveals it")
        scroll.onScrollDelta(-30f)
        scroll.reset()
        assertFalse(scroll.barHidden, "reset always shows the bar")
    }

    @Test fun aShortListNeverHidesTheBar() {
        val scroll = phoneScroll()
        val scene = gridPage(scroll, rows = 2)
        try {
            frames(scene)
            repeat(5) { scrollBy(scene, 300f); frames(scene, 4) }
            assertFalse(scroll.barHidden, "a list that cannot scroll keeps the bar")
        } finally { scene.close() }
    }

    @Test fun aBarHiddenWhileThePageSitsAtItsTopComesBack() {
        val scroll = phoneScroll()
        val scene = gridPage(scroll, rows = 2)
        try {
            frames(scene)
            scroll.onScrollDelta(-200f)
            frames(scene, 4)
            assertFalse(scroll.barHidden, "a page at its top shows the bar even when it was already at the top")
        } finally { scene.close() }
    }

    @Test fun aMediumListAtItsEndDoesNotOscillate() {
        val scroll = phoneScroll()
        val scene = gridPage(scroll, rows = 6)
        try {
            frames(scene)
            scrollBy(scene, 2000f); frames(scene, 24)
            assertTrue(scroll.barHidden, "scrolling to the end hides the bar")
            val offsets = (1..40).map { frames(scene, 1); gridNode(scene).config[SemanticsProperties.VerticalScrollAxisRange].value() to scroll.barHidden }
            assertEquals(1, offsets.distinct().size, "offset and bar stay put once the list rests: $offsets")
            scrollBy(scene, -60f); frames(scene, 24)
            assertFalse(scroll.barHidden, "scrolling up 60 dp shows the bar on the first try")
        } finally { scene.close() }
    }

    @Test fun myListHeaderDoesNotJumpWhenThePageLeavesItsTop() {
        val scroll = phoneScroll()
        val movies = (1..42).map { Card(MediaIdentity("jump-movie-$it", "movie", emptyList()), provider_id = "addon:1", title = "Fixture $it", badges = emptyList()) }
        val scene = page(scroll) { LibraryScreen(movies, true, false, {}, {}, {}) }
        try {
            frames(scene)
            val before = historyTop(scene)
            scrollBy(scene, 4f); frames(scene, 30)
            assertEquals(before - 4f, historyTop(scene), 0.5f, "content moves by the scroll distance alone")
            scrollBy(scene, -4f); frames(scene, 30)
            assertEquals(before, historyTop(scene), 0.5f, "returning to the top restores the same position")
        } finally { scene.close() }
    }

    private fun historyTop(scene: ImageComposeScene) =
        nodes(scene).first { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "History" } == true }.boundsInRoot.top

    private fun gridPage(scroll: PhoneScroll, rows: Int) = page(scroll) {
        FocusLazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize()) {
            items(rows * 3) { Box(Modifier.fillMaxWidth().height(160.dp).background(Palette.surface)) }
        }
    }

    private fun page(scroll: PhoneScroll, content: @Composable () -> Unit) = ImageComposeScene(390, 844, Density(1f)) {
        ViptvTheme(false) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
            CompositionLocalProvider(LocalPhoneScroll provides scroll, LocalBarsFadeContent provides true,
                LocalBottomBarFades provides true, LocalBottomClearance provides bottomBarClearance()) {
                Box(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize()) { content() }
                    Box(Modifier.align(Alignment.BottomCenter)) { PhoneBottomBar(Screen.Library, {}, bottomBarSlide(hidden = scroll.barHidden)) }
                }
            }
        } }
    }.also { frame = 0 }

    private fun scrollBy(scene: ImageComposeScene, delta: Float) {
        gridNode(scene).config[SemanticsActions.ScrollBy].action!!.invoke(0f, delta)
    }

    private fun gridNode(scene: ImageComposeScene) = nodes(scene).filter { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
        .maxByOrNull { it.boundsInRoot.height } ?: fail("no scrolling page")

    private var frame = 0L
    private fun frames(scene: ImageComposeScene, count: Int = 12) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
}
