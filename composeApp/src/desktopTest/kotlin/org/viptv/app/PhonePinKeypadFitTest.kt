@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.features.entry.ProfilePinScreen
import org.viptv.app.preview.PreviewData
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(CaseRunner::class)
class PhonePinKeypadFitTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    data class Shown(val width: Int, val textSize: Float, val gap: Float) {
        override fun toString() = "$width dp at text $textSize"
    }

    private val phones = listOf(Shown(390, 1f, 25f), Shown(320, 1f, 25f), Shown(390, 2f, 25f), Shown(320, 2f, 10f))

    data class Heading(val width: Int, val textSize: Float, val name: String, val leaving: Boolean) {
        override fun toString() = "${if (leaving) "leaving" else "entering"} $name on $width dp at text $textSize"
    }

    private val headings = listOf(Heading(390, 2f, "cedes", false), Heading(390, 1f, "Grandmother Josephine", true),
        Heading(320, 1.3f, "Grandmother Josephine", false))

    private fun <T> onPinPage(surface: TestSurface, name: String = PreviewData.profile.name, leaving: Boolean = false, check: (List<SemanticsNode>) -> T): T {
        val scene = surface.scene(deterministicImages) {
            surface.Themed { ProfilePinScreen(PreviewData.profile.copy(name = name), compact = true, busy = false, error = null, submit = {}, back = {}, leaving = leaving) }
        }
        return try {
            repeat(6) { scene.renderFrame(it * 16_000_000L) }
            fun all(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::all)
            check(scene.semanticsOwners.flatMap { all(it.rootSemanticsNode) })
        } finally { scene.close() }
    }

    private fun keys(nodes: List<SemanticsNode>) = ((0..9).map { "$it" } + listOf("OK", "⌫")).associateWith { name ->
        nodes.single { node -> node.config.getOrNull(SemanticsActions.OnClick) != null &&
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().firstOrNull()?.text == name }
    }

    @Test @Each("phones") fun everyKeyIsRoundAndOnScreen(shown: Shown) {
        val surface = TestSurface("pin", shown.width, 900, 2f, FormFactor.Touch, fontScale = shown.textSize)
        onPinPage(surface) { nodes ->
            val keys = keys(nodes)
            for ((name, key) in keys) {
                assertEquals(key.size.height, key.size.width, "$shown: key $name is round")
                assertTrue(key.positionInRoot.x >= 0f && key.positionInRoot.x + key.size.width <= surface.width, "$shown: key $name is on screen at ${key.positionInRoot}")
            }
            for ((left, right) in listOf("1" to "2", "2" to "3", "OK" to "0", "0" to "⌫")) {
                val gap = keys.getValue(right).positionInRoot.x - keys.getValue(left).positionInRoot.x - keys.getValue(left).size.width
                assertTrue(abs(gap - surface.px(shown.gap)) <= 1f, "$shown: $gap px between $left and $right")
            }
        }
    }

    @Test fun everyKeyShowsWithoutScrollingAtTheLargestText() = onPinPage(Surfaces.phoneLargeFont2) { nodes ->
        for ((name, key) in keys(nodes)) {
            val bottom = key.positionInRoot.y + key.size.height
            assertTrue(bottom <= Surfaces.phoneLargeFont2.height, "key $name ends at $bottom of ${Surfaces.phoneLargeFont2.height}")
        }
    }

    @Test @Each("headings") fun everyLineOfTheHeadingIsCentredInsideThePage(heading: Heading) {
        val surface = TestSurface("pin", heading.width, 844, 2f, FormFactor.Touch, fontScale = heading.textSize)
        onPinPage(surface, heading.name, heading.leaving) { nodes ->
            val text = nodes.single { it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text.startsWith("Enter ") } }
            val layout = mutableListOf<TextLayoutResult>().also { text.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(it) }.single()
            assertTrue(layout.lineCount > 1, "$heading: the heading must wrap here")
            for (line in 0 until layout.lineCount) {
                val left = text.positionInRoot.x + layout.getLineLeft(line)
                val right = surface.width - text.positionInRoot.x - layout.getLineRight(line)
                assertTrue(left >= surface.px(24f) - 1f && right >= surface.px(24f) - 1f, "$heading: line $line leaves $left px and $right px")
                assertTrue(abs(left - right) <= 2f, "$heading: line $line is off centre, $left px and $right px")
            }
        }
    }
}
