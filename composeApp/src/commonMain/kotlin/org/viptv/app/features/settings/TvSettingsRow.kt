package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.animation.core.tween
import com.composeunstyled.UnstyledSwitch
import com.composeunstyled.Track
import com.composeunstyled.Thumb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.ProvideTvSurface
import org.viptv.app.components.TvRetryAction
import org.viptv.app.components.onFocusLook
import org.viptv.app.components.rememberTvColumnItem
import org.viptv.app.components.tvSurfaceInk
import org.viptv.app.components.MutationSpinner
import org.viptv.app.state.MutationTarget
import org.viptv.app.theme.Palette
import org.viptv.app.components.readsInFull
import org.viptv.app.components.revealedOnFailure
import org.viptv.app.components.pointerClickable

internal val TvSettingsRowFill = Color(0xFF191919)

private fun rowShape(scale: Float) = RoundedCornerShape(14.dp * scale)

private fun rowPadding(scale: Float) = PaddingValues(horizontal = 28.dp * scale, vertical = 10.dp * scale)

@Composable
internal fun TvSettingsRow(label: String, subtitle: String? = null, scale: Float, value: String? = null,
    checked: Boolean? = null, requester: FocusRequester? = null, left: FocusRequester? = null,
    leading: ImageVector? = null, rowHeight: Int = 96, labelColor: Color? = null, pending: Boolean = false, enabled: Boolean = true, activate: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val fallback = remember { FocusRequester() }
    val target = requester ?: fallback
    // Without the clamp the geometric search jumps from the last row to the sidebar's last item.
    val column = rememberTvColumnItem(target)
    ProvideTvSurface(focused) {
    val surface = tvSurfaceInk()
    val color = surface.ink
    val labelInk = labelColor?.let { if (focused) surface.danger else it } ?: color
    Box(Modifier.fillMaxWidth().heightIn(min = rowHeight.dp * scale).then(column.position).focusRequester(target)
        .focusProperties {
            if (left != null) this.left = left
            column.constrain(this)
        }.onFocusLook { focused = it }
        .semantics { if (checked != null) { role = Role.Switch; toggleableState = if (checked) ToggleableState.On else ToggleableState.Off } }
        .graphicsLayer {
            this.shape = rowShape(scale)
            shadowElevation = if (focused) 24.dp.toPx() * scale else 0f
            clip = false
        }
        .background(if (focused) Palette.text else TvSettingsRowFill, rowShape(scale))
        .pointerClickable(enabled = enabled, interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = { if (!pending) activate() }, shape = rowShape(scale))
        .padding(rowPadding(scale)), contentAlignment = Alignment.CenterStart) {
        TvSettingsRowContent(label, subtitle, scale, labelInk, leading) {
            when {
                pending -> MutationSpinner(28.dp, scale = scale, strokeWidth = 3.dp, color = color)
                checked != null -> TvSettingsSwitch(checked, scale)
                value != null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp * scale)) {
                    Text(value, Modifier.weight(1f, fill = false).readsInFull(focused), color = surface.secondary,
                        fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(Lucide.ChevronRight, null, Modifier.size(24.dp * scale), if (focused) surface.ink else surface.secondary)
                }
            }
        }
    }
    }
}

/** A row that saves to the server: it keeps the remote while the write runs, and why it failed stands under it. */
@Composable
internal fun TvSettingsWriteRow(target: MutationTarget, label: String, subtitle: String? = null, scale: Float, value: String? = null,
    checked: Boolean? = null, requester: FocusRequester? = null, left: FocusRequester? = null, leading: ImageVector? = null,
    rowHeight: Int = 96, failsInDialog: Boolean = false, activate: () -> Unit) {
    val mutations = LocalPendingMutation.current
    val fallback = remember { FocusRequester() }
    val row = requester ?: fallback
    Column(Modifier.revealedOnFailure(target), verticalArrangement = Arrangement.spacedBy(8.dp * scale)) {
        TvSettingsRow(label, subtitle, scale, value, checked, row, left, leading, rowHeight = rowHeight, pending = mutations.isPending(target), activate = activate)
        if (!failsInDialog) {
            MutationFailure(target, Modifier.padding(horizontal = 28.dp * scale), scale = scale * 1.7f, retry = false)
            TvRetryAction(target, scale, Modifier.fillMaxWidth(), left = left) { row.requestFocus(); mutations.retry(target) }
        }
    }
}

@Composable
internal fun TvSettingsActionsRow(label: String, subtitle: String?, scale: Float, rowHeight: Int = 96, actions: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = rowHeight.dp * scale).background(TvSettingsRowFill, rowShape(scale)).padding(rowPadding(scale)),
        contentAlignment = Alignment.CenterStart) {
        TvSettingsRowContent(label, subtitle, scale, tvSurfaceInk().ink, lineGap = 14.dp * scale, trailing = actions)
    }
}

@Composable
private fun TvSettingsRowContent(label: String, subtitle: String?, scale: Float, ink: Color, leading: ImageVector? = null,
    lineGap: Dp = 6.dp * scale, trailing: @Composable () -> Unit) {
    // The value drops under the label instead of squeezing it below one word at a larger font scale.
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(lineGap), itemVerticalAlignment = Alignment.CenterVertically) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            leading?.let { Icon(it, null, Modifier.size(28.dp * scale), ink); Spacer(Modifier.width(24.dp * scale)) }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp * scale)) {
                Text(label, color = ink, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.SemiBold)
                subtitle?.let { Text(it, color = tvSurfaceInk().secondary,
                    fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp, fontWeight = FontWeight.Medium) }
            }
        }
        trailing()
    }
}

@Composable
internal fun TvSettingsSwitch(checked: Boolean, scale: Float) {
    val surface = tvSurfaceInk()
    UnstyledSwitch(checked, onCheckedChange = null) {
        Track(Modifier.size(68.dp * scale, 38.dp * scale).background(if (checked) surface.accent else surface.offTrack, CircleShape)
            .padding(4.dp * scale)) {
            Thumb(Modifier.size(30.dp * scale).background(if (checked) surface.onInk else Palette.text, CircleShape), animationSpec = tween(120))
        }
    }
}
