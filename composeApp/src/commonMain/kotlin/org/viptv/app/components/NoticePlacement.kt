package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.offset
import kotlin.math.ceil

internal class BannerEdge {
    private var page: LayoutCoordinates? = null
    var bottom by mutableIntStateOf(0)
        private set

    fun pagePlaced(coordinates: LayoutCoordinates) { page = coordinates }

    fun bannerPlaced(coordinates: LayoutCoordinates) {
        val shown = page?.takeIf { it.isAttached } ?: return
        bottom = ceil(shown.localPositionOf(coordinates, Offset(0f, coordinates.size.height.toFloat())).y).toInt()
    }

    fun bannerLeft() { bottom = 0 }
}

@Composable
internal fun Modifier.marksBanner(edge: BannerEdge): Modifier {
    DisposableEffect(edge) { onDispose { edge.bannerLeft() } }
    return onPlaced(edge::bannerPlaced)
}

internal fun Modifier.noticePlace(banner: BannerEdge, gap: Dp, floor: Dp, ownTop: Density.(page: Int, notice: Int) -> Int): Modifier =
    layout { measurable, constraints ->
        fun highest() = if (banner.bottom > 0) banner.bottom + gap.roundToPx() else 0
        val page = constraints.maxHeight
        val notice = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0,
            maxHeight = (page - floor.roundToPx() - highest()).coerceAtLeast(0)))
        layout(constraints.maxWidth, page) {
            notice.place((constraints.maxWidth - notice.width) / 2, maxOf(ownTop(page, notice.height), highest()))
        }
    }

internal fun Modifier.yieldingPadding(most: Dp, least: Dp): Modifier = layout { measurable, constraints ->
    val content = measurable.measure(constraints.copy(minHeight = 0).offset(vertical = -2 * least.roundToPx()))
    val padding = if (constraints.hasBoundedHeight) ((constraints.maxHeight - content.height) / 2).coerceIn(least.roundToPx(), most.roundToPx())
        else most.roundToPx()
    layout(content.width, content.height + 2 * padding) { content.place(0, padding) }
}
