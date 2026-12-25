package org.viptv.app.components

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.ParentDataModifier
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

private const val PAGE_MARGIN = 96
private const val BLOCK_GAP = 16
private const val PAGE_END = 36

internal object TvPlacedPageScope {
    fun Modifier.at(y: Int, x: Int = PAGE_MARGIN): Modifier = then(PlacedBlock(y, x, Alignment.Start))
    fun Modifier.centredAt(y: Int): Modifier = then(PlacedBlock(y, 0, Alignment.CenterHorizontally))
    fun Modifier.endAt(y: Int): Modifier = then(PlacedBlock(y, PAGE_MARGIN, Alignment.End))
}

private data class PlacedBlock(val y: Int, val inset: Int, val side: Alignment.Horizontal) : ParentDataModifier {
    override fun Density.modifyParentData(parentData: Any?): Any = this@PlacedBlock
}

private val Measurable.block get() = parentData as PlacedBlock

// Positions are the 1920 x 1080 board's; a block that grows pushes everything below it down.
@Composable
internal fun TvPlacedPage(scale: Float, modifier: Modifier = Modifier, content: @Composable TvPlacedPageScope.() -> Unit) {
    TvScrollColumn(scale, modifier.fillMaxSize()) {
        Layout({ TvPlacedPageScope.content() }) { measurables, limits ->
            fun px(board: Int) = (board.dp * scale).roundToPx()
            val width = limits.maxWidth
            val blocks = measurables.map { it.block }
            val placeables = measurables.map { it.measure(Constraints(maxWidth = (width - px(it.block.inset)).coerceAtLeast(0))) }
            val left = placeables.mapIndexed { index, placeable ->
                when (blocks[index].side) {
                    Alignment.Start -> px(blocks[index].inset)
                    Alignment.End -> width - px(blocks[index].inset) - placeable.width
                    else -> (width - placeable.width) / 2
                }
            }
            val top = IntArray(blocks.size)
            fun end(index: Int) = top[index] + placeables[index].height
            fun share(one: Int, other: Int) = left[one] < left[other] + placeables[other].width && left[other] < left[one] + placeables[one].width
            val settled = mutableListOf<Int>()
            var pushed = 0
            blocks.indices.groupBy { blocks[it].y }.entries.sortedBy { it.key }.forEach { (y, row) ->
                val free = settled.filter { above -> row.any { share(above, it) } }.maxOfOrNull { end(it) + px(BLOCK_GAP) } ?: 0
                pushed = maxOf(pushed, free - px(y))
                row.forEach { top[it] = px(y) + pushed }
                settled += row
            }
            val height = (blocks.indices.maxOfOrNull(::end) ?: 0) + px(PAGE_END)
            layout(width, height) { placeables.forEachIndexed { index, placeable -> placeable.place(left[index], top[index]) } }
        }
    }
}
