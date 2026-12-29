package org.viptv.app.features.home

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.TvMediaMetadata
import org.viptv.app.components.TitleLogo
import org.viptv.app.components.allowsTruncation
import org.viptv.app.components.isPlayPending
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

internal fun widePremiereHeight(width: Dp, viewport: Dp) =
    minOf(width * .417f, viewport * .72f).coerceIn(350.dp, 780.dp)

@Composable
internal fun WidePremiere(card: Card, carousel: HeroCarousel, viewport: Dp, gutter: Dp,
    open: (Card) -> Unit, play: (Card) -> Unit, save: (Card) -> Unit, saved: (Card) -> Boolean) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val height = widePremiereHeight(maxWidth, viewport)
        val scale = (maxWidth / 1920.dp).coerceIn(.60f, 1f)
        val stacked = maxWidth < 900.dp || LocalDensity.current.fontScale > 1.35f
        val previews = (maxWidth / 1920.dp).coerceAtMost(1f)
        val copyWidth = (maxWidth * .42f).coerceIn(380.dp, 800.dp)
        val size = DpSize(maxWidth, height)
        Box(Modifier.fillMaxWidth().heightIn(min = height)) {
            PremiereArtwork(card, Modifier.matchParentSize().testTag(HERO_ARTWORK_TAG), false, carousel.artworkReady)
            Column(Modifier.align(Alignment.BottomStart).padding(horizontal = gutter, vertical = 32.dp * scale)
                .fillMaxWidth().testTag(HERO_SUMMARY_TAG)) {
                HeroCopyFade(card, Modifier.width(copyWidth), Alignment.BottomStart, size) { shown ->
                    Column(verticalArrangement = Arrangement.spacedBy(18.dp * scale)) {
                        TitleLogo(shown.logo, shown.title, Modifier.heightIn(min = 172.dp * scale),
                            contentAlignment = Alignment.BottomStart, logoAlignment = Alignment.BottomStart,
                            logoModifier = Modifier.size(680.dp * scale, 172.dp * scale)) {
                            Text(shown.title, Modifier.allowsTruncation("Featured title fallback"),
                                fontSize = (48 * scale).sp, lineHeight = (56 * scale).sp, fontWeight = FontWeight.Bold,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        TvMediaMetadata(shown, scale, lineHeight = 32f, starColor = PremiereGold)
                        shown.description?.takeIf(String::isNotBlank)?.let {
                            Text(it, Modifier.width(708.dp * scale).allowsTruncation("Featured synopsis"),
                                color = Palette.body, fontSize = (26 * scale).sp, lineHeight = (38 * scale).sp,
                                maxLines = if (stacked) 3 else 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Spacer(Modifier.height(28.dp * scale))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    DesktopHeroActions(card, { play(card) }, { open(card) }, { save(card) }, saved(card),
                        pending = card.isPlayPending(), premiere = true)
                    if (!stacked) {
                        Spacer(Modifier.weight(1f))
                        PremierePreviews(carousel, previews, selectable = true)
                    }
                }
                if (stacked && carousel.count > 1) {
                    PremierePreviews(carousel, previews, Modifier.padding(top = 16.dp), selectable = true)
                }
            }
        }
    }
}
