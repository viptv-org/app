package org.viptv.app.features.live

import org.viptv.app.components.ImageWithFallback
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.FavouriteStar
import org.viptv.app.components.readsInFull
import org.viptv.app.components.LiveRed
import org.viptv.app.components.OwnFocusTreatment
import org.viptv.app.components.pointerClickable
import org.viptv.app.theme.LocalTvTextScale
import org.viptv.app.theme.Palette
import org.viptv.app.theme.focusRingColor
import org.viptv.app.theme.focusRingWidth
import org.viptv.app.theme.liftedFill

internal val TvGuidePlaying = Color(0xFF9AC7FF)
private val LiveGuideChannelWidth = 276.dp
private val LiveGuideCompactChannelWidth = 216.dp
internal val LiveGuideRowHeight = 60.dp
internal val LiveGuideRowGap = 6.dp
internal val LiveGuideColumnGap = 8.dp
internal val LiveGuideHeaderHeight = 34.dp
internal const val LiveGuideSpan = LiveGridSpan
private val TileShape = RoundedCornerShape(8.dp)
private val LitSecondary = Color(0xFF4A4945)
private val LiveBlockDot = 7.dp
private val LiveBlockGap = 8.dp
private val LiveBlockDetailMin = 48.dp

@Immutable
internal class LiveGuideType(
    val ruler: TextUnit, val rulerLine: TextUnit, val number: TextUnit, val monogram: TextUnit,
    val name: TextUnit, val nameLine: TextUnit, val meta: TextUnit, val metaLine: TextUnit,
    val title: TextUnit, val titleLine: TextUnit, val time: TextUnit, val timeLine: TextUnit,
    val live: TextUnit, val flag: TextUnit, val flagLine: TextUnit,
    val panelChannel: TextUnit, val panelBody: TextUnit, val action: TextUnit,
) {
    companion object {
        val Web = LiveGuideType(12.sp, 16.sp, 12.sp, 11.sp, 13.sp, 16.sp, 10.sp, 13.sp, 12.sp, 16.sp, 10.sp, 14.sp,
            13.sp, 9.sp, 12.sp, 14.sp, 14.sp, TextUnit.Unspecified)
        val Tv = LiveGuideType(15.sp, 20.sp, 15.sp, 15.sp, 16.sp, 20.sp, 15.sp, 19.sp, 16.sp, 20.sp, 15.sp, 19.sp,
            16.sp, 15.sp, 18.sp, 16.sp, 16.sp, 16.sp)
    }
}

internal val LocalLiveGuideType = staticCompositionLocalOf { LiveGuideType.Web }

internal fun liveGuideNumberStyle(base: TextStyle, type: LiveGuideType): TextStyle =
    base.merge(TextStyle(fontSize = type.number, fontWeight = FontWeight.Medium))

@Immutable
internal class LiveGuideMetrics(growth: Float, monogramGrowth: Float) {
    val channelWidth: Dp = LiveGuideChannelWidth * growth
    val compactChannelWidth: Dp = LiveGuideCompactChannelWidth * growth
    val cellPadding: Dp = 10.dp * growth
    val numberWidth: Dp = 28.dp * growth
    val logoWidth: Dp = 44.dp * monogramGrowth
    val logoHeight: Dp = 32.dp * monogramGrowth
    val star: Dp = 14.dp * growth
}

internal val liveGuideMetrics: LiveGuideMetrics
    @Composable get() {
        val type = LocalLiveGuideType.current
        val textScale = LocalTvTextScale.current
        return remember(type, textScale) {
            LiveGuideMetrics(type.name.value / LiveGuideType.Web.name.value * textScale, type.monogram.value / LiveGuideType.Web.monogram.value * textScale)
        }
    }

internal enum class LiveGuideMark { None, Ringed, Lit }

@Composable
private fun LiveGuideMark.fill(rest: Color) = when (this) {
    LiveGuideMark.Lit -> Palette.text
    LiveGuideMark.Ringed -> Palette.raised.liftedFill(org.viptv.app.theme.LocalAccentVariant.current)
    LiveGuideMark.None -> rest
}

@Composable
private fun Modifier.guideTile(mark: LiveGuideMark, rest: Color): Modifier = clip(TileShape).background(mark.fill(rest))
    .then(if (mark == LiveGuideMark.Ringed) Modifier.border(focusRingWidth, focusRingColor, TileShape) else Modifier)

