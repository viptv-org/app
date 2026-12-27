package org.viptv.app.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import org.viptv.app.state.MutationTarget
import org.viptv.app.theme.Palette

internal const val PopoverMenuItemIconTag = "PopoverMenuItem.icon"

// Content that cannot report an intrinsic width (a lazy list) sizes to this.
internal val PopoverMenuWidth = 260.dp

internal val Hairline = Color.White.copy(alpha = .07f)

@Composable
internal fun PopoverMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    wash: Color? = null,
    paneTitle: String? = null,
    scale: Float = 1f,
    width: Dp? = null,
    television: Boolean = false,
    beside: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val motion = rememberEnterLeaveMotion(expanded,
        enter = motionSpec(tween(Motion.arrive, easing = Motion.standard)),
        leave = motionSpec(tween(Motion.leave, easing = Motion.exit)))
    if (!motion.presented) return
    val density = LocalDensity.current
    val metrics = MenuMetrics(television, scale)
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val maxHeight = if (windowHeight > 0) with(density) { windowHeight.toDp() } - 8.dp * scale else Dp.Unspecified
    val menuShape = RoundedCornerShape(metrics.menuRadius)
    val washBrush = wash?.let { with(density) { Brush.verticalGradient(listOf(it.copy(alpha = .24f), Color.Transparent), endY = (88 * scale).dp.toPx()) } }
    // A closing menu keeps drawing its exit but must not hold the keyboard: the control it opened from owns the next Back.
    InputPopup(onDismissRequest = onDismissRequest,
        popupPositionProvider = remember(density, beside, scale) { PopoverMenuPosition(density, beside, if (television) scale else 1f) },
        properties = PopupProperties(focusable = expanded)) {
        CompositionLocalProvider(LocalMenuMetrics provides metrics) {
        val menuFocus = LocalFocusManager.current
        Box(modifier.width(width?.times(scale) ?: metrics.width)
            .then(if (maxHeight == Dp.Unspecified) Modifier else Modifier.heightIn(max = maxHeight))
            .onPreviewKeyEvent { event ->
                if (!expanded || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionDown -> if (television) { menuFocus.moveFocus(FocusDirection.Down); true } else false
                    Key.DirectionUp -> if (television) { menuFocus.moveFocus(FocusDirection.Up); true } else false
                    Key.DirectionLeft, Key.DirectionRight -> television
                    else -> false
                }
            }
            .graphicsLayer {
                alpha = motion.progress
                val s = 0.98f + 0.02f * motion.progress
                scaleX = s; scaleY = s
                shape = menuShape
                shadowElevation = metrics.shadow.toPx()
            }
            .clip(menuShape)
            .background(Palette.surface)
            .then(if (washBrush == null) Modifier else Modifier.background(washBrush, menuShape))
            .border(metrics.hairline, Hairline, menuShape)
            .then(if (paneTitle == null) Modifier else Modifier.semantics { this.paneTitle = paneTitle })) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Column(Modifier.padding(vertical = metrics.ringRoom)) { content() }
            }
        }
        }
    }
}

