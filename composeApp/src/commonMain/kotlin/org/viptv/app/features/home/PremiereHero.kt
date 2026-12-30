package org.viptv.app.features.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import org.viptv.app.components.allowsTruncation
import org.viptv.app.components.insetFocusOutline
import org.viptv.app.components.pointerSelectable
import org.viptv.app.images.ImagePriority
import org.viptv.app.images.priority
import org.viptv.app.images.sizedArtwork
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

internal val PremiereGold = Color(0xFFFFCC58)
private val Ground = Palette.background
private fun copyShade(edge: Float) = Brush.horizontalGradient(.23f to Ground, .34f to Ground.copy(alpha = .82f),
    edge to Ground.copy(alpha = .67f), .54f to Ground.copy(alpha = .18f), .66f to Color.Transparent)
private val CopyShade = copyShade(.42f)
private val TvCopyShade = copyShade(.46f)
private val ShelfShade = Brush.verticalGradient(0f to Ground, .135f to Color.Transparent,
    .44f to Color.Transparent, .73f to Ground.copy(alpha = .80f), .83f to Ground)
private val WideShade = Brush.verticalGradient(0f to Ground.copy(alpha = .5f), .16f to Color.Transparent,
    .59f to Color.Transparent, 1f to Ground)

@Composable
internal fun PremiereArtwork(card: Card?, modifier: Modifier, television: Boolean, onReady: (String?) -> Unit) {
    BoxWithConstraints(modifier.clipToBounds().background(Ground)) {
        val scale = maxWidth / 1920.dp
        val url = card?.landscape?.takeIf { it.isNotBlank() } ?: card?.poster?.takeIf { it.isNotBlank() }
        var failed by remember(url) { mutableStateOf(false) }
        if (url == null || failed) HeroArtworkFallback(Modifier.matchParentSize())
        else {
            val frame = if (television) Modifier.offset(390.dp * scale, 26.dp * scale)
                .size(1760.dp * scale, 990.dp * scale)
            else Modifier.offset(x = 345.dp * scale).fillMaxWidth(.82f).fillMaxHeight()
            if (television) {
                // The shade and the photo never move relative to each other.
                // Repaint them once per slide, then fade the finished textures.
                TvBufferedArtwork(url, Modifier.matchParentSize(), onReady = onReady,
                    onError = { source, _ -> failed = true; onReady(source) }) { painter, size ->
                    Box(Modifier.matchParentSize().background(Ground))
                    Image(painter, null, frame.then(size), contentScale = ContentScale.Crop, alignment = BiasAlignment(0f, -1f))
                    Box(Modifier.matchParentSize().background(TvCopyShade).background(ShelfShade))
                }
                return@BoxWithConstraints
            }
            BufferedArtwork(url, frame, BiasAlignment(0f, -1f),
                onReady = onReady, onError = { source, _ -> failed = true; onReady(source) })
        }
        Box(Modifier.matchParentSize().background(if (television) TvCopyShade else CopyShade)
            .background(if (television) ShelfShade else WideShade))
    }
}

@Composable
internal fun PremierePreviews(carousel: HeroCarousel, scale: Float, modifier: Modifier = Modifier, selectable: Boolean = false) {
    val cards = carousel.cards
    if (cards.size < 2) return
    // Only the wide and TV layouts request previews. Give the first backdrop its own frame.
    val progress = carousel.progress
    var prepared by remember(progress) { mutableStateOf(false) }
    if (!prepared) {
        if (carousel.artworkSettled) LaunchedEffect(progress) {
            withFrameNanos { }
            prepared = true
        }
        Spacer(modifier.height(92.dp * scale))
        return
    }
    val start = (carousel.index - 2).coerceIn(0, (cards.size - 5).coerceAtLeast(0))
    val end = minOf(start + 5, cards.size)
    val width = with(LocalDensity.current) { (164.dp * scale).roundToPx().coerceIn(1, 328) }
    val height = (width * 9 / 16).coerceAtLeast(1)
    SideEffect { progress.steps = width.coerceAtMost(100) }
    Row(modifier.semantics { contentDescription = "Featured ${carousel.index + 1} of ${cards.size}" },
        horizontalArrangement = Arrangement.spacedBy(14.dp * scale), verticalAlignment = Alignment.CenterVertically) {
        for (index in start until end) key(index) {
            val active = carousel.index == index
            val tile = cards[index]
            val shape = RoundedCornerShape(10.dp * scale)
            var focused by remember { mutableStateOf(false) }
            val action = if (!selectable) Modifier else Modifier.onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = tile.title }
                .pointerSelectable(active, role = Role.Tab, shape = shape) { carousel.select?.invoke(index) }
            Box(Modifier.size((if (active) 164 else 148).dp * scale, (if (active) 92 else 84).dp * scale)
                .insetFocusOutline(focused, 10.dp * scale).clip(shape).then(action).background(Palette.raised).drawWithContent {
                    drawContent()
                    if (active) {
                        val h = 5.dp.toPx() * scale
                        drawRect(PremiereGold, topLeft = Offset(0f, size.height - h), size = Size(size.width * progress.fraction, h))
                    } else drawRect(Color.Black.copy(alpha = .34f))
                }, contentAlignment = Alignment.Center) {
                PremiereThumbnail(tile, width, height, scale)
            }
        }
    }
}

@Composable
internal fun PremiereThumbnail(card: Card, width: Int, height: Int, scale: Float) {
    val context = LocalPlatformContext.current
    val url = card.landscape?.takeIf(String::isNotBlank) ?: card.poster
    var failed by remember(url) { mutableStateOf(false) }
    if (url.isNullOrBlank() || failed) {
        Text(card.title, Modifier.padding(8.dp * scale).allowsTruncation("Featured thumbnail fallback"),
            color = Palette.text, fontSize = (18 * scale).sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    } else {
        val request = remember(url, context, width, height) {
            ImageRequest.Builder(context).data(sizedArtwork(url, width, height)).size(width, height)
                .priority(ImagePriority.Prefetch).build()
        }
        AsyncImage(request, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, onError = { failed = true })
    }
}
