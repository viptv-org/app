package org.viptv.app.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em

@Composable
internal fun CaptionText(text: String, backing: CaptionBacking, color: Color, fontSize: TextUnit, modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(horizontal = 6.dp, vertical = 2.dp), lineHeight: TextUnit = 1.25.em,
    fontWeight: FontWeight? = null) {
    val fill = LocalTextStyle.current.merge(TextStyle(color = color, fontSize = fontSize, lineHeight = lineHeight,
        fontWeight = fontWeight, textAlign = TextAlign.Center))
    val box = when (backing) {
        is CaptionBacking.Box -> Modifier.background(Color(backing.argb))
        CaptionBacking.Outline -> Modifier
    }
    Box(modifier.then(box).padding(padding), contentAlignment = Alignment.Center) {
        if (backing == CaptionBacking.Outline) {
            val width = with(LocalDensity.current) { fontSize.toPx() } * CAPTION_OUTLINE_EM * 2
            Text(text, Modifier.clearAndSetSemantics {}, style = fill.copy(color = Color.Black, drawStyle = Stroke(width, join = StrokeJoin.Round)))
        }
        Text(text, style = fill)
    }
}
