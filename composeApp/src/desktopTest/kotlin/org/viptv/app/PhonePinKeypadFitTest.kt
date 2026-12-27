@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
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

    @Test @Each("phones") fun everyKeyIsRoundAndOnScreen(shown: Shown) {
        val surface = TestSurface("pin", shown.width, 900, 2f, FormFactor.Touch, fontScale = shown.textSize)
        val scene = surface.scene(deterministicImages) {
            surface.Themed { ProfilePinScreen(PreviewData.profile, compact = true, busy = false, error = null, submit = {}, back = {}) }
        }
        try {
            repeat(6) { scene.render(it * 16_000_000L).close() }
            fun all(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::all)
            val nodes = scene.semanticsOwners.flatMap { all(it.rootSemanticsNode) }
            val names = (0..9).map { "$it" } + listOf("OK", "⌫")
            val keys = names.associateWith { name ->
                nodes.single { node -> node.config.getOrNull(SemanticsActions.OnClick) != null &&
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().firstOrNull()?.text == name }
            }
            for ((name, key) in keys) {
                assertEquals(key.size.height, key.size.width, "$shown: key $name is round")
                assertTrue(key.positionInRoot.x >= 0f && key.positionInRoot.x + key.size.width <= surface.width, "$shown: key $name is on screen at ${key.positionInRoot}")
            }
            for ((left, right) in listOf("1" to "2", "2" to "3", "OK" to "0", "0" to "⌫")) {
                val gap = keys.getValue(right).positionInRoot.x - keys.getValue(left).positionInRoot.x - keys.getValue(left).size.width
                assertTrue(abs(gap - surface.px(shown.gap)) <= 1f, "$shown: $gap px between $left and $right")
            }
        } finally { scene.close() }
    }
}
