package org.viptv.app.components

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp

internal data class TvTileLabel(
    val text: String,
    val color: Color,
    val fontSize: TextUnit,
    val lineHeight: TextUnit = TextUnit.Unspecified,
    val fontWeight: FontWeight = FontWeight.Normal,
    val modifier: Modifier = Modifier,
)

@Composable
internal fun TvTileLabelRow(
    labels: List<TvTileLabel>,
    scale: Float,
    modifier: Modifier = Modifier,
    gap: Dp = 8.dp * scale,
    lineGap: Dp = 2.dp * scale,
) {
    val density = LocalDensity.current
    val gapPx = with(density) { gap.roundToPx() }
    val lineGapPx = with(density) { lineGap.roundToPx() }
    Layout(
        content = {
            labels.forEach { label ->
                Text(
                    label.text,
                    modifier = label.modifier,
                    color = label.color,
                    fontSize = label.fontSize,
                    lineHeight = label.lineHeight,
                    fontWeight = label.fontWeight,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        modifier = modifier,
        measurePolicy = remember(gapPx, lineGapPx) { TvTileLabelRowPolicy(gapPx, lineGapPx) },
    )
}

private class TvTileLabelRowPolicy(private val gap: Int, private val lineGap: Int) : MeasurePolicy {
    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val positions = ArrayList<IntOffset>(placeables.size)
        var x = 0
        var y = 0
        var lineHeight = 0
        var lineWidth = 0
        for (placeable in placeables) {
            if (x > 0 && x + gap + placeable.width > constraints.maxWidth) {
                y += lineHeight + lineGap
                x = 0
                lineHeight = 0
            }
            if (x > 0) x += gap
            positions += IntOffset(x, y)
            x += placeable.width
            lineWidth = maxOf(lineWidth, x)
            lineHeight = maxOf(lineHeight, placeable.height)
        }
        return layout(constraints.constrainWidth(lineWidth), constraints.constrainHeight(y + lineHeight)) {
            placeables.forEachIndexed { index, placeable -> placeable.place(positions[index]) }
        }
    }

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
        intrinsicHeight(measurables, width)

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
        intrinsicHeight(measurables, width)

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
        measurables.maxOfOrNull { it.minIntrinsicWidth(height) } ?: 0

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
        measurables.sumOf { it.maxIntrinsicWidth(height) } + gap * (measurables.size - 1).coerceAtLeast(0)

    private fun IntrinsicMeasureScope.intrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int {
        var x = 0
        var y = 0
        var lineHeight = 0
        for (measurable in measurables) {
            val itemWidth = measurable.maxIntrinsicWidth(Constraints.Infinity)
            val itemHeight = measurable.maxIntrinsicHeight(width)
            if (x > 0 && x + gap + itemWidth > width) {
                y += lineHeight + lineGap
                x = 0
                lineHeight = 0
            }
            if (x > 0) x += gap
            x += itemWidth
            lineHeight = maxOf(lineHeight, itemHeight)
        }
        return y + lineHeight
    }
}
