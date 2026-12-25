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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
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
internal fun CaptionText(text: String, look: CaptionLook, fontSize: TextUnit, modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(horizontal = 6.dp, vertical = 2.dp), lineHeight: TextUnit = 1.25.em,
    fontWeight: FontWeight? = null) {
    val size = with(LocalDensity.current) { fontSize.toPx() }
    val shadow = (size * CAPTION_SHADOW_EM).takeIf { look.edge == CaptionEdge.Shadow }
    val fill = LocalTextStyle.current.merge(TextStyle(color = Color(look.text), fontSize = fontSize, lineHeight = lineHeight,
        fontWeight = fontWeight, textAlign = TextAlign.Center, shadow = shadow?.let { Shadow(Color.Black, Offset(it, it), it) }))
    Box(modifier.then(look.box?.let { Modifier.background(Color(it)) } ?: Modifier).padding(padding), contentAlignment = Alignment.Center) {
        if (look.edge == CaptionEdge.Outline) {
            Text(text, Modifier.clearAndSetSemantics {},
                style = fill.copy(color = Color.Black, drawStyle = Stroke(size * CAPTION_OUTLINE_EM * 2, join = StrokeJoin.Round)))
        }
        Text(text, style = fill)
    }
}
