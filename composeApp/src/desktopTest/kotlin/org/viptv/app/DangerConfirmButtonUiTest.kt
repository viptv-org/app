@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.components.DangerConfirmButton
import org.viptv.app.components.DisabledInk
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.connection.Profile
import org.viptv.app.features.entry.ProfileEditScreen
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.PendingMutations
import org.viptv.app.state.PROFILE_DELETE
import org.viptv.app.state.profileMutationTarget
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import androidx.compose.runtime.CompositionLocalProvider
import kotlin.math.abs
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestTimeout(120)
class DangerConfirmButtonUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private var frame = 0L
    private val disabledInk = DisabledInk.compositeOver(Palette.dialog)
    private val inks = listOf(Palette.text, Palette.body, Palette.secondary, Palette.tertiary, Palette.danger, disabledInk)

    @Test fun enabledDrawsTheDangerInk() = state(enabled = true, pending = false, expectedLabel = "Remove PIN", expected = Palette.danger)

    @Test fun disabledDrawsTheDisabledInk() = state(enabled = false, pending = false, expectedLabel = "Remove PIN", expected = disabledInk)

    @Test fun pendingKeepsDangerInkAndShowsTheSpinner() =
        state(enabled = true, pending = true, expectedLabel = "Removing…", expected = Palette.danger, spinner = true)

    private fun state(enabled: Boolean, pending: Boolean, expectedLabel: String, expected: Color, spinner: Boolean = false) {
        val scene = uiScene(600, 200, Density(2f)) {
            ViptvTheme {
                Box(Modifier.fillMaxSize().background(Palette.dialog), contentAlignment = Alignment.Center) {
                    DangerConfirmButton("Remove PIN", onClick = {}, enabled = enabled, pending = pending, pendingLabel = "Removing…")
                }
            }
        }
        try {
            repeat(20) { scene.renderFrame(frame++ * 16_666_667L) }
            val all = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
            assertEquals(expected, renderedInk(scene, all.first { label(it) == expectedLabel }), "$expectedLabel uses the $expected ink")
            assertTrue(all.any { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) == ProgressBarRangeInfo.Indeterminate } == spinner,
                if (spinner) "pending shows the spinner" else "no spinner outside the pending state")
        } finally { scene.close() }
    }

    @Test fun aDeleteButtonWithAnEmptyPinFieldIsDimmed() {
        val locked = Profile("2", "Harbor Kid", null, locked = true)
        val scene = uiScene(390, 844) {
            ViptvTheme {
                ProfileEditScreen(locked, 3, false, null, compact = true, back = {}, rename = { _, _ -> },
                    setPin = { _, _ -> }, setAvatar = { _, _, _ -> }, delete = {}, pinAvailable = true)
            }
        }
        try {
            repeat(16) { scene.renderFrame(frame++ * 16_666_667L) }
            click(scene, "Delete profile")
            val node = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }.first { label(it) == "Delete" }
            assertEquals(disabledInk, renderedInk(scene, node), "an empty PIN leaves Delete in the disabled ink")
        } finally { scene.close() }
    }

    @Test fun aDeletingProfileShowsTheDangerPendingSpinner() {
        val locked = Profile("2", "Harbor Kid", null, locked = true)
        val mutations = PendingMutations().starting(profileMutationTarget(PROFILE_DELETE))
        val scene = uiScene(390, 844) {
            ViptvTheme {
                CompositionLocalProvider(LocalPendingMutation provides org.viptv.app.components.PendingMutationUi(mutations)) {
                    ProfileEditScreen(locked, 3, false, null, compact = true, back = {}, rename = { _, _ -> },
                        setPin = { _, _ -> }, setAvatar = { _, _, _ -> }, delete = {}, pinAvailable = true)
                }
            }
        }
        try {
            repeat(16) { scene.renderFrame(frame++ * 16_666_667L) }
            click(scene, "Delete profile")
            val all = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
            val label = all.first { label(it) == "Deleting…" }
            assertEquals(Palette.danger, renderedInk(scene, label), "the deleting button keeps the danger ink")
            assertTrue(all.any { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) == ProgressBarRangeInfo.Indeterminate },
                "the deleting button shows the pending spinner")
        } finally { scene.close() }
    }

    private fun click(scene: ImageComposeScene, text: String) {
        frame = scene.clickWhenReady(what = "a clickable $text", from = frame, click = { node ->
            assertTrue(node.config[SemanticsActions.OnClick].action?.invoke() == true, "$text is clickable")
        }) {
            scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .firstOrNull { label(it).contains(text) && it.config.contains(SemanticsActions.OnClick) }
        }
        repeat(8) { scene.renderFrame(frame++ * 16_666_667L) }
    }

    private fun label(node: SemanticsNode): String =
        (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).joinToString(" ")

    private fun renderedInk(scene: ImageComposeScene, node: SemanticsNode): Color {
        val box = node.boundsInRoot
        val bitmap = scene.render(frame++ * 16_666_667L).use { Bitmap.makeFromImage(it) }
        try {
            val background = bitmap.getColor((box.left.toInt() - 4).coerceAtLeast(0), box.center.y.toInt())
            var best = background
            var contrast = 1.0
            for (y in box.top.toInt() until box.bottom.toInt()) for (x in box.left.toInt() until box.right.toInt()) {
                val colour = bitmap.getColor(x, y)
                val value = contrast(colour, background)
                if (value > contrast) { contrast = value; best = colour }
            }
            return inks.minByOrNull { distance(it.toArgb(), best) } ?: Color(best)
        } finally { bitmap.close() }
    }

    private fun contrast(a: Int, b: Int): Double {
        val (light, dark) = listOf(luminance(a) + .05, luminance(b) + .05).sortedDescending()
        return light / dark
    }

    private fun luminance(argb: Int): Double {
        fun channel(shift: Int): Double {
            val v = (argb shr shift and 0xFF) / 255.0
            return if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)
        }
        return .2126 * channel(16) + .7152 * channel(8) + .0722 * channel(0)
    }

    private fun distance(a: Int, b: Int): Int =
        abs((a shr 16 and 0xFF) - (b shr 16 and 0xFF)) + abs((a shr 8 and 0xFF) - (b shr 8 and 0xFF)) + abs((a and 0xFF) - (b and 0xFF))
}
