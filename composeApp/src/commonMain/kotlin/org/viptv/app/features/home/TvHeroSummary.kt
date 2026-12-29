package org.viptv.app.features.home

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.TitleLogo
import org.viptv.app.components.TvHeroTitleScaleCap
import org.viptv.app.components.textScaleCapped
import org.viptv.app.components.TvMediaMetadata
import org.viptv.app.components.allowsTruncation
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

@Composable
internal fun TvHeroSummary(card: Card, scale: Float) {
    Column(Modifier.fillMaxWidth()) {
        TitleLogo(card.logo, card.title, Modifier.heightIn(min = 172.dp * scale).width(708.dp * scale),
            contentAlignment = Alignment.BottomStart, logoAlignment = Alignment.BottomStart,
            logoModifier = Modifier.height(172.dp * scale).width(680.dp * scale)) {
            CompositionLocalProvider(LocalDensity provides textScaleCapped(TvHeroTitleScaleCap)) {
                Text(card.title, fontSize = (48 * scale).sp, lineHeight = (56 * scale).sp, fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(38.dp * scale))
        TvMediaMetadata(card, scale, lineHeight = 32f, starColor = PremiereGold)
        Spacer(Modifier.height(20.dp * scale))
        // The copy keeps its two-line slot so the actions below it never move when a title has no description.
        BoxWithConstraints(Modifier.heightIn(min = 76.dp * scale).width(708.dp * scale)) {
            val lines = (maxHeight / with(LocalDensity.current) { (38 * scale).sp.toDp() }).toInt().coerceAtMost(2)
            card.description?.ifBlank { null }?.takeIf { lines > 0 }?.let { Text(it, Modifier.allowsTruncation("TV hero synopsis clamped to two lines"), fontSize = (26 * scale).sp,
                lineHeight = (38 * scale).sp, color = Palette.body, maxLines = lines, overflow = TextOverflow.Ellipsis) }
        }
    }
}
