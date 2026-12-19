package org.viptv.app.features.live

import org.viptv.app.components.ImageWithFallback
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.LiveRed
import org.viptv.app.components.readsInFull
import org.viptv.app.theme.Palette
import org.viptv.app.theme.viptvDisplayFamily
import org.viptv.engine.wire.LiveProgram

internal const val LiveGapMillis = 3 * 60_000L

internal data class LiveBannerNow(val program: LiveProgram?, val endMillis: Long, val next: LiveProgram?)

internal fun liveBannerNow(programs: List<LiveProgram>, nowMillis: Long): LiveBannerNow {
    val sorted = programs.filter { it.end_millis > it.start_millis }.sortedBy { it.start_millis }
    val following = sorted.firstOrNull { it.start_millis > nowMillis }
    sorted.firstOrNull { nowMillis >= it.start_millis && nowMillis < it.end_millis }?.let { current ->
        val next = sorted.firstOrNull { it.start_millis >= current.end_millis && it !== current }
        val end = if (next != null && next.start_millis - current.end_millis < LiveGapMillis) next.start_millis else current.end_millis
        return LiveBannerNow(current, end, next)
    }
    val before = sorted.lastOrNull { it.end_millis <= nowMillis }
    if (before != null && following != null && following.start_millis - before.end_millis < LiveGapMillis)
        return LiveBannerNow(before, following.start_millis, following)
    return LiveBannerNow(null, 0, following)
}

private fun Number.u(scale: Float): Dp = (toFloat() * scale).dp
private fun Number.t(scale: Float): TextUnit = (toFloat() * scale).sp

private val LogoTile = Color(0xFF26262A)

@Composable
internal fun LiveChannelLogo(channel: LiveSurfChannel, width: Dp, height: Dp, radius: Dp, padding: Dp, monogram: TextUnit) {
    Box(Modifier.size(width, height).clip(RoundedCornerShape(radius)).background(LogoTile), contentAlignment = Alignment.Center) {
        val art = channel.channel.card.logo ?: channel.channel.card.poster
        ImageWithFallback(art, null, Modifier.fillMaxSize(), Modifier.fillMaxSize().padding(padding)) {
            Text(liveChannelMonogram(channel.channel.card.title) ?: "TV", fontSize = monogram, fontWeight = FontWeight.Bold, color = Palette.secondary, maxLines = 1)
        }
    }
}

