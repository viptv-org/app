package org.viptv.app.features.details

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.components.ArtFailure
import org.viptv.app.components.onFocusLook
import org.viptv.app.components.retryAfterFailure
import org.viptv.app.resources.Res
import org.viptv.app.resources.ic_play_zip
import org.viptv.app.state.resumableFraction
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.PendingActionSpinner
import org.viptv.app.components.isPlayPending
import org.viptv.app.components.readsInFull

@Composable
internal fun TvEpisodeCard(card: Card, scale: Float, play: (Card) -> Unit, onFocus: () -> Unit, requester: FocusRequester?, up: FocusRequester,
    playing: Boolean = false, comingUp: Boolean = false, showAirDate: Boolean = true) {
    var focused by remember { mutableStateOf(false) }
    var showUpcoming by remember { mutableStateOf(false) }
    Column(Modifier.width(448.dp * scale).then(if (requester != null) Modifier.focusRequester(requester) else Modifier).focusProperties { this.up = up }
        .onFocusLook { focused = it }.onFocusChanged { if (it.isFocused) onFocus() }
        .pointerClickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
            if (comingUp) showUpcoming = true else play(card)
        }) {
        val shape = RoundedCornerShape(12.dp * scale)
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(shape).background(Palette.surface)) {
            val art = card.landscape ?: card.poster
            val artwork = remember(art) { ArtFailure(art) }
            val attempt = artwork.retryAfterFailure()
            if (art != null && !artwork.gone) key(attempt) { AsyncImage(art, card.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                onSuccess = { artwork.ready() }, onError = { artwork.fail(it.result.throwable, art) }) }
            if (art == null || artwork.failed) {
                Text(card.episodeArtLabel() ?: card.title, Modifier.align(Alignment.Center).padding(24.dp * scale),
                    color = Palette.secondary, fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            card.episodeArtLabel()?.let { badge -> Text(badge, Modifier.align(Alignment.TopStart).padding(12.dp * scale)
                .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.75f), RoundedCornerShape(4.dp * scale))
                .padding(horizontal = 10.dp * scale, vertical = 4.dp * scale), color = Palette.text,
                fontSize = (18 * scale).sp, lineHeight = (22 * scale).sp, fontWeight = FontWeight.SemiBold) }
            EpisodeFillerTag(card, television = true, scale = scale)
            org.viptv.app.components.FocusOutline(focused, 12.dp * scale, 3.dp * scale, Modifier.matchParentSize())
            if (card.isPlayPending()) {
                Box(Modifier.matchParentSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.4f)), contentAlignment = Alignment.Center) {
                    PendingActionSpinner(Modifier.size(72.dp * scale), size = 72.dp * scale, strokeWidth = 5.dp * scale)
                }
            } else if (focused && !comingUp) {
                Box(Modifier.align(Alignment.Center).size(72.dp * scale).background(Palette.text.copy(alpha = 0.2f), CircleShape), contentAlignment = Alignment.Center) {
                    Icon(painterResource(Res.drawable.ic_play_zip), null, Modifier.size(30.dp * scale), tint = Palette.text)
                }
            }
            card.resumableFraction()?.let { progress -> LinearProgressIndicator(progress = { progress.toFloat() },
                modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(horizontal = 3.dp * scale, vertical = 3.dp * scale).height(5.dp * scale), color = Palette.text, trackColor = Palette.text.copy(alpha = 0.3f)) }
        }
        Spacer(Modifier.height(14.dp * scale))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp * scale)) {
            Text(card.identity.episode?.let { "${it.episode}. ${card.title}" } ?: card.title, Modifier.weight(1f, fill = false).readsInFull(focused),
                color = if (comingUp) Palette.secondary else if (focused) Palette.text else Palette.body,
                fontSize = (24 * scale).sp, lineHeight = (29 * scale).sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (card.watchedEpisode()) EpisodeWatchedPill(television = true, scale = scale)
        }
        if (showAirDate) EpisodeAirDateLine(card, comingUp, fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp)
        if (playing) Text(NOW_PLAYING, Modifier.padding(top = 4.dp * scale), color = Palette.accent, fontSize = (20 * scale).sp,
            lineHeight = (26 * scale).sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        card.subtitle?.let { Text(it, Modifier.padding(top = 4.dp * scale), fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp, color = Palette.secondary) }
        card.description?.ifBlank { null }?.let { Text(it, Modifier.padding(top = 8.dp * scale), fontSize = (20 * scale).sp, lineHeight = (28 * scale).sp,
            color = Palette.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    }
    if (showUpcoming) EpisodeUpcomingDialog(card, { showUpcoming = false }, television = true, scale = scale)
}