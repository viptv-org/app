@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.TvPageScene.Companion.box
import org.viptv.app.TvPageScene.Companion.isControl
import org.viptv.app.TvPageScene.Companion.isShown
import org.viptv.app.TvPageScene.Companion.label
import org.viptv.app.TvPageScene.Companion.lines
import org.viptv.app.features.entry.loadAvatarCatalog
import org.viptv.app.guardrails.TestTimeout

@TestTimeout(900)
class TvTextAndRingRoomTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun textKeepsClearOfTheEdgeOnEveryCatalogPage() = check(TvPages.catalog, TEXT_SIZES, ::textProblems)

    @Test fun textKeepsClearOfTheEdgeOnEveryBrowsingState() = check(TvPages.browsing, TEXT_SIZES, ::textProblems)

    @Test fun textKeepsClearOfTheEdgeOnEveryWatchingState() = check(TvPages.watching, TEXT_SIZES, ::textProblems)

    @Test fun textKeepsClearOfTheEdgeOnEverySetupState() = check(TvPages.setup, TEXT_SIZES, ::textProblems)

    @Test fun everyFocusedControlShowsItsWholeRingOnEveryBrowsingState() = check(TvPages.browsing, LARGE_TEXT, ::ringProblems)

    @Test fun everyFocusedControlShowsItsWholeRingOnEveryWatchingState() = check(TvPages.watching, LARGE_TEXT, ::ringProblems)

    @Test fun everyFocusedControlShowsItsWholeRingOnEverySetupState() = check(TvPages.setup, LARGE_TEXT, ::ringProblems)

    @Test fun everyRowOfTheProfileMenuDrawsARing() = check(TvPages.browsing.filter { it.name == PROFILE_MENU }, TEXT_SIZES) { scene ->
        val rings = rings(scene)
        rings.filter { it.sides.min() < 2 }.map { "'${it.label}' shows ${it.sides}" } + listOfNotNull("only ${rings.size} rows".takeIf { rings.size < 2 })
    }

    @Test fun theRemoteStaysInTheWindowOnTopOfEveryState() {
        val walked = mutableListOf<String>()
        check(TvPages.browsing + TvPages.watching + TvPages.setup, listOf(SMALL)) { scene ->
            val opened = scene.focusedInEachWindow()
            val top = scene.windowWithTheFocus()
            if (top < 1) return@check emptyList()
            walked += scene.name
            WALK.mapNotNull { key ->
                scene.press(key)
                val now = scene.focusedInEachWindow()
                if (now.size < opened.size || (now.take(top) == opened.take(top) && now[top] != null)) null else "$key took the focus from $opened to $now"
            }
        }
        assertTrue(PROFILE_MENU in walked, "the profile menu is a window over the page: $walked")
    }

    private fun check(pages: List<TvPage>, sizes: List<TestSurface>, find: (TvPageScene) -> List<String>) {
        runBlocking { loadAvatarCatalog() }
        val problems = pages.filterNot { it.name in GUIDES }.flatMap { page ->
            sizes.flatMap { surface ->
                runCatching { TvPageScene(deterministicImages, surface, page).use(find) }.getOrElse { listOf("did not lay out: $it") }
                    .map { "${page.name} at text size ${surface.tvTextScale}: $it" }
            }
        }
        assertTrue(problems.isEmpty(), "${problems.size} problems:\n${problems.joinToString("\n")}")
    }

    internal companion object {
        val TEXT_SIZES = listOf(1f, 1.3f, 2f).map { TestSurface("tv-text-$it", 960, 540, 2f, FormFactor.Television, tvTextScale = it) }
        private val LARGE_TEXT = TEXT_SIZES.filter { it.tvTextScale == 1.3f }
        private val SMALL = TestSurface("tv-1x", 960, 540, 1f, FormFactor.Television)
        private val WALK = listOf(Key.DirectionLeft, Key.DirectionRight) + List(6) { Key.DirectionDown } + List(8) { Key.DirectionUp } +
            listOf(Key.DirectionLeft, Key.DirectionRight)
        // The guide's rows have a fixed height and draw their focus inside the cell.
        private val GUIDES = setOf("live", "live-filters", "live-notice")
        private const val PROFILE_MENU = "profile-menu"
        private const val TEXT_ROOM = 3f
        private const val RING_REACH = 14
        private const val TOP = 1
        private const val BRIGHT = 128

        private fun texts(node: SemanticsNode): List<SemanticsNode> = node.children.filterNot { it.isControl() }.flatMap { listOf(it) + texts(it) }

        // A card's or profile's caption stands under its picture: the control has no edge there and its ring goes round the picture.
        private fun isCaption(lines: Rect, box: Rect) = lines.top - box.top >= box.width / 2

        // The first row of a day takes its heading into its own box, so the ring starts below the box's top edge.
        private fun underHeading(scene: TvPageScene, control: SemanticsNode): Boolean {
            val own = TvPageScene.flatten(control)
            val firstLine = own.mapNotNull { it.lines()?.top }.minOrNull() ?: return false
            val inside = own.map { it.id }.toSet()
            return scene.nodes().any { node ->
                node.id !in inside && node.isShown() && node.lines()?.let { control.box().contains(it.center) && it.bottom <= firstLine } == true
            }
        }

        fun textProblems(scene: TvPageScene): List<String> = scene.controls().flatMap { control ->
            val box = control.box()
            texts(control).mapNotNull { text ->
                val lines = text.lines()?.takeUnless { isCaption(it, box) } ?: return@mapNotNull null
                val room = listOf(lines.left - box.left, lines.top - box.top, box.right - lines.right, box.bottom - lines.bottom).map { it.roundToInt() }
                if (room.min() >= TEXT_ROOM) null else "'${text.label()}' in '${control.label()}' leaves $room of ${box.width.toInt()}x${box.height.toInt()}"
            }
        }

        private class Ring(val label: String, val box: Rect, val sides: List<Int>, val counted: List<Int>)

        private fun rings(scene: TvPageScene, skipped: (SemanticsNode) -> Boolean = { false }): List<Ring> = scene.reachable().map { it.id }.mapNotNull { id ->
            val control = scene.controls().firstOrNull { it.id == id }?.takeUnless(skipped) ?: return@mapNotNull null
            if (!scene.focus(control)) return@mapNotNull null
            val focused = scene.controls().firstOrNull { it.id == id } ?: return@mapNotNull null
            val sides = scene.pixels().use { ring(it, focused.box()) }
            Ring(focused.label(), focused.box(), sides, if (underHeading(scene, focused)) sides.filterIndexed { side, _ -> side != TOP } else sides)
        }

        fun ringProblems(scene: TvPageScene): List<String> {
            val windowOnTop = scene.windowWithTheFocus() > 0
            val asked = scene.reachable().size
            var cards = 0
            val rings = rings(scene) { control ->
                texts(control).any { text -> text.lines()?.let { isCaption(it, control.box()) } == true }.also { if (it) cards++ }
            }
            return rings.filter { it.sides.max() >= 2 && it.counted.min() < 2 }
                .map { "the ring of '${it.label}' at ${it.box} shows ${it.sides} of its four sides" } +
                listOfNotNull("no control of the open window was looked at".takeIf { windowOnTop && rings.isEmpty() && (asked == 0 || cards < asked) })
        }

        // Bright pixels outside each side, left top right bottom: a side cut by a clip loses its own.
        private fun ring(picture: Bitmap, box: Rect): List<Int> {
            fun lit(x: Float, y: Float): Boolean {
                val (column, row) = x.roundToInt() to y.roundToInt()
                if (column !in 0 until picture.width || row !in 0 until picture.height) return false
                val color = picture.getColor(column, row)
                return minOf(color shr 16 and 0xff, color shr 8 and 0xff, color and 0xff) >= BRIGHT
            }
            fun side(at: (Float, Int) -> Boolean) = listOf(.4f, .5f, .6f).minOf { along -> (1..RING_REACH).count { at(along, it) } }
            return listOf(
                side { along, out -> lit(box.left - out, box.top + box.height * along) },
                side { along, out -> lit(box.left + box.width * along, box.top - out) },
                side { along, out -> lit(box.right - 1 + out, box.top + box.height * along) },
                side { along, out -> lit(box.left + box.width * along, box.bottom - 1 + out) })
        }
    }
}
