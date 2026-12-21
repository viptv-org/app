package org.viptv.app.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class AccentVariant(val dir: String, val label: String, val accent: Color, val focusScale: Float, val focusLift: Boolean, val whiteRing: Boolean) {
    Amber("amber", "Amber (current)", Color(0xFFF5C542), 1f, false, false),
    A("A", "A: light grey, white ring + lift", Color(0xFFD4D4D8), 1.03f, true, true),
    B("B", "B: mid grey", Color(0xFF8E8E93), 1f, false, false),
    C("C", "C: monochrome, scale + white border", Color(0xFFF4F2EE), 1.06f, false, true),
}

val LocalAccentVariant = staticCompositionLocalOf { AccentVariant.Amber }

internal val focusRingColor: Color
    @Composable get() = if (LocalAccentVariant.current.whiteRing) Color.White else Palette.accent

internal val focusRingWidth: Dp
    @Composable get() = if (LocalAccentVariant.current.whiteRing) 2.5.dp else 1.5.dp

internal fun Color.liftedFill(variant: AccentVariant): Color = if (variant.focusLift) Palette.surface3 else this

@Composable
internal fun Modifier.variantFocus(focused: Boolean, radius: Dp): Modifier {
    val variant = LocalAccentVariant.current
    if (!focused || (variant.focusScale == 1f && !variant.focusLift)) return this
    return graphicsLayer {
        val grow = if (size.width > 640.dp.toPx()) 1f else variant.focusScale
        scaleX = grow; scaleY = grow
        if (variant.focusLift) { shadowElevation = 18.dp.toPx(); shape = RoundedCornerShape(radius); clip = false }
    }
}
