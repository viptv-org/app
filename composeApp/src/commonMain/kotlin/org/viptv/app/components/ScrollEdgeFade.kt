package org.viptv.app.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.viptv.app.theme.Palette

internal enum class ScrollEdge { Top, Bottom }

internal val LocalBarsFadeContent = staticCompositionLocalOf { false }

internal val LocalBottomBarFades = staticCompositionLocalOf { false }

internal val LocalBottomClearance = compositionLocalOf { 0.dp }

internal val ScrollEdgeFadeHeight = 28.dp

// The bar's box only: ScreenRoot supplies the system bars' inset, and the fade is gone once a list ends.
internal fun bottomBarClearance(): Dp = BottomBarHeight

@Composable
internal fun Modifier.pageBottomClearance(): Modifier = padding(bottom = LocalBottomClearance.current)

// The gradient is measured in pixels: a brush drawn into a shorter rect would still span the whole draw area.
private fun scrim(edge: ScrollEdge, color: Color, fade: Float, height: Float): Brush {
    val solid = (fade / height.coerceAtLeast(1f)).coerceIn(0f, 1f)
    val clear = color.copy(alpha = 0f)
    return when (edge) {
        ScrollEdge.Top -> Brush.verticalGradient(0f to color, solid to clear, endY = height)
        ScrollEdge.Bottom -> Brush.verticalGradient(0f to clear, solid to color, endY = height)
    }
}

@Composable
internal fun ScrollEdgeFade(edge: ScrollEdge, modifier: Modifier = Modifier, fade: Dp = ScrollEdgeFadeHeight,
    height: Dp = fade, color: Color = Palette.background) {
    val density = LocalDensity.current
    val fadePx = with(density) { fade.toPx() }
    val heightPx = with(density) { height.toPx() }
    Box(modifier.fillMaxWidth().height(height).background(scrim(edge, color, fadePx, heightPx)))
}

internal fun Modifier.scrollEdgeFade(edge: ScrollEdge, fade: Dp = ScrollEdgeFadeHeight, height: Dp = fade,
    color: Color = Palette.background, beyond: Dp = 0.dp, shown: () -> Boolean = { true }): Modifier = drawWithCache {
    val cover = height.toPx().coerceIn(0f, size.height)
    val gradient = fade.toPx().coerceIn(0f, cover)
    val brush = if (gradient > 0f) scrim(edge, color, gradient, cover) else null
    val top = if (edge == ScrollEdge.Top) 0f else size.height - cover
    val past = beyond.toPx()
    onDrawWithContent {
        drawContent()
        if (brush != null && shown()) translate(top = top) {
            drawRect(brush, size = Size(size.width, cover))
            if (past > 0f) drawRect(color, Offset(0f, if (edge == ScrollEdge.Top) -past else cover), Size(size.width, past))
        }
    }
}

internal fun DrawScope.topEdgeFade(height: Float, color: Color = Palette.background) {
    if (height > 0f) drawRect(scrim(ScrollEdge.Top, color, height, height), size = Size(size.width, height))
}

// Draws past the bottom of its node, so a pinned header fades the content under it without changing its own height.
internal fun Modifier.scrollEdgeFadeBelow(fade: Dp = ScrollEdgeFadeHeight, color: Color = Palette.background,
    shown: () -> Boolean): Modifier = drawWithCache {
    val height = fade.toPx()
    val brush = scrim(ScrollEdge.Top, color, height, height)
    onDrawWithContent {
        drawContent()
        if (shown()) translate(top = size.height) { drawRect(brush, size = Size(size.width, height)) }
    }
}
