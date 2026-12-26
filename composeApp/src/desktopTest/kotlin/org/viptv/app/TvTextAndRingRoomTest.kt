@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.TvPageScene.Companion.box
import org.viptv.app.TvPageScene.Companion.isControl
import org.viptv.app.TvPageScene.Companion.isShown
import org.viptv.app.TvPageScene.Companion.isText
import org.viptv.app.TvPageScene.Companion.label
import org.viptv.app.TvPageScene.Companion.lines
import org.viptv.app.TvPageScene.Companion.missingHeight
import org.viptv.app.components.READS_IN_FULL
import org.viptv.app.components.TruncationReasonKey
import org.viptv.app.features.entry.loadAvatarCatalog
import org.viptv.app.guardrails.TestTimeout

@TestTimeout(900)
@RunWith(CaseRunner::class)
internal class TvTextAndRingRoomTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val catalog = TvPages.catalog
    private val browsing = TvPages.browsing
    private val watching = TvPages.watching
    private val setup = TvPages.setup
    private val entry get() = TvPages.catalog.filter { it.name in ENTRY }

    @Test @Each("catalog") fun textKeepsClearOfTheEdgeOnEveryCatalogPage(page: TvPage) = check(listOf(page), TEXT_SIZES, ::textProblems)

    @Test @Each("browsing") fun textKeepsClearOfTheEdgeOnEveryBrowsingState(page: TvPage) = check(listOf(page), TEXT_SIZES, ::textProblems)

    @Test @Each("watching") fun textKeepsClearOfTheEdgeOnEveryWatchingState(page: TvPage) = check(listOf(page), TEXT_SIZES, ::textProblems)

    @Test @Each("setup") fun textKeepsClearOfTheEdgeOnEverySetupState(page: TvPage) = check(listOf(page), TEXT_SIZES, ::textProblems)

    @Test @Each("browsing") fun everyFocusedControlShowsItsWholeRingOnEveryBrowsingState(page: TvPage) = check(listOf(page), LARGE_TEXT, ::ringProblems)

    @Test @Each("watching") fun everyFocusedControlShowsItsWholeRingOnEveryWatchingState(page: TvPage) = check(listOf(page), LARGE_TEXT, ::ringProblems)

    @Test @Each("setup") fun everyFocusedControlShowsItsWholeRingOnEverySetupState(page: TvPage) = check(listOf(page), LARGE_TEXT, ::ringProblems)

    @Test fun textsNeverLieOnTopOfEachOtherOnEverySetupPage() =
        check(TvPages.setup + entry, TEXT_SIZES, ::overlaps)

    @Test fun everySetupPageOpensWithItsFocusOnScreen() = check(TvPages.setup + entry, TEXT_SIZES, ::focusOutOfSight)

    @Test fun aFocusedFieldKeepsItsLabelInSight() =
        check(TvPages.setup + entry, listOf(TEXT_SIZES.last(), KEYBOARD_OPEN), ::labelsOutOfSight)

    @Test fun aFocusedFieldKeepsItsLabelInSightWhenTheKeyboardOpens() =
        check(TvPages.setup + entry, TEXT_SIZES.take(1)) { scene ->
            labelsOutOfSight(scene) { listOf(TEXT_SIZES.first(), KEYBOARD_OPEN).forEach { scene.resize(it.heightDp) } }
        }

    @Test fun aPlacedPageFitsTheScreenAtNormalText() =
        check((TvPages.setup + entry).filter { it.name in ENTRY + PLACED }, TEXT_SIZES.take(1), ::scrollRoom)

    @Test fun theSeekBarsRingKeepsClearOfTheTimes() =
        check(TvPages.catalog.filter { it.name in setOf("player", "player-scrub") }, TEXT_SIZES, ::timesUnderTheRing)

    @Test fun everyRowOfTheProfileMenuDrawsARing() =
        check(TvPages.browsing.filter { it.name == PROFILE_MENU }, TEXT_SIZES) { missingRings(it, atLeast = 2) }

    @Test fun everyButtonOfAnUpdateStepDrawsItsWholeRing() = check(TvPages.updateSteps, TEXT_SIZES + OVERFLOWING) { scene ->
        missingRings(scene, atLeast = TvUpdateStep.entries.first { it.page == scene.name }.buttons)
    }

    @Test fun everyUpdateStepIsTheOneItsNameSays() = check(TvPages.updateSteps, TEXT_SIZES.take(1)) { scene ->
        val title = TvUpdateStep.entries.first { it.page == scene.name }.title
        listOfNotNull("does not show '$title'".takeIf { scene.nodes().none { it.isShown() && it.label() == title } })
    }

    @Test fun anUpdateStepTallerThanTheScreenScrollsAsAWhole() = check(TvPages.updateSteps, listOf(OVERFLOWING)) { scene ->
        focusOutOfSight(scene) + overlaps(scene) + cutTexts(scene)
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
        assertTrue(pages.isNotEmpty(), "no pages to look at")
        val problems = pages.flatMap { page ->
            sizes.flatMap { surface ->
                runCatching { TvPageScene(deterministicImages, surface, page).use(find) }.getOrElse { listOf("did not lay out: $it") }
                    .map { "${page.name} at text size ${surface.tvTextScale}: $it" }
            }
        }
        assertTrue(problems.isEmpty(), "${problems.size} problems:\n${problems.joinToString("\n")}")
    }

    internal companion object {
        val TEXT_SIZES = listOf(1f, 1.3f, 2f).map { TestSurface("tv-text-$it", 960, 540, 2f, FormFactor.Television, tvTextScale = it) }
        private val OVERFLOWING = TestSurface("tv-overflowing", 960, 300, 2f, FormFactor.Television, tvTextScale = 1.3f)
        private val LARGE_TEXT = TEXT_SIZES.filter { it.tvTextScale == 1.3f }
        private val ENTRY = setOf("splash", "signin", "signin-choice", "create-account-choice", "create-account-phone", "create-account-remote", "pairing", "profile-edit")
        private val PLACED = setOf("splash-failed", "signin-other-server", "signin-code", "signin-password", "settings-addon-address")
        private val KEYBOARD_OPEN = TestSurface("tv-keyboard", 960, 300, 2f, FormFactor.Television)
        private val SMALL = TestSurface("tv-1x", 960, 540, 1f, FormFactor.Television)
        private val WALK = listOf(Key.DirectionLeft, Key.DirectionRight) + List(6) { Key.DirectionDown } + List(8) { Key.DirectionUp } +
            listOf(Key.DirectionLeft, Key.DirectionRight)
        private const val PROFILE_MENU = "profile-menu"
        private const val TEXT_ROOM = 3f
        private const val RING_REACH = 14
        private const val TOP = 1
        private const val BRIGHT = 128
        private const val RING = 8f
        private const val LEADING = 6f
        private val TIME = Regex("[−-]?\\d+:\\d{2}(:\\d{2})?")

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

        // A scrolling line clips what it draws, and the boxes of the labels in it don't show that.
        private fun drawnLines(text: SemanticsNode): Rect? {
            val scrolling = generateSequence(text.parent) { it.parent }.firstOrNull { it.config.getOrNull(TruncationReasonKey) == READS_IN_FULL }
            return text.lines()?.let { lines -> scrolling?.let { lines.intersect(it.box()) } ?: lines }?.takeIf { it.width > 0f && it.height > 0f }
        }

        fun textProblems(scene: TvPageScene): List<String> = cutTexts(scene) + scene.controls().flatMap { control ->
            val box = control.box()
            texts(control).mapNotNull { text ->
                val lines = drawnLines(text)?.takeUnless { isCaption(it, box) } ?: return@mapNotNull null
                val room = listOf(lines.left - box.left, lines.top - box.top, box.right - lines.right, box.bottom - lines.bottom).map { it.roundToInt() }
                if (room.min() >= TEXT_ROOM) null else "'${text.label()}' in '${control.label()}' leaves $room of ${box.width.toInt()}x${box.height.toInt()}"
            }
        }

        private fun cutTexts(scene: TvPageScene): List<String> = scene.nodes().filter { it.isShown() && it.isText() && it.missingHeight() > 1f }
            .map { "'${it.label()}' lacks ${it.missingHeight().roundToInt()} px of the height it needs" }

        // The guide holds the focus itself and marks the cell inside its edge.
        private fun isGuideCell(control: SemanticsNode) = generateSequence(control.parent) { it.parent }
            .any { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) && !it.config.contains(SemanticsActions.ScrollBy) }

        private fun ringed(scene: TvPageScene) = scene.reachable().filterNot(::isGuideCell)

        private class Ring(val label: String, val box: Rect, val sides: List<Int>, val counted: List<Int>)

        private fun rings(scene: TvPageScene, skipped: (SemanticsNode) -> Boolean = { false }): List<Ring> = ringed(scene).map { it.id }.mapNotNull { id ->
            fun control() = scene.nodes().firstOrNull { it.id == id }?.takeUnless(skipped)
            if (control()?.let(scene::focus) != true) return@mapNotNull null
            val focused = control() ?: return@mapNotNull null
            val sides = scene.pixels().use { ring(it, focused.box()) }
            Ring(focused.label(), focused.box(), sides, if (underHeading(scene, focused)) sides.filterIndexed { side, _ -> side != TOP } else sides)
        }

        fun ringProblems(scene: TvPageScene): List<String> {
            val windowOnTop = scene.windowWithTheFocus() > 0
            val asked = ringed(scene).size
            val cards = mutableSetOf<Int>()
            val rings = rings(scene) { control ->
                texts(control).any { text -> text.lines()?.let { isCaption(it, control.box()) } == true }.also { if (it) cards += control.id }
            }
            return rings.filter { it.sides.max() >= 2 && it.counted.min() < 2 }
                .map { "the ring of '${it.label}' at ${it.box} shows ${it.sides} of its four sides" } +
                rings.filterNot { it.box.overlaps(scene.screen) }.map { "'${it.label}' at ${it.box} takes the focus out of sight" } +
                listOfNotNull("no control of the open window was looked at".takeIf { windowOnTop && rings.isEmpty() && (asked == 0 || cards.size < asked) })
        }

        private fun missingRings(scene: TvPageScene, atLeast: Int): List<String> {
            val rings = rings(scene)
            return rings.filter { it.sides.min() < 2 }.map { "the ring of '${it.label}' at ${it.box} shows ${it.sides} of its four sides" } +
                listOfNotNull("only ${rings.size} controls".takeIf { rings.size < atLeast })
        }

        fun focusOutOfSight(scene: TvPageScene): List<String> {
            if (scene.controls().isEmpty()) return emptyList()
            val focused = scene.nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true } ?: return listOf("nothing has focus")
            val ring = focused.box().inflate(RING)
            return if (focused.boundsInRoot == focused.box() && ring.intersect(scene.screen) == ring) emptyList()
            else listOf("'${focused.label()}' at ${focused.box()} has focus and is cut off")
        }

        fun labelsOutOfSight(scene: TvPageScene, focused: () -> Unit = {}): List<String> =
            scene.nodes().filter { it.config.contains(SemanticsProperties.EditableText) }.map { it.id to it.label() }.mapNotNull { (id, label) ->
                scene.nodes().firstOrNull { it.id == id }?.takeIf(scene::focus) ?: return@mapNotNull null
                focused()
                val title = scene.nodes().firstOrNull { it.isText() && it.label() == label } ?: return@mapNotNull null
                if (title.isShown() && title.boundsInRoot.height >= title.size.height - 1f) null else "the label '$label' is out of sight"
            }

        fun scrollRoom(scene: TvPageScene): List<String> =
            scene.nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.maxValue?.invoke() }
                .filter { it > 0f }.map { "the page is ${it.roundToInt()} px too tall" }

        fun overlaps(scene: TvPageScene): List<String> = scene.layers().flatMap { layer ->
            val pieces = layer.filter { it.isShown() && (it.isText() || it.config.getOrNull(SemanticsProperties.Role) == Role.Image) }
                .mapNotNull { node -> (if (node.isText()) node.lines() else node.boundsInRoot)?.let { node to it } }
            pieces.flatMapIndexed { index, (one, first) ->
                pieces.drop(index + 1).mapNotNull { (other, second) ->
                    val shared = first.intersect(second)
                    if (shared.width <= 1f || shared.height <= LEADING) null
                    else "'${one.label()}' and '${other.label()}' share ${shared.width.roundToInt()}x${shared.height.roundToInt()}"
                }
            }
        }

        fun timesUnderTheRing(scene: TvPageScene): List<String> {
            val bar = scene.nodes().single { it.config.contains(SemanticsActions.SetProgress) }.box().inflate(RING)
            val times = scene.nodes().filter { it.isShown() && it.isText() && TIME.matches(it.label()) }
            check(times.size >= 2) { "found ${times.map { it.label() }} for the two times" }
            return times.filter { time -> time.lines()?.overlaps(bar) == true }.map { "'${it.label()}' at ${it.lines()} runs into the ring at $bar" }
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
