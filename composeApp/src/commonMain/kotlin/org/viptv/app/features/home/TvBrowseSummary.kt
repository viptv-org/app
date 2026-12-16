package org.viptv.app.features.home

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.floor
import androidx.compose.ui.unit.sp
import org.viptv.app.components.TvMediaMetadata
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

@Composable
internal fun TvBrowseSummary(card: Card, scale: Float, maxBottom: Dp) {
    val fontScale = LocalDensity.current.fontScale
    val synopsisLines = floor((maxBottom - 290.dp * scale) / (38.dp * scale * fontScale)).toInt().coerceIn(0, 3)
    Box(Modifier.fillMaxWidth().height(508.dp * scale)) {
        org.viptv.app.components.TitleLogo(card.logo, card.title, Modifier.offset(96.dp * scale, 96.dp * scale).size(1000.dp * scale, 120.dp * scale),
            contentAlignment = Alignment.BottomStart, logoAlignment = Alignment.BottomStart,
            logoModifier = Modifier.size(420.dp * scale, 120.dp * scale)) {
            Text(card.title, fontSize = (48 * scale).sp, lineHeight = (58 * scale).sp, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.offset(96.dp * scale, 240.dp * scale)) {
            TvMediaMetadata(card, scale)
        }
        card.description?.ifBlank { null }?.takeIf { synopsisLines > 0 }?.let { Text(it, Modifier.offset(96.dp * scale, 290.dp * scale).width(700.dp * scale), color = Palette.body,
            fontSize = (26 * scale).sp, lineHeight = (38 * scale).sp, maxLines = synopsisLines, overflow = TextOverflow.Ellipsis) }
    }
}
