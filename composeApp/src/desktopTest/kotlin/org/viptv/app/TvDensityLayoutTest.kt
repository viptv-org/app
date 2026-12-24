@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.toSize
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.features.entry.loadAvatarCatalog
import org.viptv.app.guardrails.TestTimeout

@TestTimeout(900)
class TvDensityLayoutTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Page(val name: String, val open: List<String> = emptyList(), val content: @Composable (TestSurface) -> Unit)

    private class Placed(val what: String, val box: Rect)

    private val chips = TvStatePages.lists.single { it.name == TvStatePages.CHIPS }.let(::page)

    private class Off(val what: String, designed: Rect, drawn: Rect) {
        val left = abs(designed.left - drawn.left)
        val top = abs(designed.top - drawn.top)
        val width = abs(designed.width - drawn.width)
        val height = abs(designed.height - drawn.height)
        val seen = maxOf(maxOf(left, top), maxOf(width, height)) > ROUNDING
    }

    private class Unscaled(val pages: Set<String>, val allows: (Off) -> Boolean)

    private val unscaled = mapOf(
        "the gap between filter chips" to Unscaled(setOf("sources", "sources-loading", "library", "library-empty", "filter-chips",
            "cards-my-list", "cards-my-list-card0")) { it.left <= 32f && maxOf(it.top, it.width, it.height) <= ROUNDING },
        "the gap over a search result's title" to Unscaled(setOf("search")) {
            maxOf(it.top, it.height) <= 9f && maxOf(it.left, it.width) <= ROUNDING },
        "the initial of a profile without a picture" to Unscaled(setOf("profile-menu") + TvCardPages.all.map { "cards-${it.name}" } - "cards-details") {
            Regex("text '[A-Z]'").matches(it.what) && maxOf(maxOf(it.left, it.top), maxOf(it.width, it.height)) <= 8f },
        "Material's menu rows" to Unscaled(setOf("profile-menu")) { Regex("(control|text) '(Switch profile|Settings)'").matches(it.what) },
        "Material's button text and insets" to Unscaled(setOf("source-details")) { it.what.endsWith("'Close'") },
        "Material's text field" to Unscaled(setOf("settings-parent-pin", "settings-kids-policy", "settings-leave-pin", "settings-profile-name",
            "settings-delete-profile", "profile-rename", "profile-lock")) { true },
    )

    private fun page(state: TvStatePage) = Page(state.name, state.open) { surface ->
        surface.Themed { Box(Modifier.fillMaxSize()) { state.content(this, surface.widthDp / 1920f) } }
    }

    @Test fun everyCatalogPageLooksTheSameAtEveryDensity() =
        assertSameAtEveryDensity(PageCatalog.on(Surfaces.tv).map { Page(it.name, content = it.content) })

    @Test fun everyPageOfCardsLooksTheSameAtEveryDensity() =
        assertSameAtEveryDensity(TvCardPages.all.map { page -> Page("cards-${page.name}") { surface -> surface.Themed { page.content(false) } } })

    @Test fun everyBrowsingStateLooksTheSameAtEveryDensity() = assertSameAtEveryDensity((TvStatePages.shell + TvStatePages.lists).map(::page))

    @Test fun everyWatchingStateLooksTheSameAtEveryDensity() = assertSameAtEveryDensity((TvStatePages.live + TvStatePages.player).map(::page))

    @Test fun everySetupStateLooksTheSameAtEveryDensity() = assertSameAtEveryDensity((TvStatePages.settings + TvStatePages.entry).map(::page))

    private fun assertSameAtEveryDensity(pages: List<Page>) {
        runBlocking { loadAvatarCatalog() }
        val allowed = mutableSetOf<Pair<String, String>>()
        val problems = pages.flatMap { page ->
            runCatching {
                val designed = layout(ONE, page)
                listOf(ONE_AND_A_HALF, Surfaces.tv).flatMap { surface ->
                    differences(page.name, designed, layout(surface, page), allowed).map { "${page.name} at density ${surface.density}: $it" }
                }
            }.getOrElse { listOf("${page.name} did not lay out: $it") }
        }
        assertTrue(problems.isEmpty(), "${problems.size} TV controls change with the density:\n${problems.joinToString("\n")}")
        val stale = unscaled.flatMap { (cause, entry) -> entry.pages.map { cause to it } }
            .filter { (cause, name) -> pages.any { it.name == name } && (cause to name) !in allowed }
        assertEquals(emptyList(), stale, "these no longer change with the density: take them off the list")
    }

    @Test fun theFocusRingFollowsThePillOfEveryFilterChip() {
        val labels = listOf(TvStatePages.SELECT_CHIP, TvStatePages.TEXT_CHIP, TvStatePages.TOGGLE_CHIP, TvStatePages.ACTION_CHIP)
        val problems = listOf(ONE, ONE_AND_A_HALF, Surfaces.tv).flatMap { surface ->
            labels.mapNotNull { label -> looseRing(surface, label)?.let { "$label at density ${surface.density}: $it" } }
        }
        assertEquals(emptyList(), problems)
    }

    private fun looseRing(surface: TestSurface, label: String): String? = Laid(surface, chips).use { laid ->
        val chip = laid.control(label)
        assertTrue(chip.config[SemanticsActions.RequestFocus].action!!.invoke(), "focus $label")
        laid.settle()
        laid.capture("${chips.name}-focused-${label.lowercase().replace(' ', '-')}")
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

    private fun differences(page: String, designed: Map<String, Placed>, drawn: Map<String, Placed>, allowed: MutableSet<Pair<String, String>>) =
        (designed.keys - drawn.keys).map { "${designed.getValue(it).what} is missing" } +
            (drawn.keys - designed.keys).map { "${drawn.getValue(it).what} is extra" } +
            designed.mapNotNull { (key, expected) ->
                val actual = drawn[key] ?: return@mapNotNull null
                val off = Off(expected.what, expected.box, actual.box)
                val causes = if (off.seen) unscaled.filterValues { page in it.pages && it.allows(off) }.keys else return@mapNotNull null
                causes.forEach { allowed += it to page }
                if (causes.isNotEmpty()) null else "${expected.what} is ${actual.box.text()}, designed ${expected.box.text()}"
            }

    private fun Rect.text() = "${width.toInt()}x${height.toInt()} at ${left.toInt()},${top.toInt()}"

    private fun layout(surface: TestSurface, page: Page): Map<String, Placed> = Laid(surface, page).use { laid ->
        laid.capture(page.name)
        laid.placed()
    }

    private class Laid(private val surface: TestSurface, page: Page) : AutoCloseable {
        private var frame = 0L
        private val scene: ImageComposeScene = uiScene(surface.width, surface.height, Density(surface.density)) { page.content(surface) }

        init {
            runCatching {
                settle()
                page.open.forEach { label ->
                    frame = scene.clickWhenReady("'$label' on ${page.name}", from = frame) { find(label) }
                    settle()
                }
            }.onFailure { scene.close(); throw it }
        }

        fun settle() {
            for (step in listOf(0L, 1L, SETTLE_FRAMES / 2, SETTLE_FRAMES / 2)) { frame += step; scene.renderFrame(frame * FRAME_NANOS) }
            var boxes = placed().mapValues { it.value.box }
            for (pass in 1..SETTLE_PASSES) {
                scene.renderFrame(++frame * FRAME_NANOS)
                val before = boxes
                boxes = placed().mapValues { it.value.box }
                if (boxes == before) break
            }
        }

        fun control(label: String): SemanticsNode = checkNotNull(find(label)) { "no control '$label'" }

        private fun find(label: String) = scene.semanticsNodes().lastOrNull {
            it.config.contains(SemanticsActions.OnClick) && it.semanticsLabel().startsWith(label)
        }

        fun capture(name: String) = scene.capture("VIPTV_TV_DENSITY_CAPTURE_DIR", surface, name, ++frame * FRAME_NANOS)

        fun pixels(): Bitmap = scene.render(++frame * FRAME_NANOS).use { Bitmap.makeFromImage(it) }

        fun placed(): Map<String, Placed> {
            val seen = mutableMapOf<String, Int>()
            return scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }.filter { it.isShown() }.associate { node ->
                val kind = if (node.config.contains(SemanticsActions.OnClick)) "control" else "text"
                val what = "$kind '${node.label()}'"
                val index = seen.merge(what, 1, Int::plus)
                "$what #$index" to Placed(what, node.box())
            }
        }

        private fun SemanticsNode.isShown() = layoutInfo.isPlaced && boundsInRoot.width > 0f && boundsInRoot.height > 0f &&
            (config.contains(SemanticsActions.OnClick) || config.contains(SemanticsProperties.Text) || config.contains(SemanticsProperties.EditableText))

        private fun SemanticsNode.label(): String = flatten(this).firstNotNullOfOrNull { node ->
            (node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
                ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text })?.takeIf { it.isNotBlank() }
        } ?: config.getOrNull(SemanticsProperties.Role)?.toString() ?: "unlabelled"

        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

        override fun close() = scene.close()
    }

    private companion object {
        fun SemanticsNode.box() = Rect(positionInRoot, size.toSize())

        const val ROUNDING = 2f
        const val CHIP_HEIGHT = 56f
        const val RING = 4
        const val EDGE = 2
        const val LIGHT = 0xC0
        const val SETTLE_FRAMES = 60L
        const val SETTLE_PASSES = 20
        val ONE = TestSurface("tv-1920", 1920, 1080, 1f, FormFactor.Television)
        val ONE_AND_A_HALF = TestSurface("tv-1280", 1280, 720, 1.5f, FormFactor.Television)
    }
}