private class PopoverMenuPosition(private val density: Density, private val beside: Boolean, private val scale: Float) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
        popupContentSize: IntSize): IntOffset {
        val offset = with(density) { (6.dp * scale).roundToPx() }
        val margin = with(density) { (4.dp * scale).roundToPx() }
        if (beside) {
            val x = if (layoutDirection == LayoutDirection.Ltr) anchorBounds.right + offset else anchorBounds.left - offset - popupContentSize.width
            val y = (anchorBounds.bottom - popupContentSize.height).coerceIn(margin, maxOf(margin, windowSize.height - margin - popupContentSize.height))
            return IntOffset(x.coerceIn(margin, maxOf(margin, windowSize.width - margin - popupContentSize.width)), y)
        }
        val toBottom = anchorBounds.bottom + offset
        val toTop = anchorBounds.top - offset - popupContentSize.height
        val y = (sequenceOf(toBottom, toTop).firstOrNull { it >= margin && it + popupContentSize.height <= windowSize.height - margin }
            ?: toBottom).coerceIn(margin, maxOf(margin, windowSize.height - margin - popupContentSize.height))
        val toLeading = anchorBounds.left
        val toTrailing = anchorBounds.right - popupContentSize.width
        val toDisplayLeading = windowSize.width - offset - popupContentSize.width
        val toDisplayTrailing = anchorBounds.left
        val horizontal = if (layoutDirection == LayoutDirection.Ltr)
            sequenceOf(toLeading, toTrailing, toDisplayLeading, toDisplayTrailing)
        else sequenceOf(toTrailing, toLeading, toDisplayTrailing, toDisplayLeading)
        val x = (horizontal.firstOrNull { it >= margin && it + popupContentSize.width <= windowSize.width - margin } ?: toLeading)
            .coerceIn(margin, maxOf(margin, windowSize.width - margin - popupContentSize.width))
        return IntOffset(x, y)
    }
}

@Composable
internal fun PopoverMenuItem(label: String, icon: ImageVector? = null,
    requester: FocusRequester? = null, enabled: Boolean = true, note: String? = null, onClick: () -> Unit) {
    val metrics = LocalMenuMetrics.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val hovered = interaction.pointerHovered()
    val focusVisible = isKeyboardFocusVisible()
    val active = enabled && (hovered || (focused && focusVisible) || pressed)
    val fill by animateColorAsState(if (active) Palette.raised else Color.Transparent, responseSpec(), label = "Popover row fill")
    val shape = RoundedCornerShape(metrics.rowRadius)
    Box(Modifier.padding(horizontal = metrics.outerPadding).fillMaxWidth().heightIn(min = metrics.rowMinHeight).pressScale(interaction, Motion.row)
        .then(if (metrics.television) Modifier.tvFocusOutline(focused && focusVisible, metrics.rowRadius, metrics.scale, darkGap = metrics.focusGap, width = metrics.focusRing) else Modifier)
        .clip(shape).background(fill)
        .then(if (requester == null || !enabled) Modifier else requester.requestFocusWhenPlaced())
        .pointerClickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick, shape = shape, hover = null)) {
        Row(Modifier.align(Alignment.CenterStart).padding(horizontal = metrics.rowPaddingH, vertical = metrics.rowPaddingV),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(metrics.iconGap)) {
            if (icon != null) Icon(icon, null, Modifier.size(metrics.iconSize).testTag(PopoverMenuItemIconTag),
                tint = when { !enabled -> Palette.tertiary; active -> Palette.text; else -> Palette.secondary })
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, color = if (enabled) Palette.text else Palette.text.copy(alpha = .4f), fontSize = metrics.textSize, lineHeight = metrics.lineHeight,
                    fontWeight = FontWeight.Medium)
                note?.let { Text(it, color = Palette.secondary, fontSize = 12.sp, lineHeight = 16.sp) }
            }
        }
        if (!metrics.television) FocusOutline(focused, metrics.rowRadius, 2.dp, Modifier.matchParentSize())
    }
}

@Composable
internal fun MenuFailure(target: MutationTarget, control: FocusRequester, modifier: Modifier = Modifier, metrics: MenuMetrics = LocalMenuMetrics.current) =
    MutationFailure(target, modifier.padding(start = metrics.rowPaddingH, end = metrics.rowPaddingH, top = metrics.failureTop, bottom = metrics.failureBottom),
        scale = if (metrics.television) metrics.scale * 1.7f else metrics.scale, control = control)

@Composable
internal fun PopoverMenuDivider() {
    val metrics = LocalMenuMetrics.current
    Box(Modifier.padding(horizontal = metrics.dividerHorizontal, vertical = metrics.dividerVertical).fillMaxWidth().height(metrics.hairline).background(Hairline))
}