@Composable
internal fun TvChannelBanner(channel: LiveSurfChannel, last: LiveSurfChannel?, programs: List<LiveProgram>, nowMillis: Long, scale: Float, modifier: Modifier = Modifier,
    unplayable: Boolean = false) {
    val now = liveBannerNow(programs, nowMillis)
    val detail = channel.channel.group_name
    val display = viptvDisplayFamily()
    BoxWithConstraints(modifier.fillMaxSize()) {
        val sideMax = (maxWidth - (64 + 64 + 150 + 28 + 28).u(scale)) * .375f
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(420.u(scale))
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .78f), Color.Black.copy(alpha = .94f)))))
        Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 64.u(scale), end = 64.u(scale), bottom = 48.u(scale)),
            verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(28.u(scale))) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.u(scale))) {
                Text("${channel.number}", fontSize = 54.t(scale), lineHeight = 58.t(scale), fontFamily = display, fontWeight = FontWeight.ExtraBold, color = Palette.text, maxLines = 1)
                LiveChannelLogo(channel, 150.u(scale), 96.u(scale), 12.u(scale), 12.u(scale), 26.t(scale))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.u(scale))) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.u(scale))) {
                    Text(channel.name, Modifier.weight(1f, fill = false).readsInFull(true), fontSize = 28.t(scale), fontWeight = FontWeight.Bold, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    detail?.let { Text(it, Modifier.widthIn(max = 360.u(scale)).readsInFull(true), fontSize = 22.t(scale), color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                val program = now.program
                if (program != null) {
                    Text(program.title, Modifier.readsInFull(true), fontSize = 38.t(scale), lineHeight = 44.t(scale), fontFamily = display, fontWeight = FontWeight.ExtraBold,
                        color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (unplayable) LiveUnplayable(scale)
                    else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.u(scale))) {
                        Text(liveTimeAt(program.start_millis, false), fontSize = 18.t(scale), color = Palette.secondary, maxLines = 1)
                        val span = (now.endMillis - program.start_millis).coerceAtLeast(1)
                        LiveBannerBar(((nowMillis - program.start_millis).toFloat() / span).coerceIn(0f, 1f), 5.u(scale), Modifier.weight(1f, fill = false).widthIn(max = 620.u(scale)))
                        Text(liveTimeAt(program.end_millis, false), fontSize = 18.t(scale), color = Palette.secondary, maxLines = 1)
                        Text("${((now.endMillis - nowMillis) / 60_000).coerceAtLeast(1)} min left", fontSize = 18.t(scale), color = Palette.secondary, maxLines = 1)
                    }
                } else {
                    LiveNowTitle(detail, scale)
                    if (unplayable) LiveUnplayable(scale)
                }
                now.next?.let { next ->
                    Text("Next ${liveTimeAt(next.start_millis, false)}   ${next.title}", Modifier.readsInFull(true), fontSize = 20.t(scale), color = Palette.tertiary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Column(Modifier.widthIn(max = sideMax), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(14.u(scale))) {
                Text(liveTimeAt(nowMillis, true), fontSize = 24.t(scale), fontWeight = FontWeight.SemiBold, color = Palette.text, maxLines = 1)
                last?.let { previous ->
                    Row(Modifier.background(Color.White.copy(alpha = .12f), RoundedCornerShape(50)).padding(horizontal = 16.u(scale), vertical = 8.u(scale)),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.u(scale))) {
                        Text("↺", fontSize = 18.t(scale), color = Palette.secondary)
                        Text("Last  ${previous.number} ${previous.name}", Modifier.readsInFull(true), fontSize = 17.t(scale), color = Palette.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveUnplayable(scale: Float) {
    Text("Can't play this channel", fontSize = 22.t(scale), fontWeight = FontWeight.SemiBold, color = Palette.danger, maxLines = 1)
}

@Composable
private fun LiveBannerBar(fraction: Float, height: Dp, modifier: Modifier) {
    Box(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(height)).background(Color.White.copy(alpha = .18f))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(Palette.text))
    }
}

@Composable
private fun LiveNowTitle(detail: String?, scale: Float) {
    val display = viptvDisplayFamily()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.u(scale))) {
        Box(Modifier.size(16.u(scale)).background(LiveRed, CircleShape))
        Text("Live", fontSize = 38.t(scale), lineHeight = 44.t(scale), fontFamily = display, fontWeight = FontWeight.ExtraBold, color = Palette.text, maxLines = 1)
        detail?.let {
            Text("·", fontSize = 38.t(scale), lineHeight = 44.t(scale), fontFamily = display, color = Palette.tertiary, maxLines = 1)
            Text(it, Modifier.readsInFull(true), fontSize = 38.t(scale), lineHeight = 44.t(scale), fontFamily = display, fontWeight = FontWeight.ExtraBold, color = Palette.secondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun TvNumberEntry(entry: LiveNumberEntry, programs: List<LiveProgram>, nowMillis: Long, scale: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize()) {
        Column(Modifier.align(Alignment.TopEnd).padding(top = 48.u(scale), end = 64.u(scale)).width(420.u(scale))
            .background(Color.Black.copy(alpha = .82f), RoundedCornerShape(18.u(scale))).padding(24.u(scale)),
            verticalArrangement = Arrangement.spacedBy(14.u(scale))) {
            Text(entry.digits.padEnd(NumberEntryDigits, '–'), fontSize = 64.t(scale), lineHeight = 68.t(scale), fontFamily = viptvDisplayFamily(),
                fontWeight = FontWeight.ExtraBold, letterSpacing = (6 * scale).sp, color = Palette.text, maxLines = 1)
            val match = entry.match
            if (match == null) { if (!entry.searching) Text("No channel ${entry.digits}", fontSize = 20.t(scale), fontWeight = FontWeight.Bold, color = Palette.secondary, maxLines = 1) }
            else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.u(scale))) {
                LiveChannelLogo(match, 72.u(scale), 48.u(scale), 8.u(scale), 5.u(scale), 14.t(scale))
                Column {
                    Text("${match.number} ${match.name}", Modifier.readsInFull(true), fontSize = 20.t(scale), fontWeight = FontWeight.Bold, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val line = liveBannerNow(programs, nowMillis).program?.title ?: match.channel.group_name
                    line?.let { Text(it, Modifier.readsInFull(true), fontSize = 17.t(scale), color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
    }
}
