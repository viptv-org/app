@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvTextField
import org.viptv.app.features.settings.TvDialogAction
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TvBusyLookTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Control(val name: String, val content: @Composable (Boolean) -> Unit)

    private val controls = listOf(
        Control("button") { Action(it) },
        Control("button without an outline") { Action(it, ring = false) },
        Control("round button") { Action(it, round = true, width = 72) },
        Control("tab") { Action(it, selected = true) },
        Control("row without a fill") { Action(it, background = Color.Transparent) },
        Control("dialog button") { TvDialogAction(1f, "Remove", enabled = it, danger = true) {} },
        Control("field") { TvTextField("Living room", {}, 1f, Modifier.width(400.dp), placeholder = "Name", enabled = it, keepFocus = true) },
    )

    @Composable private fun Action(enabled: Boolean, ring: Boolean = true, round: Boolean = false, width: Int = 300,
        selected: Boolean? = null, background: Color = Palette.text.copy(alpha = .16f)) =
        TvAction(Modifier.size(width.dp, 72.dp), 1f, round = round, ring = ring, selected = selected, background = background,
            cornerRadius = if (round) 36.dp else 12.dp, enabled = enabled, keepFocus = true, activate = {}) { Text("Save", color = it) }

    private inner class Shown(control: Control) : AutoCloseable {
        private var enabled by mutableStateOf(true)
        private val elsewhere = FocusRequester()
        private var frame = 0L
        private val scene = uiScene(600, 240) {
            ViptvTheme(true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    Box(Modifier.size(1.dp).focusRequester(elsewhere).focusable())
                    Box(Modifier.padding(60.dp)) { control.content(enabled) }
                }
            }
        }

        private fun settle() = repeat(30) { scene.renderFrame(frame++ * FRAME_NANOS) }
        private fun control() = scene.semanticsNodes().first { it.config.contains(SemanticsActions.RequestFocus) && it.boundsInRoot.width > 10f }
        private fun picture() = scene.render(frame++ * FRAME_NANOS).use { Bitmap.makeFromImage(it) }

        fun problems(): List<String> {
            settle()
            assertTrue(control().config[SemanticsActions.RequestFocus].action!!.invoke())
            settle()
            val ready = picture()
            enabled = false
            settle()
            assertEquals(true, control().config.getOrNull(SemanticsProperties.Focused), "a disabled control keeps the focus")
            val busy = picture()
            elsewhere.requestFocus()
            settle()
            val idle = picture()
            val edge = control().boundsInRoot.let { 2 * (it.width + it.height) }
            return listOfNotNull(
                "looks the same as without the remote".takeIf { changed(busy, idle) < 3 * edge },
                "looks the same as when it is enabled".takeIf { changed(busy, ready) < 3 * edge },
            )
        }

        override fun close() = scene.close()
    }

    private fun changed(a: Bitmap, b: Bitmap): Int =
        (0 until a.height).sumOf { y -> (0 until a.width).count { x -> abs(brightness(a.getColor(x, y)) - brightness(b.getColor(x, y))) >= 60 } }

    private fun brightness(argb: Int) = ((argb shr 16 and 0xFF) + (argb shr 8 and 0xFF) + (argb and 0xFF)) / 3

    @Test fun aDisabledControlWithTheRemoteOnItLooksDifferentFromTheOthers() =
        assertEquals(emptyList(), controls.flatMap { control -> Shown(control).use { it.problems() }.map { "${control.name} $it" } })
}
