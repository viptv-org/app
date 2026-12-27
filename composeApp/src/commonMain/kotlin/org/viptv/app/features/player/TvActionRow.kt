package org.viptv.app.features.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import org.viptv.app.components.ButtonLabel
import org.viptv.app.components.TvAction

internal class PlayerActionSpec(
    val key: String,
    val label: String,
    val icon: ImageVector?,
    val primary: Boolean,
    val requester: FocusRequester? = null,
    val width: Dp? = null,
    val activate: () -> Unit,
)

internal data class TvActionRowStyle(
    val scale: Float,
    val top: Dp,
    val gap: Dp,
    val height: Dp,
    val text: TextUnit,
    val line: TextUnit,
    val icon: Dp,
    val iconGap: Dp,
    val padding: Dp,
    val shadow: Dp?,
    val lift: Dp,
    val corner: Dp,
)

internal fun PlayerFailureStyle.actionRowStyle() = TvActionRowStyle(scale, actionTop, actionGap, actionHeight, actionText, actionLine,
    actionIcon, actionIconGap, actionPadding, actionShadow, actionLift, corner)

internal fun PlaybackEndStyle.actionRowStyle() = TvActionRowStyle(scale, actionTop, actionGap, actionHeight, actionText, actionLine,
    actionIcon, actionIconGap, actionPadding, actionShadow, actionLift, corner)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TvActionRow(actions: List<PlayerActionSpec>, style: TvActionRowStyle) {
    val bounds = remember { mutableStateMapOf<String, Rect>() }
    val rects = actions.mapNotNull { bounds[it.key] }
    val shape = remember(rects, style.corner) { TvActionShadowShape(rects, style.corner) }
    Box(Modifier.padding(top = style.top)) {
        FlowRow(
            Modifier.wrapContentWidth().then(style.shadow?.let { radius ->
                Modifier.dropShadow(shape, Shadow(radius = radius, color = Color.Black.copy(alpha = .45f), offset = DpOffset(0.dp, style.lift)))
            } ?: Modifier),
            horizontalArrangement = Arrangement.spacedBy(style.gap, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(style.gap),
        ) {
            actions.forEach { action ->
                DisposableEffect(action.key) { onDispose { bounds.remove(action.key) } }
                Box(Modifier.onGloballyPositioned { coordinates ->
                    val next = coordinates.boundsInParent()
                    if (bounds[action.key] != next) bounds[action.key] = next
                }) {
                    TvActionButton(action, style)
                }
            }
        }
    }
}

@Composable
private fun TvActionButton(action: PlayerActionSpec, style: TvActionRowStyle) {
    val size = Modifier.heightIn(min = style.height).then(action.width?.let { Modifier.widthIn(min = it) } ?: Modifier)
    val padding = PaddingValues(horizontal = style.padding)
    val ink: @Composable (Color) -> Unit = { color ->
        action.icon?.let { icon ->
            Icon(icon, null, Modifier.size(style.icon), tint = color)
            Spacer(Modifier.width(style.iconGap))
        }
        ButtonLabel(action.label, color, style.text, lineHeight = style.line, maxLines = 1)
    }
    if (action.primary) {
        TvAction(size, style.scale, primary = true, requester = action.requester, activate = action.activate,
            contentPadding = padding, cornerRadius = style.corner, content = { color -> ink(color) })
    } else {
        TvGlassAction(size, style.scale, requester = action.requester, activate = action.activate,
            contentPadding = padding, background = Color.White.copy(alpha = .16f), cornerRadius = style.corner) { color -> ink(color) }
    }
}

private class TvActionShadowShape(private val rects: List<Rect>, private val corner: Dp) : Shape {
    override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: LayoutDirection, density: androidx.compose.ui.unit.Density): Outline {
        val path = Path()
        val radius = with(density) { corner.toPx() }
        rects.forEach { path.addRoundRect(RoundRect(it, CornerRadius(radius))) }
        return Outline.Generic(path)
    }
}