@Composable
internal fun LiveGuideHeader(start: Int, unit: Dp, channelWidth: Dp, modifier: Modifier = Modifier) {
    val type = LocalLiveGuideType.current
    Row(modifier.fillMaxWidth().heightIn(min = LiveGuideHeaderHeight), verticalAlignment = Alignment.CenterVertically) {
        Text("Channel", Modifier.width(channelWidth + LiveGuideColumnGap).padding(start = 12.dp), fontSize = type.ruler, lineHeight = type.rulerLine,
            fontWeight = FontWeight.SemiBold, color = Palette.secondary)
        Box(Modifier.weight(1f)) {
            repeat(LiveGuideSpan / 30) { index -> Text(liveTime(start + index * 30, period = index == 0), Modifier.offset(x = unit * index * 30),
                fontSize = type.ruler, lineHeight = type.rulerLine, color = Palette.secondary) }
        }
    }
}

@Composable
internal fun LiveGuideLogo(channel: LiveChannel, width: Dp = liveGuideMetrics.logoWidth, height: Dp = liveGuideMetrics.logoHeight,
    monogram: TextUnit = LocalLiveGuideType.current.monogram, fill: Color = Palette.raised) {
    Box(Modifier.size(width, height).clip(RoundedCornerShape(6.dp)).background(fill), contentAlignment = Alignment.Center) {
        val art = channel.card.logo ?: channel.card.landscape ?: channel.card.poster
        ImageWithFallback(art, null, Modifier.fillMaxSize(), Modifier.fillMaxSize().padding(4.dp)) {
            Text(liveChannelMonogram(channel.card.title) ?: "TV", fontSize = monogram, lineHeight = monogram * 1.2f,
                fontWeight = FontWeight.Bold, color = Palette.secondary, maxLines = 1)
        }
    }
}

@Composable
internal fun LiveGuideChannelCell(channel: LiveChannel, mark: LiveGuideMark, modifier: Modifier = Modifier, playing: Boolean = false,
    numberWidth: Dp = liveGuideMetrics.numberWidth, width: Dp = liveGuideMetrics.channelWidth, compact: Boolean = false, onClick: () -> Unit,
    trailing: @Composable RowScope.() -> Unit = {}) {
    val lit = mark == LiveGuideMark.Lit
    val type = LocalLiveGuideType.current
    val metrics = liveGuideMetrics
    if (compact) return LiveGuideCompactChannelCell(channel, mark, modifier, playing, width, onClick)
    val numberStyle = liveGuideNumberStyle(LocalTextStyle.current, type)
    OwnFocusTreatment {
        Row(modifier.width(width).height(LiveGuideRowHeight).guideTile(mark, Palette.surface)
            .pointerClickable(shape = TileShape, onClick = onClick).padding(horizontal = metrics.cellPadding),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(metrics.cellPadding)) {
            channel.number?.let {
                Text(it, Modifier.widthIn(min = numberWidth), style = numberStyle, maxLines = 1, softWrap = false,
                    color = when { playing -> if (lit) Color(0xFF1F5FA8) else TvGuidePlaying; lit -> LitSecondary; else -> Palette.secondary })
            }
            LiveGuideLogo(channel)
            LiveGuideChannelName(channel, lit, 1, Modifier.weight(1f))
            if (channel.favorite) FavouriteStar(true, metrics.star, if (lit) Palette.background else Palette.text)
            trailing()
        }
    }
}

