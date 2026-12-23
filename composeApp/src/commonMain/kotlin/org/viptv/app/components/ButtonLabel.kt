package org.viptv.app.components

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit

// Centring a label that fits on one line shifts it by part of a pixel.
@Composable
internal fun ButtonLabel(label: String, color: Color, fontSize: TextUnit, modifier: Modifier = Modifier, lineHeight: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight = FontWeight.Bold, maxLines: Int = Int.MAX_VALUE) {
    var wraps by remember(label) { mutableStateOf(false) }
    Text(label, modifier, color = color, fontSize = fontSize, lineHeight = lineHeight, fontWeight = fontWeight, maxLines = maxLines,
        overflow = TextOverflow.Ellipsis, textAlign = if (wraps) TextAlign.Center else null, onTextLayout = { wraps = it.lineCount > 1 })
}
