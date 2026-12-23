package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.round

internal val NoticeGutter = 16.dp
internal val NoticeMaxWidth = 560.dp
private val NoticeClear = 8.dp
private val NoticeLeastClear = 4.dp
private val NoticeLine = 24.dp

internal enum class DockEdge { Top, Bottom, Start }

// A notice keeps clear of every layer listed before its own.
internal enum class NoticeLayer { Bar, Updated, Update, Crash, Source, Cast, Toast }

internal data class Dock(val edge: DockEdge, val layer: NoticeLayer, val bounds: IntRect)

internal val LocalNoticeSpace = staticCompositionLocalOf<NoticeSpace?> { null }

@Composable
internal fun rememberNoticeSpace(): NoticeSpace = LocalNoticeSpace.current ?: remember { NoticeSpace() }

internal class NoticeSpace {
    private val docks = mutableMapOf<Modifier.Node, Dock>()
    private val notices = mutableSetOf<NoticePlaceNode>()

    // Not snapshot state: a write during placement would reach the notices one frame late.
    fun dock(node: Modifier.Node, edge: DockEdge, layer: NoticeLayer, bounds: IntRect) {
        val dock = Dock(edge, layer, bounds)
        if (docks.put(node, dock) != dock) moved(layer)
    }

    fun undock(node: Modifier.Node) { docks.remove(node)?.let { moved(it.layer) } }

    fun follow(notice: NoticePlaceNode) { notices += notice }
    fun unfollow(notice: NoticePlaceNode) { notices -= notice; undock(notice) }

    fun before(layer: NoticeLayer, origin: IntOffset): List<Dock> =
        docks.values.filter { it.layer < layer }.map { it.copy(bounds = it.bounds.translate(-origin)) }

    private fun moved(layer: NoticeLayer) = notices.forEach { if (it.layer > layer) it.invalidateMeasurement() }
}

internal fun Modifier.docks(space: NoticeSpace, edge: DockEdge, layer: NoticeLayer = NoticeLayer.Bar, fade: Dp = 0.dp): Modifier =
    this then DockElement(space, edge, layer, fade)

private data class DockElement(val space: NoticeSpace, val edge: DockEdge, val layer: NoticeLayer, val fade: Dp) :
    ModifierNodeElement<DockNode>() {
    override fun create() = DockNode(space, edge, layer, fade)
    override fun update(node: DockNode) = node.update(space, edge, layer, fade)
}

private class DockNode(private var space: NoticeSpace, private var edge: DockEdge, private var layer: NoticeLayer,
    private var fade: Dp) : Modifier.Node(), LayoutAwareModifierNode {
    private var placed: LayoutCoordinates? = null

    fun update(space: NoticeSpace, edge: DockEdge, layer: NoticeLayer, fade: Dp) {
        this.space.undock(this)
        this.space = space
        this.edge = edge
        this.layer = layer
        this.fade = fade
        placed?.takeIf { it.isAttached }?.let(::onPlaced)
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        placed = coordinates
        val bounds = IntRect(coordinates.positionInRoot().round(), coordinates.size)
        space.dock(this, edge, layer, bounds.copy(top = bounds.top + with(requireDensity()) { fade.roundToPx() }))
    }

    override fun onDetach() { placed = null; space.undock(this) }
}

// yields: the content is text that can shrink or be cut, so it never leaves the space it is given.
internal fun Modifier.noticePlace(space: NoticeSpace, layer: NoticeLayer, edge: DockEdge, margin: Dp, inset: Dp = 0.dp,
    clear: Dp = NoticeClear, maxWidth: Dp = NoticeMaxWidth, yields: Boolean = false): Modifier =
    this then NoticePlaceElement(space, layer, NoticePlace(edge, margin, inset, clear, maxWidth, yields))

internal data class NoticePlace(val edge: DockEdge, val margin: Dp, val inset: Dp, val clear: Dp, val maxWidth: Dp, val yields: Boolean)

private data class NoticePlaceElement(val space: NoticeSpace, val layer: NoticeLayer, val place: NoticePlace) :
    ModifierNodeElement<NoticePlaceNode>() {
    override fun create() = NoticePlaceNode(space, layer, place)
    override fun update(node: NoticePlaceNode) = node.update(space, layer, place)
}

private class Slot(val top: Int, val bottom: Int) { val room = (bottom - top).coerceAtLeast(0) }

