package org.viptv.app.features.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.ChevronRight
import com.composables.icons.lucide.Lucide
import org.viptv.app.components.TitleLogo
import org.viptv.app.components.TvMediaMetadata
import org.viptv.app.components.allowsTruncation
import org.viptv.app.components.insetFocusOutline
import org.viptv.app.components.isPlayPending
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.pointerSelectable
import org.viptv.app.components.readsInFull
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

internal fun horizonHeight(width: Dp, viewport: Dp) =
    minOf(width * .366f, viewport * .62f).coerceIn(340.dp, 700.dp)

@Composable
internal fun HorizonHero(card: Card, carousel: HeroCarousel, viewport: Dp, gutter: Dp,
    open: (Card) -> Unit, play: (Card) -> Unit, save: (Card) -> Unit, saved: (Card) -> Boolean) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val height = horizonHeight(maxWidth, viewport)
        val scale = (maxWidth / 1368.dp).coerceIn(.82f, 1.3f)
        val stacked = maxWidth - gutter * 2 < 710.dp || LocalDensity.current.fontScale > 1.25f
        val copyWidth = (maxWidth * .36f).coerceIn(365.dp, 680.dp)
        val size = DpSize(maxWidth, height)
        Box(Modifier.fillMaxWidth().heightIn(min = height)) {
            PremiereArtwork(card, Modifier.matchParentSize().testTag(HERO_ARTWORK_TAG), false, carousel.artworkReady)
            Column(Modifier.align(Alignment.BottomStart).padding(horizontal = gutter)
                .padding(top = 24.dp * scale, bottom = (if (stacked) 18.dp else 42.dp) * scale)
                .fillMaxWidth().testTag(HERO_SUMMARY_TAG)) {
                HeroCopyFade(card, Modifier.width(copyWidth), Alignment.BottomStart, size) { shown ->
                    Column {
                        TitleLogo(shown.logo, shown.title, Modifier.heightIn(min = 155.dp * scale),
                            contentAlignment = Alignment.BottomStart, logoAlignment = Alignment.BottomStart,
                            logoModifier = Modifier.size(472.dp * scale, 155.dp * scale)) {
                            Text(shown.title, Modifier.allowsTruncation("Featured title fallback"),
                                fontSize = (44 * scale).sp, lineHeight = (50 * scale).sp, fontWeight = FontWeight.Bold,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.height(26.dp * scale))
                        TvMediaMetadata(shown, scale * .625f, lineHeight = 34f, starColor = PremiereGold)
                        shown.description?.takeIf(String::isNotBlank)?.let { story ->
                            Spacer(Modifier.height(14.dp * scale))
                            Text(story, Modifier.fillMaxWidth().allowsTruncation("Full synopsis in More info")
                                .pointerClickable(onClickLabel = "More info") { open(shown) },
                                color = Palette.body, fontSize = (17 * scale).sp, lineHeight = (26 * scale).sp,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Spacer(Modifier.height(26.dp * scale))
                DesktopHeroActions(card, { play(card) }, { open(card) }, { save(card) }, saved(card),
                    pending = card.isPlayPending(), premiere = true)
                if (stacked) UpNext(carousel, Modifier.padding(top = 16.dp))
            }
            if (!stacked) UpNext(carousel, Modifier.align(Alignment.BottomEnd)
                .padding(end = gutter, bottom = 32.dp * scale))
        }
    }
}

@Composable
private fun UpNext(carousel: HeroCarousel, modifier: Modifier) {
    val count = carousel.cards.size
    val select = carousel.select ?: return
    if (count < 2) return
    val nextIndex = (carousel.index + 1) % count
    val next = carousel.cards[nextIndex]
    val accent = Palette.accent
    val progress = carousel.progress
    val shape = RoundedCornerShape(15.dp)
    var focused by remember { mutableStateOf(false) }
    var prepared by remember(progress) { mutableStateOf(false) }
    if (carousel.artworkSettled && !prepared) LaunchedEffect(progress) {
        withFrameNanos { }
        prepared = true
    }
    val pixels = with(LocalDensity.current) { 86.dp.roundToPx().coerceIn(1, 258) }
    Column(modifier.width(287.dp)) {
        Row(Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
            .insetFocusOutline(focused, 15.dp)
            .clip(shape).background(Color(0xC4111115)).border(1.dp, Color.White.copy(.15f), shape)
            .pointerClickable(role = Role.Button, onClickLabel = "Show next feature", shape = shape) { select(nextIndex) }
            .padding(start = 7.dp, end = 13.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
            Box(Modifier.size(86.dp, 54.dp).clip(RoundedCornerShape(9.dp)).background(Palette.raised),
                contentAlignment = Alignment.Center) {
                if (prepared) PremiereThumbnail(next, pixels, (pixels * 54 / 86).coerceAtLeast(1), .6f)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("Up next", fontSize = 12.sp, color = Palette.secondary)
                Text(next.title, Modifier.readsInFull(focused), fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Lucide.ChevronRight, null, Modifier.size(18.dp), Palette.text)
        }
        val first = (carousel.index - 2).coerceIn(0, (count - 5).coerceAtLeast(0))
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)
            .semantics { contentDescription = "Featured ${carousel.index + 1} of $count" },
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text((carousel.index + 1).toString().padStart(2, '0'), fontSize = 13.sp, fontWeight = FontWeight.Bold)
            for (index in first until minOf(count, first + 5)) {
                val active = index == carousel.index
                var highlight by remember { mutableStateOf(false) }
                Box(Modifier.weight(1f).height(32.dp)
                    .onFocusChanged { highlight = it.isFocused }
                    .insetFocusOutline(highlight, 6.dp)
                    .semantics { contentDescription = carousel.cards[index].title }
                    .pointerSelectable(active, role = Role.Tab, shape = RoundedCornerShape(6.dp)) { select(index) },
                    contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxWidth().height(3.dp)) {
                        val radius = CornerRadius(size.height / 2)
                        drawRoundRect(if (active) accent.copy(.55f) else Color.White.copy(.28f), cornerRadius = radius)
                        if (active) drawRoundRect(accent, size = Size(size.width * progress.fraction, size.height), cornerRadius = radius)
                    }
                }
            }
            Text(count.toString().padStart(2, '0'), fontSize = 12.sp, color = Palette.secondary)
        }
    }
}
