@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.TvPageScene.Companion.box
import org.viptv.app.features.entry.loadAvatarCatalog
import org.viptv.app.guardrails.TestTimeout

@TestTimeout(900)
@RunWith(CaseRunner::class)
internal class TvDensityLayoutTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val chips = TvStatePages.lists.single { it.name == TvStatePages.CHIPS }.let(TvPages::state)
    private val catalog = TvPages.catalog
    private val cards = TvPages.cards
    private val browsing = TvPages.browsing
    private val watching = TvPages.watching
    private val setup = TvPages.setup

    @Test @Each("catalog") fun everyCatalogPageLooksTheSameAtEveryDensity(page: TvPage) = assertSameAtEveryDensity(page)

    @Test @Each("cards") fun everyPageOfCardsLooksTheSameAtEveryDensity(page: TvPage) = assertSameAtEveryDensity(page)

    @Test @Each("browsing") fun everyBrowsingStateLooksTheSameAtEveryDensity(page: TvPage) = assertSameAtEveryDensity(page)

    @Test @Each("watching") fun everyWatchingStateLooksTheSameAtEveryDensity(page: TvPage) = assertSameAtEveryDensity(page)

    @Test @Each("setup") fun everySetupStateLooksTheSameAtEveryDensity(page: TvPage) = assertSameAtEveryDensity(page)

    private fun assertSameAtEveryDensity(page: TvPage) {
        runBlocking { loadAvatarCatalog() }
        val designed = layout(ONE, page)
        val problems = listOf(ONE_AND_A_HALF, Surfaces.tv).flatMap { surface ->
            differences(designed, layout(surface, page)).map { "at density ${surface.density}: $it" }
        }
        assertTrue(problems.isEmpty(), "${problems.size} controls of $page change with the density:\n${problems.joinToString("\n")}")
    }

    @Test fun theFocusRingFollowsThePillOfEveryFilterChip() {
        val labels = listOf(TvStatePages.SELECT_CHIP, TvStatePages.TEXT_CHIP, TvStatePages.TOGGLE_CHIP, TvStatePages.ACTION_CHIP)
        val problems = listOf(ONE, ONE_AND_A_HALF, Surfaces.tv).flatMap { surface ->
            labels.mapNotNull { label -> looseRing(surface, label)?.let { "$label at density ${surface.density}: $it" } }
        }
        assertEquals(emptyList(), problems)
    }

    private fun looseRing(surface: TestSurface, label: String): String? = TvPageScene(deterministicImages, surface, chips).use { laid ->
        val chip = laid.control(label)
        assertTrue(chip.config[SemanticsActions.RequestFocus].action!!.invoke(), "focus $label")
        laid.settle()
        laid.capture("${chips.name}-focused-${label.lowercase().replace(' ', '-')}", CAPTURES)
        val at = laid.control(label).box()
        if (abs(at.height - CHIP_HEIGHT) > ROUNDING) return@use "the control is ${at.height} high, the pill $CHIP_HEIGHT"
        laid.pixels().use { pixels ->
            val x = at.center.x.roundToInt()
            val dark = { y: Int -> pixels.getColor(x, y) and 0xFF < LIGHT }
            val edges = (-RING + 1..EDGE)
            when {
                edges.any { dark(at.top.roundToInt() + it) } -> "a gap above the pill"
                edges.any { dark(at.bottom.roundToInt() - 1 - it) } -> "a gap below the pill"
                !dark(at.top.roundToInt() - RING - EDGE) || !dark(at.bottom.roundToInt() + RING + EDGE) -> "the ring is too wide"
                else -> null
            }
        }
    }

    private fun differences(designed: Map<String, PlacedControl>, drawn: Map<String, PlacedControl>) =
        (designed.keys - drawn.keys).map { "${designed.getValue(it).what} is missing" } +
            (drawn.keys - designed.keys).map { "${drawn.getValue(it).what} is extra" } +
            designed.mapNotNull { (key, expected) ->
                val actual = drawn[key]?.box ?: return@mapNotNull null
                if (expected.box.isLike(actual)) null else "${expected.what} is ${actual.text()}, designed ${expected.box.text()}"
            }

    private fun Rect.isLike(other: Rect) =
        maxOf(maxOf(abs(left - other.left), abs(top - other.top)), maxOf(abs(width - other.width), abs(height - other.height))) <= ROUNDING

    private fun Rect.text() = "${width.toInt()}x${height.toInt()} at ${left.toInt()},${top.toInt()}"

    private fun layout(surface: TestSurface, page: TvPage): Map<String, PlacedControl> = TvPageScene(deterministicImages, surface, page).use { laid ->
        laid.capture(page.name, CAPTURES)
        laid.placed()
    }

    private companion object {
        const val CAPTURES = "VIPTV_TV_DENSITY_CAPTURE_DIR"
        const val ROUNDING = 2f
        const val CHIP_HEIGHT = 56f
        const val RING = 4
        const val EDGE = 2
        const val LIGHT = 0xC0
        val ONE = TestSurface("tv-1920", 1920, 1080, 1f, FormFactor.Television)
        val ONE_AND_A_HALF = TestSurface("tv-1280", 1280, 720, 1.5f, FormFactor.Television)
    }
}