internal class NoticePlaceNode(private var space: NoticeSpace, layer: NoticeLayer, private var place: NoticePlace) :
    Modifier.Node(), LayoutModifierNode, LayoutAwareModifierNode {
    var layer = layer
        private set
    private var origin = IntOffset.Zero
    private var bounds = IntRect.Zero

    override fun onAttach() = space.follow(this)
    override fun onDetach() = space.unfollow(this)

    fun update(space: NoticeSpace, layer: NoticeLayer, place: NoticePlace) {
        this.space.unfollow(this)
        this.space = space
        this.layer = layer
        this.place = place
        space.follow(this)
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        val at = coordinates.positionInRoot().round()
        if (at != origin) {
            origin = at
            invalidateMeasurement()
        }
        space.dock(this, place.edge, layer, bounds.translate(origin))
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val (sides, docks) = space.before(layer, origin).partition { it.edge == DockEdge.Start }
        val above = docks.filter { it.edge == DockEdge.Top }
        val below = docks.filter { it.edge == DockEdge.Bottom }
        val start = sides.maxOfOrNull { it.bounds.right + NoticeGutter.roundToPx() }?.coerceAtLeast(0) ?: 0
        val clear = place.clear.roundToPx()
        val least = minOf(clear, NoticeLeastClear.roundToPx())
        val page = Slot(0, constraints.maxHeight - place.inset.roundToPx())
        val between = Slot(above.maxOfOrNull { it.bounds.bottom + least } ?: page.top,
            minOf(page.bottom, below.minOfOrNull { it.bounds.top - least } ?: page.bottom))
        val free = listOf(between) + page.without(docks, least)
        val width = minOf(place.maxWidth.roundToPx(), constraints.maxWidth - start).coerceAtLeast(0)

        val slot: Slot
        val notice = if (place.yields) {
            val whole = measurable.minIntrinsicHeight(width)
            slot = free.firstOrNull { it.room >= whole } ?: free.maxBy { it.room }.takeIf { it.room >= NoticeLine.roundToPx() }
                ?: page.without(docks.filter { it.layer != NoticeLayer.Bar }, least).maxBy { it.room }
            measurable.measure(Constraints(maxWidth = width, maxHeight = slot.room))
        } else {
            val card = measurable.measure(Constraints(maxWidth = width, maxHeight = page.room))
            slot = (free + Slot(page.top, between.bottom)).firstOrNull { it.room >= card.height } ?: page
            card
        }

        val own = if (place.edge == DockEdge.Bottom)
            minOf(page.bottom - place.margin.roundToPx(), below.minOfOrNull { it.bounds.top - clear } ?: page.bottom) - notice.height
        else maxOf(place.margin.roundToPx(), above.maxOfOrNull { it.bounds.bottom + clear } ?: 0)
        val top = own.coerceAtMost(slot.bottom - notice.height).coerceAtLeast(slot.top)
        val left = ((constraints.maxWidth - notice.width) / 2).coerceAtLeast(start)
        // onPlaced runs before the placement block, so the bounds have to be known by then.
        bounds = IntRect(IntOffset(left, top), IntSize(notice.width, notice.height))
        return layout(constraints.maxWidth, constraints.maxHeight) { notice.place(left, top) }
    }

    private fun Slot.without(docks: List<Dock>, clear: Int): List<Slot> {
        var from = top
        return docks.map { it.bounds }.sortedBy { it.top }.map { taken ->
            Slot(from, minOf(bottom, taken.top - clear)).also { from = maxOf(from, taken.bottom + clear) }
        } + Slot(from, bottom)
    }
}

internal fun Modifier.yieldingPadding(most: Dp, least: Dp): Modifier = this then YieldingPaddingElement(most, least)

private data class YieldingPaddingElement(val most: Dp, val least: Dp) : ModifierNodeElement<YieldingPaddingNode>() {
    override fun create() = YieldingPaddingNode(most, least)
    override fun update(node: YieldingPaddingNode) { node.most = most; node.least = least }
}

private class YieldingPaddingNode(var most: Dp, var least: Dp) : Modifier.Node(), LayoutModifierNode {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val content = measurable.measure(constraints.copy(minHeight = 0).offset(vertical = -2 * least.roundToPx()))
        val padding = if (constraints.hasBoundedHeight) ((constraints.maxHeight - content.height) / 2).coerceIn(least.roundToPx(), most.roundToPx())
            else most.roundToPx()
        return layout(content.width, content.height + 2 * padding) { content.place(0, padding) }
    }

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int) =
        measurable.minIntrinsicHeight(width) + 2 * least.roundToPx()

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int) =
        measurable.maxIntrinsicHeight(width) + 2 * most.roundToPx()
}
