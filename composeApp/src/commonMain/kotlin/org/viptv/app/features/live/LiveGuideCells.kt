package org.viptv.app.features.live

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import org.viptv.app.components.FavouriteStar
import org.viptv.app.components.allowsTruncation
import org.viptv.app.components.LiveRed
import org.viptv.app.components.OwnFocusTreatment
import org.viptv.app.components.pointerClickable
import org.viptv.app.theme.Palette

internal val TvGuidePlaying = Color(0xFF9AC7FF)
internal val LiveGuideChannelWidth = 276.dp
internal val LiveGuideRowHeight = 60.dp
internal val LiveGuideRowGap = 6.dp
internal val LiveGuideColumnGap = 8.dp
internal val LiveGuideHeaderHeight = 34.dp
internal const val LiveGuideSpan = LiveGridSpan
private val TileShape = RoundedCornerShape(8.dp)
private val LitSecondary = Color(0xFF4A4945)

internal enum class LiveGuideMark { None, Ringed, Lit }

@Composable
private fun LiveGuideMark.fill(rest: Color) = when (this) { LiveGuideMark.Lit -> Palette.text; LiveGuideMark.Ringed -> Palette.raised; LiveGuideMark.None -> rest }

@Composable
private fun Modifier.guideTile(mark: LiveGuideMark, rest: Color): Modifier = clip(TileShape).background(mark.fill(rest))
    .then(if (mark == LiveGuideMark.Ringed) Modifier.border(1.5.dp, Palette.accent, TileShape) else Modifier)

@Composable
internal fun LiveGuideHeader(start: Int, unit: Dp, channelWidth: Dp, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().heightIn(min = LiveGuideHeaderHeight), verticalAlignment = Alignment.CenterVertically) {
        Text("Channel", Modifier.width(channelWidth + LiveGuideColumnGap).padding(start = 12.dp), fontSize = 12.sp, lineHeight = 16.sp,
            fontWeight = FontWeight.SemiBold, color = Palette.secondary)
        Box(Modifier.weight(1f)) {
            repeat(LiveGuideSpan / 30) { index -> Text(liveTime(start + index * 30, period = index == 0), Modifier.offset(x = unit * index * 30),
                fontSize = 12.sp, lineHeight = 16.sp, color = Palette.secondary) }
        }
    }
}

@Composable
internal fun LiveGuideLogo(channel: LiveChannel, width: Dp = 44.dp, height: Dp = 32.dp, monogram: Int = 11, fill: Color = Palette.raised) {
    Box(Modifier.size(width, height).clip(RoundedCornerShape(6.dp)).background(fill), contentAlignment = Alignment.Center) {
        val art = channel.card.logo ?: channel.card.landscape ?: channel.card.poster
        if (art != null) AsyncImage(art, null, Modifier.fillMaxSize().padding(4.dp), contentScale = ContentScale.Fit)
        else Text(liveChannelMonogram(channel.card.title) ?: "TV", fontSize = monogram.sp, lineHeight = (monogram * 1.2f).sp,
            fontWeight = FontWeight.Bold, color = Palette.secondary, maxLines = 1)
    }
}

@Composable
internal fun LiveGuideChannelCell(channel: LiveChannel, mark: LiveGuideMark, modifier: Modifier = Modifier, playing: Boolean = false,
    numberWidth: Dp = 28.dp, width: Dp = LiveGuideChannelWidth, onClick: () -> Unit, trailing: @Composable RowScope.() -> Unit = {}) {
    val lit = mark == LiveGuideMark.Lit
    OwnFocusTreatment {
        Row(modifier.width(width).height(LiveGuideRowHeight).guideTile(mark, Palette.surface)
            .pointerClickable(shape = TileShape, onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            channel.number?.let {
                Text(it, Modifier.widthIn(min = numberWidth), fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false,
                    color = when { playing -> if (lit) Color(0xFF1F5FA8) else TvGuidePlaying; lit -> LitSecondary; else -> Palette.secondary })
            }
            LiveGuideLogo(channel)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(channel.name, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = when { lit -> Palette.background; channel.isOffline() || channel.emptySlot -> Palette.tertiary; else -> Palette.text })
                if (channel.hasMetaBadges()) LiveChannelMetaBadges(channel)
                else channel.category?.takeIf { it.isNotBlank() }?.let { cat ->
                    Text(cat, fontSize = 10.sp, lineHeight = 13.sp, color = if (lit) LitSecondary else Palette.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (channel.favorite) FavouriteStar(true, 14.dp, if (lit) Palette.background else Palette.text)
            trailing()
        }
    }
}

@Composable
internal fun LiveGuideProgrammeBlock(program: LiveProgram, mark: LiveGuideMark, onNow: Boolean, modifier: Modifier, clipped: Boolean = false, onClick: () -> Unit) {
    val lit = mark == LiveGuideMark.Lit
    OwnFocusTreatment {
        Column(modifier.guideTile(mark, if (onNow) Palette.raised else Palette.surface).pointerClickable(shape = TileShape, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (clipped) Text("‹", fontSize = 12.sp, lineHeight = 16.sp, color = if (lit) LitSecondary else Palette.tertiary)
                Text(program.title, Modifier.weight(1f, false).allowsTruncation("EPG programme title clamped to time slot"), fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold,
                    color = if (lit) Palette.background else Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                program.flag?.let { LiveGuideFlag(it, lit) }
            }
            Text(liveTime(program.start), fontSize = 10.sp, lineHeight = 14.sp, maxLines = 1, softWrap = false,
                color = if (lit) LitSecondary else Palette.secondary)
        }
    }
}

@Composable
internal fun LiveGuideLiveBlock(channel: LiveChannel, mark: LiveGuideMark, modifier: Modifier, onClick: () -> Unit) {
    val lit = mark == LiveGuideMark.Lit
    OwnFocusTreatment {
        Row(modifier.guideTile(mark, Palette.surface).pointerClickable(shape = TileShape, onClick = onClick).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!channel.emptySlot) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(LiveRed))
                Text("Live", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (lit) Palette.background else Palette.text, maxLines = 1)
                channel.category?.takeIf { it.isNotBlank() }?.let {
                    Text("·", fontSize = 13.sp, color = if (lit) LitSecondary else Palette.tertiary)
                    Text(it, fontSize = 13.sp, color = if (lit) LitSecondary else Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else {
                Text(LiveNothingScheduled, fontSize = 13.sp, color = if (lit) LitSecondary else Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun LiveGuideFlag(flag: String, lit: Boolean) {
    Row(Modifier.border(1.dp, if (lit) LitSecondary else Palette.surface3, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        if (flag == "LIVE") Box(Modifier.size(5.dp).background(LiveRed, CircleShape))
        Text(flag, fontSize = 9.sp, lineHeight = 12.sp, fontWeight = FontWeight.Bold, color = if (lit) Palette.background else Palette.text, letterSpacing = .3.sp)
    }
}