@Composable
private fun LiveGuideChannelName(channel: LiveChannel, lit: Boolean, lines: Int, modifier: Modifier, star: (@Composable () -> Unit)? = null) {
    val type = LocalLiveGuideType.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val detail = channel.category?.takeIf { it.isNotBlank() }
        Text(channel.name, Modifier.readsInFull(lit && lines == 1), fontSize = type.name, lineHeight = type.nameLine, fontWeight = FontWeight.SemiBold,
            maxLines = lines, overflow = TextOverflow.Ellipsis,
            color = when { lit -> Palette.background; channel.isOffline() || channel.emptySlot -> Palette.tertiary; else -> Palette.text })
        val badges = channel.hasMetaBadges()
        if (star != null || badges || detail != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            star?.invoke()
            if (badges) LiveChannelMetaBadges(channel)
            else detail?.let { cat ->
                Text(cat, Modifier.readsInFull(lit), fontSize = type.meta, lineHeight = type.metaLine, color = if (lit) LitSecondary else Palette.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun LiveGuideCompactChannelCell(channel: LiveChannel, mark: LiveGuideMark, modifier: Modifier, playing: Boolean, width: Dp, onClick: () -> Unit) {
    val lit = mark == LiveGuideMark.Lit
    val type = LocalLiveGuideType.current
    val description = listOfNotNull(channel.number, channel.name).joinToString(" ")
    OwnFocusTreatment {
        Row(modifier.width(width).height(LiveGuideRowHeight).guideTile(mark, Palette.surface)
            .semantics { contentDescription = description }
            .pointerClickable(shape = TileShape, onClick = onClick).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                LiveGuideLogo(channel, 36.dp, 24.dp, 9.sp)
                channel.number?.let {
                    Text(it, fontSize = type.meta, lineHeight = type.metaLine, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false,
                        color = when { playing -> if (lit) Color(0xFF1F5FA8) else TvGuidePlaying; lit -> LitSecondary; else -> Palette.secondary })
                }
            }
            LiveGuideChannelName(channel, lit, 2, Modifier.weight(1f),
                star = if (channel.favorite) { { FavouriteStar(true, 11.dp, if (lit) Palette.background else Palette.accent) } } else null)
        }
    }
}

@Composable
internal fun LiveGuideProgrammeBlock(program: LiveProgram, mark: LiveGuideMark, onNow: Boolean, modifier: Modifier, clipped: Boolean = false,
    inset: Dp = 0.dp, onClick: () -> Unit) {
    val lit = mark == LiveGuideMark.Lit
    val type = LocalLiveGuideType.current
    OwnFocusTreatment {
        Column(modifier.guideTile(mark, if (onNow) Palette.raised else Palette.surface).pointerClickable(shape = TileShape, onClick = onClick)
            .padding(start = 12.dp + inset, end = 12.dp, top = 8.dp, bottom = 8.dp), verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (clipped) Text("‹", fontSize = type.title, lineHeight = type.titleLine, color = if (lit) LitSecondary else Palette.tertiary)
                Text(program.title, Modifier.weight(1f, false).readsInFull(lit), fontSize = type.title, lineHeight = type.titleLine, fontWeight = FontWeight.SemiBold,
                    color = if (lit) Palette.background else Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                program.flag?.let { LiveGuideFlag(it, lit) }
            }
            Text(liveTime(program.start), fontSize = type.time, lineHeight = type.timeLine, maxLines = 1, softWrap = false,
                color = if (lit) LitSecondary else Palette.secondary)
        }
    }
}

@Composable
internal fun LiveGuideLiveBlock(channel: LiveChannel, mark: LiveGuideMark, modifier: Modifier, inset: Dp = 0.dp, onClick: () -> Unit) {
    val lit = mark == LiveGuideMark.Lit
    val type = LocalLiveGuideType.current
    OwnFocusTreatment {
        BoxWithConstraints(modifier.guideTile(mark, Palette.surface).pointerClickable(shape = TileShape, onClick = onClick).padding(start = 14.dp + inset, end = 14.dp),
            contentAlignment = Alignment.CenterStart) {
            val measurer = rememberTextMeasurer()
            val density = LocalDensity.current
            val style = LocalTextStyle.current.merge(TextStyle(fontSize = type.live))
            val detail = channel.category?.takeIf { it.isNotBlank() }?.takeIf { category ->
                with(density) {
                    val gap = LiveBlockGap.roundToPx()
                    val needed = LiveBlockDot.roundToPx() + gap + measurer.measure("Live", style.merge(TextStyle(fontWeight = FontWeight.SemiBold))).size.width +
                        gap + measurer.measure("·", style).size.width + gap + minOf(measurer.measure(category, style).size.width, LiveBlockDetailMin.roundToPx())
                    needed <= constraints.maxWidth
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LiveBlockGap)) {
                if (!channel.emptySlot) {
                    Box(Modifier.size(LiveBlockDot).clip(CircleShape).background(LiveRed))
                    Text("Live", fontSize = type.live, fontWeight = FontWeight.SemiBold, color = if (lit) Palette.background else Palette.text, maxLines = 1, softWrap = false)
                    detail?.let {
                        Text("·", fontSize = type.live, color = if (lit) LitSecondary else Palette.tertiary)
                        Text(it, Modifier.readsInFull(lit), fontSize = type.live, color = if (lit) LitSecondary else Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else {
                    Text(LiveNothingScheduled, Modifier.readsInFull(lit), fontSize = type.live, color = if (lit) LitSecondary else Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun LiveGuideFlag(flag: String, lit: Boolean) {
    Row(Modifier.border(1.dp, if (lit) LitSecondary else Palette.surface3, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        if (flag == "LIVE") Box(Modifier.size(5.dp).background(LiveRed, CircleShape))
        val type = LocalLiveGuideType.current
        Text(flag, fontSize = type.flag, lineHeight = type.flagLine, fontWeight = FontWeight.Bold, color = if (lit) Palette.background else Palette.text, letterSpacing = .3.sp)
    }
}
