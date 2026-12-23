package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.offset
import kotlin.math.ceil

internal class BannerEdge {
    private var page: LayoutCoordinates? = null
    private val notices = mutableSetOf<NoticePlaceNode>()

    // Not snapshot state: a write during placement would reach the notice one frame late.
    var bottom = 0
        private set(value) {
            if (field == value) return
            field = value
            notices.forEach { it.invalidateMeasurement() }
        }

    fun pagePlaced(coordinates: LayoutCoordinates) { page = coordinates }

    fun bannerPlaced(coordinates: LayoutCoordinates) {
        val shown = page?.takeIf { it.isAttached } ?: return
        bottom = ceil(shown.localPositionOf(coordinates, Offset(0f, coordinates.size.height.toFloat())).y).toInt()
    }

    fun bannerLeft() { bottom = 0 }

    fun follow(notice: NoticePlaceNode) { notices += notice }
    fun unfollow(notice: NoticePlaceNode) { notices -= notice }
}

@Composable
internal fun Modifier.marksBanner(edge: BannerEdge): Modifier {
    DisposableEffect(edge) { onDispose { edge.bannerLeft() } }
    return onPlaced(edge::bannerPlaced)
}

internal fun Modifier.noticePlace(banner: BannerEdge, gap: Dp, floor: Dp, ownTop: Density.(page: Int, notice: Int) -> Int): Modifier =
    this then NoticePlaceElement(banner, gap, floor, ownTop)

private data class NoticePlaceElement(val banner: BannerEdge, val gap: Dp, val floor: Dp,
    val ownTop: Density.(Int, Int) -> Int) : ModifierNodeElement<NoticePlaceNode>() {
    override fun create() = NoticePlaceNode(banner, gap, floor, ownTop)
    override fun update(node: NoticePlaceNode) = node.update(banner, gap, floor, ownTop)
}

internal class NoticePlaceNode(private var banner: BannerEdge, private var gap: Dp, private var floor: Dp,
    private var ownTop: Density.(Int, Int) -> Int) : Modifier.Node(), LayoutModifierNode {
    override fun onAttach() = banner.follow(this)
    override fun onDetach() = banner.unfollow(this)

    fun update(banner: BannerEdge, gap: Dp, floor: Dp, ownTop: Density.(Int, Int) -> Int) {
        this.banner.unfollow(this)
        this.banner = banner
        banner.follow(this)
        this.gap = gap
        this.floor = floor
        this.ownTop = ownTop
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val highest = if (banner.bottom > 0) banner.bottom + gap.roundToPx() else 0
        val page = constraints.maxHeight
        val notice = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0,
            maxHeight = (page - floor.roundToPx() - highest).coerceAtLeast(0)))
        val top = maxOf(ownTop(page, notice.height), highest)
        return layout(constraints.maxWidth, page) { notice.place((constraints.maxWidth - notice.width) / 2, top) }
    }
}

internal fun Modifier.yieldingPadding(most: Dp, least: Dp): Modifier = layout { measurable, constraints ->
    val content = measurable.measure(constraints.copy(minHeight = 0).offset(vertical = -2 * least.roundToPx()))
    val padding = if (constraints.hasBoundedHeight) ((constraints.maxHeight - content.height) / 2).coerceIn(least.roundToPx(), most.roundToPx())
        else most.roundToPx()
    layout(content.width, content.height + 2 * padding) { content.place(0, padding) }
}
