package org.viptv.app.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.theme.LocalShowRatings
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

internal fun Card.hasTvMediaMetadata(includeRating: Boolean, subtitleParts: List<String>? = null): Boolean =
    (subtitleParts ?: metadataParts(includeRating = includeRating)).isNotEmpty() || presentationBadges().isNotEmpty()

@Composable
internal fun TvMediaMetadata(card: Card, scale: Float, lineHeight: Float = 30f, subtitleParts: List<String>? = null,
    starColor: Color = Color.Unspecified) {
    val parts = subtitleParts ?: card.metadataParts(includeRating = LocalShowRatings.current)
    val badges = card.presentationBadges()
    if (parts.isEmpty() && badges.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp * scale), verticalArrangement = Arrangement.spacedBy(6.dp * scale)) {
        if (parts.isNotEmpty()) {
            val fixedLines = LocalTextStyle.current.copy(lineHeightStyle = LineHeightStyle(
                LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None, LineHeightStyle.Mode.Fixed))
            if (starColor != Color.Unspecified) {
                // Let long genres wrap without squeezing the rating into a column.
                val label = buildAnnotatedString {
                    parts.forEachIndexed { index, part ->
                        if (index > 0) withStyle(SpanStyle(color = Color(0xFF8F8D89))) { append("\u00a0·  ") }
                        if (part.startsWith("★")) {
                            withStyle(SpanStyle(color = starColor)) { append("★") }
                            append("\u00a0")
                            append(part.drop(1).trimStart())
                        } else append(part)
                    }
                }
                Text(label, fontSize = (24 * scale).sp, lineHeight = (lineHeight * scale).sp,
                    fontWeight = FontWeight.Medium, color = Palette.body, style = fixedLines)
            } else Row(horizontalArrangement = Arrangement.spacedBy(12.dp * scale), verticalAlignment = Alignment.CenterVertically) {
                parts.forEachIndexed { index, part ->
                    if (index > 0) Text("·", color = Color(0xFF8F8D89), fontSize = (24 * scale).sp, lineHeight = (lineHeight * scale).sp, style = fixedLines)
                    Text(part, fontSize = (24 * scale).sp, lineHeight = (lineHeight * scale).sp, fontWeight = FontWeight.Medium, color = Palette.body, style = fixedLines)
                }
            }
            if (badges.isNotEmpty()) Spacer(Modifier.width(6.dp * scale))
        }
        badges.forEach { badge -> Box(Modifier.heightIn(min = maxOf(30f, lineHeight).dp * scale), contentAlignment = Alignment.Center) {
            TvMediaBadge(badge, scale)
        } }
    }
}
