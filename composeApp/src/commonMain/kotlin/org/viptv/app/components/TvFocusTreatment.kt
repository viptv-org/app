package org.viptv.app.components

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.RippleConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.viptv.app.theme.Palette

internal fun tvControlAlpha(enabled: Boolean, focused: Boolean): Float = when { enabled -> 1f; focused -> .6f; else -> .38f }

internal fun Modifier.tvFocusOutline(focused: Boolean, radius: Dp, scale: Float = 1f,
    width: Dp = 4.dp, darkGap: Dp = 0.dp, alpha: Float = 1f): Modifier = if (!focused) this else drawWithContent {
    drawContent()
    val w = width.toPx() * scale
    val g = darkGap.toPx() * scale
    val r = radius.toPx()
    if (g > 0f) {
        drawRoundRect(Color.Black.copy(alpha = .65f * alpha), Offset(-g / 2f, -g / 2f),
            Size(size.width + g, size.height + g), CornerRadius(r + g / 2f), style = Stroke(g))
    }
    // The ring is drawn outside the control's own bounds, so focus never re-measures the layout.
    drawRoundRect(Color.White.copy(alpha = alpha), Offset(-g - w / 2f, -g - w / 2f),
        Size(size.width + 2 * g + w, size.height + 2 * g + w), CornerRadius(r + g + w / 2f), style = Stroke(w))
}

internal val FocusLiftScale = 1.03f
private val FocusLiftMaxScaledWidth = 640.dp

internal fun Modifier.focusLift(focused: Boolean, radius: Dp): Modifier = if (!focused) this else this then FocusLiftElement(radius)

private data class FocusLiftElement(val radius: Dp) : ModifierNodeElement<FocusLiftNode>() {
    override fun create() = FocusLiftNode(radius)
    override fun update(node: FocusLiftNode) { node.radius = radius }
    override fun InspectorInfo.inspectableProperties() {
        name = "focusLift"
        properties["radius"] = radius
    }
}

private class FocusLiftNode(var radius: Dp) : Modifier.Node(), LayoutModifierNode {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        val grow = if (placeable.width > FocusLiftMaxScaledWidth.toPx()) 1f else FocusLiftScale
        return layout(placeable.width, placeable.height) {
            val pivot = coordinates?.liftPivot(grow) ?: .5f
            placeable.placeWithLayer(0, 0) {
                scaleX = grow
                scaleY = grow
                transformOrigin = TransformOrigin(pivot, .5f)
                shadowElevation = 18.dp.toPx()
                shape = RoundedCornerShape(radius)
                clip = false
            }
        }
    }
}

// A row's last card ends at the screen edge, where no container can make room: it grows inward instead.
private fun LayoutCoordinates.liftPivot(grow: Float): Float {
    val spread = size.width * (grow - 1f)
    if (spread <= 0f) return .5f
    val left = positionInRoot().x
    val right = findRootCoordinates().size.width - left - size.width
    return .5f.coerceAtLeast(1f - right / spread).coerceAtMost(left / spread).coerceIn(0f, 1f)
}

// Material's ripple would paint a second, differently shaped focus layer under this treatment.
private val OwnFocusRipple = RippleConfiguration(rippleAlpha = RippleAlpha(
    draggedAlpha = .16f, focusedAlpha = 0f, hoveredAlpha = .08f, pressedAlpha = .1f))

@Composable
internal fun OwnFocusTreatment(content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalRippleConfiguration provides OwnFocusRipple, content = content)

internal fun tvRingReach(scale: Float): Dp = 8.dp * scale

// Scroll containers clip the outside ring, so the container grows instead and the content takes the same padding.
internal fun Modifier.tvRingRoom(room: Dp, horizontal: Boolean = true, vertical: Boolean = true): Modifier =
    layout { measurable, constraints ->
        val x = if (horizontal) room.roundToPx() else 0
        val y = if (vertical) room.roundToPx() else 0
        val placeable = measurable.measure(constraints.offset(2 * x, 2 * y))
        layout((placeable.width - 2 * x).coerceIn(constraints.minWidth, constraints.maxWidth),
            (placeable.height - 2 * y).coerceIn(constraints.minHeight, constraints.maxHeight)) { placeable.place(-x, -y) }
    }

// Card focus is an inset ring: the board never grows a card on focus.
internal fun Modifier.tvCardFocusOutline(focused: Boolean, radius: Dp, scale: Float = 1f,
    width: Dp = 3.dp): Modifier = if (!focused) this else drawWithContent {
    drawContent()
    val w = width.toPx() * scale
    drawRoundRect(Color.White, Offset(w / 2f, w / 2f),
        Size((size.width - w).coerceAtLeast(0f), (size.height - w).coerceAtLeast(0f)),
        CornerRadius((radius.toPx() - w / 2f).coerceAtLeast(0f)), style = Stroke(w))
}

// Drawn strictly inside the control's bounds so scroll containers, clipped bars, and menus never slice the ring off.
internal fun Modifier.insetFocusOutline(focused: Boolean, radius: Dp, width: Dp = 2.dp,
    darkGap: Dp = 0.dp, keyboardOnly: Boolean = true): Modifier =
    if (!focused) this else this then InsetFocusOutlineElement(radius, width, darkGap, keyboardOnly)

private data class InsetFocusOutlineElement(
    val radius: Dp,
    val width: Dp,
    val darkGap: Dp,
    val keyboardOnly: Boolean,
) : ModifierNodeElement<InsetFocusOutlineNode>() {
    override fun create() = InsetFocusOutlineNode(radius, width, darkGap, keyboardOnly)
    override fun update(node: InsetFocusOutlineNode) {
        node.radius = radius
        node.width = width
        node.darkGap = darkGap
        node.keyboardOnly = keyboardOnly
        node.invalidateDraw()
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "insetFocusOutline"
        properties["radius"] = radius
        properties["width"] = width
        properties["darkGap"] = darkGap
        properties["keyboardOnly"] = keyboardOnly
    }
}

private class InsetFocusOutlineNode(
    var radius: Dp,
    var width: Dp,
    var darkGap: Dp,
    var keyboardOnly: Boolean,
) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    override fun ContentDrawScope.draw() {
        drawContent()
        if (keyboardOnly && !currentValueOf(LocalKeyboardFocusVisible).drawn) return
        val w = width.toPx()
        val g = darkGap.toPx()
        val r = radius.toPx()
        if (g > 0f) {
            val innerOffset = w + g / 2f
            val innerW = (size.width - 2f * innerOffset).coerceAtLeast(0f)
            val innerH = (size.height - 2f * innerOffset).coerceAtLeast(0f)
            drawRoundRect(Color.Black.copy(alpha = .72f), Offset(innerOffset, innerOffset),
                Size(innerW, innerH), CornerRadius((r - innerOffset).coerceAtLeast(0f)), style = Stroke(g))
        }
        drawRoundRect(Color.White, Offset(w / 2f, w / 2f),
            Size((size.width - w).coerceAtLeast(0f), (size.height - w).coerceAtLeast(0f)),
            CornerRadius((r - w / 2f).coerceAtLeast(0f)), style = Stroke(w))
    }
}

@Composable
internal fun TvFocusSurface(focused: Boolean, radius: Dp, scale: Float, modifier: Modifier = Modifier,
    unfocused: Color = Palette.text.copy(alpha = .06f), content: @Composable () -> Unit) {
    Box(modifier
        .tvFocusOutline(focused, radius, scale)
        .background(if (focused) Palette.text else unfocused, androidx.compose.foundation.shape.RoundedCornerShape(radius))) {
        content()
    }
}
