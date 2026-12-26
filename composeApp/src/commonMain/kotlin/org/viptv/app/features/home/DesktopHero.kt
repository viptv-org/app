package org.viptv.app.features.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Info
import com.composables.icons.lucide.Lucide
import org.viptv.app.theme.Palette
import org.viptv.app.components.DesktopBreakpoints
import org.viptv.app.components.MediaMetadata
import org.viptv.app.components.TitleLogo
import org.viptv.app.components.isPlayPending
import org.viptv.engine.wire.Card

internal const val HERO_ARTWORK_TAG = "hero-artwork"
internal const val HERO_SUMMARY_TAG = "hero-summary"

@Composable
internal fun DesktopHero(card: Card, open: (Card) -> Unit, play: (Card) -> Unit, browser: Boolean = false, save: (Card) -> Unit = {}, saved: Boolean = false, carousel: HeroCarousel? = null, viewportHeight: Dp? = null, label: String = "Featured") {
    DesktopHeroFrame(viewportHeight, browser,
        artwork = { framed -> HeroArtwork(card, framed, carousel) },
        summary = { framed, short, layoutSize -> FeaturedSummary(card, open, play, save, saved, framed, carousel, short, label, layoutSize) })
}

@Composable
internal fun DesktopHeroFrame(viewportHeight: Dp?, browser: Boolean, modifier: Modifier = Modifier,
    artwork: @Composable (Modifier) -> Unit, summary: @Composable (Modifier, short: Boolean, DpSize) -> Unit) {
    val artHeight = viewportHeight?.takeIf { it < DesktopBreakpoints.heroShortViewport }
        ?.let { (it * DesktopBreakpoints.heroShortArtFraction).coerceAtMost(DesktopBreakpoints.heroShortArtMax) }
    val short = artHeight != null
    val rowMin = if (short) DesktopBreakpoints.heroShortRowMin else DesktopBreakpoints.heroStackMax
    val art = if (artHeight != null) Modifier.height(artHeight) else Modifier.aspectRatio(16f / 9)
    BoxWithConstraints(modifier.fillMaxWidth().padding(
        top = if (short) 12.dp else if (browser) 57.dp else 28.dp,
        bottom = if (short) 16.dp else if (browser) 88.dp else 80.dp)) {
        val layoutSize = DpSize(maxWidth, viewportHeight ?: Dp.Unspecified)
        if (maxWidth < rowMin) {
            Column(verticalArrangement = Arrangement.spacedBy(if (short) 14.dp else 22.dp)) {
                artwork(Modifier.fillMaxWidth().then(art))
                summary(Modifier.fillMaxWidth(), short, layoutSize)
            }
        } else {
            val gap = if (short) 32.dp else 48.dp
            val artWidth = artHeight?.times(16f / 9f)
                ?: (maxWidth * DesktopBreakpoints.heroArtFraction).coerceAtMost(DesktopBreakpoints.heroArtMax)
            val copyWidth = (maxWidth - gap - artWidth).coerceAtMost(
                if (maxWidth >= DesktopBreakpoints.heroWideMin) DesktopBreakpoints.heroSummaryWideMax
                else DesktopBreakpoints.heroSummaryMax)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                summary(Modifier.width(copyWidth).heightIn(min = artHeight ?: (artWidth * 9f / 16f)), short, layoutSize)
                artwork(Modifier.width(artWidth).then(art))
            }
        }
    }
}

@Composable
private fun HeroArtwork(card: Card, framed: Modifier, carousel: HeroCarousel?) {
    // A blank URL is no artwork at all: decoding an empty string paints a flat fill.
    val heroArt = (card.landscape ?: card.poster)?.takeIf { it.isNotBlank() }
    if (heroArt == null) HeroArtworkFallback(framed) else BufferedArtwork(heroArt,
        framed.clip(RoundedCornerShape(12.dp)).background(Palette.surface).testTag(HERO_ARTWORK_TAG),
        onReady = { carousel?.artworkReady(it) }, onError = { url, _ -> carousel?.artworkReady(url) })
}

internal fun heroCopySpacing(short: Boolean): Dp = if (short) 12.dp else 14.dp
internal fun heroLogoSize(short: Boolean): DpSize = if (short) DpSize(140.dp, 64.dp) else DpSize(220.dp, 120.dp)
internal fun heroCopyLines(short: Boolean): Int = if (short) 2 else 3

@Composable
private fun FeaturedSummary(card: Card, open: (Card) -> Unit, play: (Card) -> Unit, save: (Card) -> Unit, saved: Boolean, framed: Modifier, carousel: HeroCarousel?, short: Boolean, label: String, layoutSize: DpSize) {
    val spacing = heroCopySpacing(short)
    Box(framed.testTag(HERO_SUMMARY_TAG), contentAlignment = Alignment.CenterStart) {
        Column(verticalArrangement = Arrangement.spacedBy(spacing)) {
            HeroCopyFade(card, Modifier.fillMaxWidth(), Alignment.BottomStart, layoutSize) { shown ->
                Column(verticalArrangement = Arrangement.spacedBy(spacing)) {
                    Text(if (carousel != null && carousel.count > 1) "$label · ${carousel.index + 1} of ${carousel.count}" else label,
                        fontSize = 13.sp, letterSpacing = 0.6.sp, fontWeight = FontWeight.SemiBold, color = Palette.secondary)
                    val logoUrl = shown.logo?.takeIf { it.isNotBlank() }
                    TitleLogo(
                        logo = logoUrl,
                        title = shown.title,
                        contentAlignment = Alignment.BottomStart,
                        logoModifier = Modifier.size(heroLogoSize(short)),
                        logoAlignment = Alignment.BottomStart,
                        contentScale = ContentScale.Fit,
                    ) {
                        Text(shown.title, fontSize = if (short) 26.sp else 36.sp, lineHeight = if (short) 30.sp else 40.sp, fontWeight = FontWeight.Bold)
                    }
                    MediaMetadata(shown)
                    shown.description?.ifBlank { null }?.let {
                        Text(it, fontSize = 15.sp, lineHeight = 22.sp, color = Palette.body, maxLines = heroCopyLines(short),
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    DesktopHeroActions(shown, { play(shown) }, { open(shown) }, { save(shown) }, saved,
                        pending = shown.isPlayPending())
                }
            }
            carousel?.let { HeroIndicators(it.count, it.index, it.progress) }
        }
    }
}
