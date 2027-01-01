package org.viptv.app.features.home

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.viptv.app.components.responseSpec
import org.viptv.app.theme.Palette

@Composable
internal fun HeroIndicators(count: Int, selected: Int, progress: HeroProgress, modifier: Modifier = Modifier, scale: Float = 1f,
    animated: Boolean = true, activeColor: Color = Palette.text) {
    if (count < 2) return
    val dot = 6.dp * scale
    val pill = 18.dp * scale
    val density = LocalDensity.current
    val fillPixels = with(density) { pill.roundToPx() }
    val dotPixels = with(density) { dot.roundToPx() }
    val step = dotPixels + with(density) { (8.dp * scale).roundToPx() }
    val width = with(density) { (step * (count - 1) + fillPixels).toDp() }
    SideEffect { progress.steps = fillPixels }
    val active = remember(scale) { Animatable(pill.value) }
    val response = responseSpec<Float>()
    var grown by remember { mutableIntStateOf(selected) }
    LaunchedEffect(selected, animated) {
        if (!animated || grown == selected) { grown = selected; return@LaunchedEffect }
        // Snap before claiming the new dot: claiming first lets one frame draw the incoming dot at the outgoing dot's full pill width.
        active.snapTo(dot.value)
        grown = selected
        active.animateTo(pill.value, response)
    }
    // Reserve the final width so a growing dot never remeasures the hero.
    Canvas(modifier.size(width, dot).semantics { contentDescription = "Featured ${selected + 1} of $count" }) {
        val activeWidth = when {
            !animated -> fillPixels
            grown == selected -> active.value.dp.roundToPx()
            else -> dotPixels
        }
        val radius = CornerRadius(size.height / 2)
        var x = (fillPixels - activeWidth) / 2f
        repeat(count) { index ->
            val current = index == selected
            val w = if (current) activeWidth.toFloat() else dotPixels.toFloat()
            val left = if (layoutDirection == LayoutDirection.Rtl) size.width - x - w else x
            val origin = Offset(left, 0f)
            val track = if (current) activeColor else Palette.text
            drawRoundRect(track.copy(alpha = .4f), origin, Size(w, size.height), radius)
            if (current) drawRoundRect(activeColor, origin,
                Size(w * progress.fraction.coerceIn(0f, 1f), size.height), radius)
            x += w + step - dotPixels
        }
    }
}
