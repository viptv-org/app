package org.viptv.app.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.viptv.app.theme.Palette

internal val TvActionPadding = 28.dp
private val TvActionLinePadding = 10.dp

@Composable
internal fun TvAction(modifier: Modifier, scale: Float, primary: Boolean = false, round: Boolean = false,
    requester: FocusRequester? = null, activate: () -> Unit, contentPadding: PaddingValues = PaddingValues(horizontal = if (round) 0.dp else TvActionPadding * scale),
    enabled: Boolean = true, background: Color = Palette.text.copy(alpha = 0.16f),
    cornerRadius: Dp = 12.dp * scale,
    // Pins Left, e.g. to the settings sidebar so it reopens on the selected row.
    left: FocusRequester? = null,
    // A press that starts work disables the control; staying focusable keeps the D-pad from falling to an unrelated row.
    keepFocus: Boolean = false,
    // A non-null selected exposes the control as a selectable Tab with a selected state, e.g. calendar day chips.
    selected: Boolean? = null,
    onFocusedChanged: ((Boolean) -> Unit)? = null,
    checked: Boolean? = null, restingInk: Color = Palette.text, keyPressed: Boolean = false,
    arrangement: Arrangement.Horizontal = Arrangement.Center, content: @Composable RowScope.(Color) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    // Register with an enclosing TvFocusColumn so Up/Down clamp at the page edges instead of falling into the settings sidebar.
    val fallback = remember { FocusRequester() }
    val target = requester ?: fallback
    val column = org.viptv.app.components.rememberTvColumnItem(target)
    val interactions = remember { MutableInteractionSource() }
    val pointerPressed by interactions.collectIsPressedAsState()
    val pressed = pointerPressed || keyPressed
    val shape = if (round) CircleShape else RoundedCornerShape(cornerRadius)
    val shown = tvControlAlpha(enabled, focused)
    val fill by animateColorAsState(when { enabled && pressed -> Palette.body; focused -> Palette.text; else -> background }, tween(150), label = "TV action fill")
    val ink by animateColorAsState(if (focused || enabled && pressed) Palette.background else restingInk, tween(150), label = "TV action content")
    val click = when {
        checked != null -> Modifier.pointerToggleable(checked, interactions, null, enabled || keepFocus, Role.Switch, shape) { if (enabled) activate() }
        selected != null -> Modifier.pointerSelectable(selected, interactions, null, enabled || keepFocus, Role.Tab, shape) { if (enabled) activate() }
        else -> Modifier.pointerClickable(enabled = enabled || keepFocus, interactionSource = interactions, indication = null, onClick = { if (enabled) activate() }, shape = shape)
    }
    Row(modifier.then(column.position).focusRequester(target)
        .focusProperties {
            left?.let { this.left = it }
            column.constrain(this)
        }
        .onFocusLook { if (focused != it) { focused = it; onFocusedChanged?.invoke(it) } }
        .graphicsLayer { alpha = shown; this.shape = shape; shadowElevation = if (enabled && focused) 24.dp.toPx() * scale else 0f }
        .clip(shape).background(fill)
        .then(click)
        .then(if (keepFocus && !enabled) Modifier.semantics { disabled() } else Modifier)
        .padding(contentPadding.clearOfTheEdge(if (round) 0.dp else TvActionLinePadding * scale)),
        horizontalArrangement = arrangement, verticalAlignment = Alignment.CenterVertically) {
        ProvideTvSurface(focused, enabled) { content(ink) }
    }
}

@Composable
private fun PaddingValues.clearOfTheEdge(line: Dp): PaddingValues {
    val direction = LocalLayoutDirection.current
    return PaddingValues(calculateStartPadding(direction), maxOf(calculateTopPadding(), line),
        calculateEndPadding(direction), maxOf(calculateBottomPadding(), line))
}
