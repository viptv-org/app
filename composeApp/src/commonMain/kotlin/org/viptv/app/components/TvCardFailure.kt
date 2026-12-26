package org.viptv.app.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import org.viptv.app.state.MutationTarget
import org.viptv.app.theme.Palette
import kotlin.math.roundToInt

private const val TvCardFailureWidth = 520f
private const val TvCardFailureGap = 10f
private const val TvCardFailureMargin = 24f

@Composable
internal fun TvCardFailure(target: MutationTarget, cardWidth: Dp, scale: Float, textScale: Float) {
    val mutations = LocalPendingMutation.current
    if (mutations.failure(target) == null) return
    val density = LocalDensity.current
    val gap = with(density) { (TvCardFailureGap.dp * scale).roundToPx() }
    val margin = with(density) { (TvCardFailureMargin.dp * scale).roundToPx() }
    val provider = remember(gap, margin) { TvCardFailurePosition(gap, margin) }
    val width = maxOf(cardWidth, TvCardFailureWidth.dp * scale)
    InputPopup(onDismissRequest = {}, popupPositionProvider = provider, properties = PopupProperties(focusable = false)) {
        Box(Modifier.width(width).clip(RoundedCornerShape(8.dp * scale)).background(Palette.background)
            .padding(horizontal = 4.dp * scale, vertical = 2.dp * scale)) {
            MutationFailure(target, Modifier.fillMaxWidth(), scale = textScale, retry = false)
        }
    }
}

private class TvCardFailurePosition(private val gap: Int, private val margin: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
        popupContentSize: IntSize): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width - margin).coerceAtLeast(margin)
        val x = anchorBounds.left.coerceIn(margin, maxX)
        val bottomLimit = windowSize.height - margin
        val below = anchorBounds.bottom + gap
        val above = anchorBounds.top - gap - popupContentSize.height
        val y = when {
            below + popupContentSize.height <= bottomLimit -> below
            above >= margin -> above
            popupContentSize.height <= windowSize.height - margin * 2 -> (bottomLimit - popupContentSize.height).coerceAtLeast(margin)
            else -> margin
        }
        return IntOffset(x, y)
    }
}
