@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.Indication
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.junit.Rule
import org.viptv.app.components.focusLookIndication
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.rememberFocusLookInteractions
import org.viptv.app.theme.ViptvTheme
import kotlin.test.Test
import kotlin.test.assertEquals

class FirstPressHighlightTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val surfaces = listOf(Surfaces.phone, Surfaces.desktop1280, Surfaces.tv)

    private class Highlight : IndicationNodeFactory {
        val presses = RecordedList<String>()
        override fun create(interactionSource: InteractionSource) = object : Modifier.Node() {
            override fun onAttach() {
                coroutineScope.launch {
                    interactionSource.interactions.collect { if (it is PressInteraction) presses += it::class.simpleName!! }
                }
            }
        }
        override fun equals(other: Any?) = this === other
        override fun hashCode() = System.identityHashCode(this)
    }

    private class Control(val name: String, val modifier: @Composable (Highlight) -> Modifier)

    private val controls = listOf(
        Control("control") { Modifier.pointerClickable {} },
        Control("control with its own highlight") { highlight ->
            Modifier.clickable(rememberFocusLookInteractions(), highlight) {}
        },
    )
    private val shaped = Control("shaped control") { Modifier.pointerClickable(shape = RoundedCornerShape(8.dp)) {} }

    private inner class Fresh(private val surface: TestSurface, control: Control) {
        val highlight = Highlight()
        val focus = FocusRequester()
        private var frame = 0L
        val scene: ImageComposeScene = uiScene(200, 200, Density(1f)) {
            ViptvTheme(surface.television, pointer = surface.pointer) {
                CompositionLocalProvider(LocalIndication provides highlight) {
                    CompositionLocalProvider(LocalIndication provides focusLookIndication()) {
                        Box(Modifier.focusRequester(focus).then(control.modifier(highlight)).size(80.dp))
                    }
                }
            }
        }

        fun settle() = repeat(4) { scene.renderFrame(frame++ * FRAME_NANOS) }

        fun pointer(type: PointerEventType, x: Float) {
            scene.sendPointerEvent(type, Offset(x, 20f), type = if (surface.pointer) PointerType.Mouse else PointerType.Touch)
        }

        fun ok(type: KeyEventType) { scene.sendKeyEvent(KeyEvent(Key.Enter, type)) }
    }

    private fun lost(surface: TestSurface, control: Control, how: String, expected: List<String>, act: Fresh.() -> Unit): String? {
        val fresh = Fresh(surface, control)
        try {
            fresh.settle()
            fresh.act()
            fresh.settle()
            return "$how on a ${control.name}, ${surface.name}: ${fresh.highlight.presses}".takeIf { fresh.highlight.presses != expected }
        } finally { fresh.scene.close() }
    }

    @Test fun theFirstPressAndItsEndReachTheHighlight() = assertEquals(emptyList(), surfaces.flatMap { surface ->
        (controls + listOfNotNull(shaped.takeUnless { surface.pointer })).flatMap { control ->
            listOfNotNull(
                lost(surface, control, "a tap", listOf("Press", "Release")) {
                    pointer(PointerEventType.Press, 20f); settle(); pointer(PointerEventType.Release, 20f)
                },
                lost(surface, control, "a press that slides off", listOf("Press", "Cancel")) {
                    pointer(PointerEventType.Press, 20f); settle(); pointer(PointerEventType.Move, 190f); pointer(PointerEventType.Release, 190f)
                },
            )
        }
    })

    @Test fun theFirstOkPressOnTvReachesTheHighlight() = assertEquals(emptyList(), (controls + shaped).flatMap { control ->
        listOfNotNull(
            lost(Surfaces.tv, control, "OK on a focused control", listOf("Press", "Release")) {
                focus.requestFocus(); settle(); ok(KeyEventType.KeyDown); settle(); ok(KeyEventType.KeyUp)
            },
            lost(Surfaces.tv, control, "OK as the focus arrives", listOf("Press", "Release")) {
                focus.requestFocus(); ok(KeyEventType.KeyDown); settle(); ok(KeyEventType.KeyUp)
            },
        )
    })

    @Test fun offTvTheThemeKeepsMaterialsHighlightAsItIs() {
        val shown = mutableMapOf<String, Pair<Indication, Indication>>()
        surfaces.filterNot { it.television }.forEach { surface ->
            val scene = uiScene(10, 10) {
                MaterialTheme {
                    val material = LocalIndication.current
                    ViptvTheme(pointer = surface.pointer) { shown[surface.name] = material to LocalIndication.current }
                }
            }
            try { scene.renderFrame(0) } finally { scene.close() }
        }
        assertEquals(2, shown.size)
        assertEquals(emptyMap(), shown.filterValues { (material, own) -> material != own })
    }
}
