package org.viptv.app.features.details

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import org.viptv.app.components.ArtWatchedBadge
import org.viptv.app.components.GoneArtwork
import org.viptv.app.components.allowsTruncation
import org.viptv.app.components.isGoneArtwork
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.PendingActionSpinner
import org.viptv.app.components.isPlayPending
import org.viptv.app.state.isFinished
import org.viptv.app.state.resumableFraction
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

@Composable
internal fun DesktopEpisodeRow(episode: Card, play: (Card) -> Unit, browser: Boolean = false, modifier: Modifier = Modifier, comingUp: Boolean = false, showAirDate: Boolean = true, download: Boolean = false) {
    val number = episode.identity.episode?.episode?.toString().orEmpty()
    val watched = episode.isFinished()
    var showUpcoming by remember { mutableStateOf(false) }
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(if (browser) 10.dp else 12.dp))
        .pointerClickable(shape = RoundedCornerShape(if (browser) 10.dp else 12.dp)) { if (comingUp) showUpcoming = true else play(episode) }
        .background(if (browser) Color.Transparent else Color.Unspecified)
        .padding(horizontal = if (browser) 12.dp else 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (browser) 16.dp else 18.dp)) {
        Text(number, Modifier.width(if (browser) 28.dp else 32.dp),
            fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Palette.secondary, textAlign = TextAlign.Center)
        Box(Modifier.width(if (browser) 170.dp else 220.dp).aspectRatio(16f / 9).clip(RoundedCornerShape(8.dp)).background(Palette.surface)) {
            val art = episode.landscape ?: episode.poster
            if (art != null && !GoneArtwork.contains(art)) AsyncImage(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                onError = { error -> if (error.result.throwable.isGoneArtwork()) GoneArtwork.record(art) })
            EpisodeFillerTag(episode)
            if (watched) ArtWatchedBadge(Modifier.matchParentSize())
            if (episode.isPlayPending()) {
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.4f)), contentAlignment = Alignment.Center) {
                    PendingActionSpinner(Modifier.size(30.dp), size = 30.dp, strokeWidth = 3.dp, color = Palette.text)
                }
            }
            episode.resumableFraction()?.let { progress ->
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 10.dp).height(3.dp)
                    .clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = .25f))
                    .progressSemantics(progress.toFloat().coerceIn(0f, 1f))) {
                    Box(Modifier.fillMaxWidth(progress.toFloat().coerceIn(0f, 1f)).fillMaxHeight()
                        .clip(RoundedCornerShape(2.dp)).background(Palette.accent))
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (browser) 4.dp else 6.dp)) {
            Text(episode.title, fontSize = if (browser) 15.sp else 16.sp, fontWeight = FontWeight.Bold, maxLines = 2,
                color = if (comingUp) Palette.secondary else Color.Unspecified, overflow = TextOverflow.Ellipsis)
            episode.description?.ifBlank { null }?.let { Text(it, Modifier.allowsTruncation("episode synopsis clamped to one line"), color = Palette.secondary, fontSize = if (browser) 13.sp else 14.sp,
                lineHeight = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            if (showAirDate) EpisodeAirDateLine(episode, comingUp)
        }
        if (!browser) {
            val runtime = episode.metadata?.runtime_minutes
            Text(when {
                runtime != null && runtime > 0 -> formatMinutes(runtime)
                else -> episode.subtitle ?: ""
            }, fontSize = 13.sp, color = Palette.secondary)
        }
        if (download && !comingUp) org.viptv.app.features.downloads.EpisodeDownloadControl(episode)
    }
    if (showUpcoming) EpisodeUpcomingDialog(episode, { showUpcoming = false })
}

private fun formatMinutes(minutes: Long): String =
    if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m".replace(" 0m", "") else "${minutes}m"