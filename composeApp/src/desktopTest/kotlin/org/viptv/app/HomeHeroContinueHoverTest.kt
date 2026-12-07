package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.features.home.HERO_SUMMARY_TAG
import org.viptv.app.features.home.HomeScreen
import org.viptv.app.preview.PreviewData
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class HomeHeroContinueHoverTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val featured = PreviewData.hero
    private val watched = PreviewData.watching.first()
    private val slides = listOf(featured,
        featured.copy(identity = MediaIdentity("hero-2", "movie", emptyList()), title = "Second Feature"),
        featured.copy(identity = MediaIdentity("hero-3", "movie", emptyList()), title = "Third Feature"))

    private class Shell(val scene: ImageComposeScene, val played: MutableList<Card>) : AutoCloseable {
        private var frame = 0L
        fun frames(count: Int = 1) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        fun settle() = frames(20)
        fun nodes(merged: Boolean = true): List<SemanticsNode> =
            scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(merged) }
        fun label(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString(" ")
        fun heroSummary(): String {
            val bounds = nodes(merged = false)
                .firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == HERO_SUMMARY_TAG }?.boundsInRoot
                ?: return ""
            return nodes().filter { bounds.contains(it.boundsInRoot.center) }.joinToString(" ") { label(it) }
        }
        fun card(title: String): SemanticsNode = nodes().first {
            it.config.contains(SemanticsActions.OnClick) && label(it).contains(title)
        }
        fun tagged(tag: String): SemanticsNode = nodes(merged = false).first {
            it.config.getOrNull(SemanticsProperties.TestTag) == tag
        }
        override fun close() = scene.close()
    }

    private fun shell(browser: Boolean = false): Shell {
        val played = mutableListOf<Card>()
        val home = PreviewData.home.copy(hero = featured, featured = slides)
        val scene = ImageComposeScene(1440, 1000, Density(1f)) {
            ViptvTheme(pointer = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    HomeScreen(home, television = false, open = {}, retry = {}, busy = false,
                        desktopChrome = !browser, browser = browser, play = { played += it })
                }
            }
        }
        return Shell(scene, played)
    }

    @Test fun hoveringAContinueWatchingCardLeavesTheFeaturedHeroAlone() {
        for (browser in listOf(false, true)) {
            val where = if (browser) "web" else "desktop"
            val shell = shell(browser)
            try {
                shell.settle()
                val start = shell.heroSummary()
                val row = shell.card(watched.title).boundsInRoot
                val summary = shell.tagged(HERO_SUMMARY_TAG).boundsInRoot
                assertTrue(start.contains(featured.title), "$where: the hero starts on the featured title: $start")
                assertTrue(start.contains("Featured"), "$where: the hero is labelled as the featured pick: $start")

                shell.scene.sendPointerEvent(PointerEventType.Move, row.center)
                shell.settle()

                val hero = shell.heroSummary()
                assertTrue(hero.contains(featured.title), "$where: hovering a Continue Watching card keeps the featured title: $hero")
                assertTrue(hero.contains("Featured"), "$where: the hero stays labelled as Featured: $hero")
                assertFalse(hero.contains(watched.title), "$where: the hovered card does not hijack the hero: $hero")
                assertEquals(row, shell.card(watched.title).boundsInRoot, "$where: the row below the hero never shifts")
                assertEquals(summary, shell.tagged(HERO_SUMMARY_TAG).boundsInRoot, "$where: the hero footprint never shifts")

                shell.scene.sendPointerEvent(PointerEventType.Move, Offset(1436f, 8f))
                shell.settle()
                assertTrue(shell.heroSummary().contains(featured.title),
                    "$where: leaving the card keeps the featured hero intact: ${shell.heroSummary()}")
                assertEquals(row, shell.card(watched.title).boundsInRoot, "$where: leaving the card does not shift the row")
            } finally { shell.close() }
        }
    }

    @Test fun clickingTheHoveredContinueWatchingCardStillResumesTheEpisode() {
        val shell = shell()
        try {
            shell.settle()
            val bounds = shell.card(watched.title).boundsInRoot
            shell.scene.sendPointerEvent(PointerEventType.Move, bounds.center)
            shell.settle()
            shell.scene.sendPointerEvent(PointerEventType.Press, bounds.center)
            shell.scene.sendPointerEvent(PointerEventType.Release, bounds.center)
            shell.settle()
            assertEquals(listOf(watched), shell.played, "the click still resumes the hovered episode")
        } finally { shell.close() }
    }
}
