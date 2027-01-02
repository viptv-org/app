package org.viptv.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.LiveRed
import org.viptv.app.components.pointerClickable
import org.viptv.app.features.live.LiveChannelLogo
import org.viptv.app.features.live.LiveSurfChannel
import org.viptv.app.features.live.liveBannerNow
import org.viptv.app.features.live.liveTimeAt
import org.viptv.app.theme.Palette
import org.viptv.app.theme.viptvDisplayFamily
import org.viptv.engine.wire.LiveProgram

@Composable
internal fun LivePlayerBanner(
    channel: LiveSurfChannel?,
    last: LiveSurfChannel?,
    programs: List<LiveProgram>,
    nowMillis: Long,
    phone: Boolean,
    unplayable: Boolean = false,
    onLast: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (channel == null) {
        Row(
            modifier = modifier.padding(bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LiveIndicatorPill()
        }
        return
    }
    val now = liveBannerNow(programs, nowMillis)
    val detail = channel.channel.group_name?.takeIf { it.isNotBlank() }
    val display = viptvDisplayFamily()
    if (phone) {
        Row(
            modifier = modifier.fillMaxWidth().padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                LiveChannelLogo(channel, 52.dp, 34.dp, 6.dp, 4.dp, 12.sp)
                Text("${channel.number}", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Palette.secondary, maxLines = 1, style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LiveIndicatorPill()
                    Text(channel.name, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    detail?.let { Text(it, fontSize = 12.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    Spacer(Modifier.weight(1f))
                    Text(liveTimeAt(nowMillis, true), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Palette.secondary, maxLines = 1, style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"))
                }
                val program = now.program
                if (program != null) {
                    Text(program.title, fontSize = 16.sp, fontFamily = display, fontWeight = FontWeight.Bold, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (unplayable) Text("Can't play this channel", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Palette.danger, maxLines = 1)
                    else LiveProgrammeProgressRow(program, now.endMillis, nowMillis, compact = true)
                } else if (unplayable) {
                    Text("Can't play this channel", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Palette.danger, maxLines = 1)
                }
                now.next?.let { next ->
                    Text("Next ${liveTimeAt(next.start_millis, false)}  ${next.title}", fontSize = 12.sp, color = Palette.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        return
    }
    Row(
        modifier = modifier.fillMaxWidth().padding(bottom = 12.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "${channel.number}",
                fontSize = 30.sp,
                lineHeight = 34.sp,
                fontFamily = display,
                fontWeight = FontWeight.ExtraBold,
                color = Palette.text,
                maxLines = 1,
                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
            )
            LiveChannelLogo(channel, 92.dp, 58.dp, 8.dp, 8.dp, 16.sp)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LiveIndicatorPill()
                Text(
                    channel.name,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = Palette.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                detail?.let {
                    Text(it, fontSize = 14.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            val program = now.program
            if (program != null) {
                Text(
                    program.title,
                    fontSize = 24.sp,
                    lineHeight = 28.sp,
                    fontFamily = display,
                    fontWeight = FontWeight.ExtraBold,
                    color = Palette.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (unplayable) Text("Can't play this channel", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Palette.danger, maxLines = 1)
                else LiveProgrammeProgressRow(program, now.endMillis, nowMillis, compact = false)
            } else {
                if (unplayable) Text("Can't play this channel", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Palette.danger, maxLines = 1)
                else detail?.let { Text("Live · $it", fontSize = 14.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            now.next?.let { next ->
                Text(
                    "Next ${liveTimeAt(next.start_millis, false)}   ${next.title}",
                    fontSize = 13.sp,
                    color = Palette.tertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Column(
            Modifier.widthIn(max = 260.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                liveTimeAt(nowMillis, true),
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = Palette.text,
                maxLines = 1,
                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
            )
            last?.let { previous ->
                val pillShape = RoundedCornerShape(50)
                val pillModifier = Modifier
                    .clip(pillShape)
                    .background(Color.White.copy(alpha = 0.14f))
                    .then(if (onLast != null) Modifier.pointerClickable(shape = pillShape, onClick = onLast) else Modifier)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                Row(
                    pillModifier,
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("↺", fontSize = 13.sp, color = Palette.secondary)
                    Text(
                        "Last ${previous.number} ${previous.name}",
                        fontSize = 12.sp,
                        color = Palette.body,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun LiveIndicatorPill() {
    Row(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(horizontal = 7.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(6.dp).background(LiveRed, CircleShape))
        Text("LIVE", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Palette.text, maxLines = 1)
    }
}

@Composable
private fun LiveProgrammeProgressRow(program: LiveProgram, endMillis: Long, nowMillis: Long, compact: Boolean) {
    val span = (endMillis - program.start_millis).coerceAtLeast(1)
    val fraction = ((nowMillis - program.start_millis).toFloat() / span).coerceIn(0f, 1f)
    val left = ((endMillis - nowMillis) / 60_000).coerceAtLeast(1)
    val fontSize = if (compact) 11.sp else 13.sp
    val barHeight: Dp = if (compact) 3.dp else 4.dp
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp)) {
        Text(liveTimeAt(program.start_millis, false), fontSize = fontSize, color = Palette.secondary, maxLines = 1, style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"))
        Box(
            Modifier
                .weight(1f, fill = false)
                .widthIn(min = if (compact) 64.dp else 120.dp, max = if (compact) 180.dp else 380.dp)
                .fillMaxWidth()
                .height(barHeight)
                .clip(RoundedCornerShape(barHeight))
                .background(Color.White.copy(alpha = 0.22f)),
        ) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(Palette.text))
        }
        Text(liveTimeAt(program.end_millis, false), fontSize = fontSize, color = Palette.secondary, maxLines = 1, style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"))
        Text("$left min left", fontSize = fontSize, color = Palette.secondary, maxLines = 1, style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"))
    }
}
