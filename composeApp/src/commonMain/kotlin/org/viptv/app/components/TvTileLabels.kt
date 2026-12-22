package org.viptv.app.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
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
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalArrangement = Arrangement.spacedBy(lineGap),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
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
    }
}
