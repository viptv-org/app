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

internal class TvActionSpec(
    val key: String,
    val label: String,
    val icon: ImageVector?,
    val primary: Boolean,
    val requester: FocusRequester? = null,
    val width: Dp? = null,
    val activate: () -> Unit,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TvActionRow(
    actions: List<TvActionSpec>,
    scale: Float,
    actionTop: Dp,
    actionGap: Dp,
    actionHeight: Dp,
    actionText: TextUnit,
    actionLine: TextUnit,
    actionIcon: Dp,
    actionIconGap: Dp,
    actionPadding: Dp,
    actionShadow: Dp?,
    actionLift: Dp,
    corner: Dp,
) {
    val bounds = remember { mutableStateMapOf<String, Rect>() }
    val shape = remember(bounds.values.toList(), corner) { TvActionShadowShape(bounds.values.toList(), corner) }
    Box(Modifier.padding(top = actionTop)) {
        FlowRow(
            Modifier.wrapContentWidth().then(actionShadow?.let { radius ->
                Modifier.dropShadow(shape, Shadow(radius = radius, color = Color.Black.copy(alpha = .45f), offset = DpOffset(0.dp, actionLift)))
            } ?: Modifier),
            horizontalArrangement = Arrangement.spacedBy(actionGap, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(actionGap),
        ) {
            actions.forEach { action ->
                Box(Modifier.onGloballyPositioned { coordinates ->
                    val next = coordinates.boundsInParent()
                    if (bounds[action.key] != next) bounds[action.key] = next
                }) {
                    TvActionButton(action, scale, actionHeight, actionText, actionLine, actionIcon, actionIconGap, actionPadding, corner)
                }
            }
        }
    }
}

@Composable
private fun TvActionButton(
    action: TvActionSpec,
    scale: Float,
    actionHeight: Dp,
    actionText: TextUnit,
    actionLine: TextUnit,
    actionIcon: Dp,
    actionIconGap: Dp,
    actionPadding: Dp,
    corner: Dp,
) {
    val size = Modifier.heightIn(min = actionHeight).then(action.width?.let { Modifier.widthIn(min = it) } ?: Modifier)
    val padding = PaddingValues(horizontal = actionPadding)
    val ink: @Composable (Color) -> Unit = { color ->
        action.icon?.let { icon ->
            Icon(icon, null, Modifier.size(actionIcon), tint = color)
            Spacer(Modifier.width(actionIconGap))
        }
        ButtonLabel(action.label, color, actionText, lineHeight = actionLine, maxLines = 1)
    }
    if (action.primary) {
        TvAction(size, scale, primary = true, requester = action.requester, activate = action.activate,
            contentPadding = padding, cornerRadius = corner, content = { color -> ink(color) })
    } else {
        TvGlassAction(size, scale, requester = action.requester, activate = action.activate,
            contentPadding = padding, background = Color.White.copy(alpha = .16f), cornerRadius = corner) { color -> ink(color) }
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
