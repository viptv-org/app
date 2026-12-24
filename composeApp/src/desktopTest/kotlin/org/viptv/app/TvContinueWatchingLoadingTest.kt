package org.viptv.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.features.continuewatching.ContinueWatchingPage
import org.viptv.app.features.library.ContinueWatchingSection
import org.viptv.app.features.library.MyListSegment
import org.viptv.app.features.library.TvLibraryScreen
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.theme.LocalTvTextScale
import org.viptv.app.theme.Palette
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@TestTimeout(120)
class TvContinueWatchingLoadingTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun thePlaceholdersSitWhereTheCardsWill() = listOf(Surfaces.tv, Surfaces.tvLargeText).forEach { surface ->
        var page by mutableStateOf(ContinueWatchingPage(emptyList(), loaded = false, busy = true))
        val scene = uiScene(surface.width, surface.height, Density(surface.density, surface.fontScale)) {
            CompositionLocalProvider(LocalTvTextScale provides surface.tvTextScale) {
                surface.Themed {
                    TvLibraryScreen(emptyList(), available = true, open = {}, home = {}, segment = MyListSegment.Continue,
                        continueWatching = ContinueWatchingSection(page, play = {}, more = null, retry = {}, remove = null, home = {}))
                }
            }
        }
        try {
            fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
            fun label(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString()
            var frame = 0L
            repeat(12) { scene.render(frame++ * FRAME_NANOS).close() }
            val loading = nodes().count { label(it) == "Loading" }
            val pixels = scene.render(frame * FRAME_NANOS).use { it.toComposeImageBitmap().toPixelMap() }
            scene.capture("VIPTV_SETTINGS_RENDERS", surface, "continue-loading", frame++ * FRAME_NANOS)

            page = ContinueWatchingPage((1..12).map(ContinueWatchingHost::card), loaded = true)
            repeat(12) { scene.render(frame++ * FRAME_NANOS).close() }
            scene.capture("VIPTV_SETTINGS_RENDERS", surface, "continue-loaded", frame * FRAME_NANOS)
            val cards = nodes().filter { label(it).startsWith("Show ") }.map(SemanticsNode::boundsInRoot).filter { it.height > 0 }
            assertTrue(cards.size >= 8, "$surface shows two rows of cards at least: $cards")
            assertEquals(1, loading, "$surface: one node says the list is loading")

            val gap = cards[1].left - cards[0].right
            val inset = gap / 2
            fun pixel(x: Float, y: Float) = if (y >= surface.height) null else pixels[x.roundToInt(), y.roundToInt()]
            cards.forEachIndexed { index, card ->
                val artwork = Rect(card.left, card.top, card.right, card.top + card.width * 9 / 16)
                listOf(artwork.left + inset to artwork.top + inset, artwork.right - inset to artwork.top + inset,
                    artwork.left + inset to artwork.bottom - inset, artwork.right - inset to artwork.bottom - inset).forEach { (x, y) ->
                    pixel(x, y)?.let { assertNotEquals(Palette.background, it, "$surface: no placeholder at $x,$y in card $index") }
                }
                listOf(artwork.left + inset to artwork.top - 4f, artwork.left + inset to artwork.bottom + 4f).forEach { (x, y) ->
                    pixel(x, y)?.let { assertEquals(Palette.background, it, "$surface: a placeholder runs over the edge at $x,$y of card $index") }
                }
                if (index % 4 != 3) pixel(artwork.right + inset, artwork.center.y)?.let {
                    assertEquals(Palette.background, it, "$surface: a placeholder fills the gap after card $index")
                }
            }
        } finally { scene.close() }
    }
}
