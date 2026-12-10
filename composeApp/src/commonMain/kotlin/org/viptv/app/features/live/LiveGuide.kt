package org.viptv.app.features.live

import org.viptv.app.components.LiveRed
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.AutomaticPage
import org.viptv.app.components.ListEndFooter
import org.viptv.app.components.PageRestore
import org.viptv.app.components.PageRestoreState
import org.viptv.app.components.pageAnchor
import org.viptv.app.components.rememberPageRestore
import org.viptv.app.components.listItemEntrance
import org.viptv.app.components.rememberListEntrance
import org.viptv.app.theme.Palette
import org.viptv.app.components.pointerClickable

@Composable
internal fun LiveGuide(channels: List<LiveChannel>, start: Int, now: Int?, television: Boolean, scale: Float,
    select: (LiveChannel, LiveProgram?) -> Unit, watch: (LiveChannel) -> Unit,
    first: FocusRequester? = null, up: FocusRequester? = null, more: (() -> Unit)? = null, busy: Boolean = false,
    restore: PageRestoreState = rememberPageRestore("live"), pageError: String? = null) {
    val rows = rememberLazyListState()
    val entrance = rememberListEntrance(channels.isNotEmpty())
    AutomaticPage(channels.size, busy, more) { rows.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
    val anchored = restore.landing(channels.size) { channels[it].key() }
    PageRestore(rows, restore, claimOnEntry = television, target = { restore.landing(channels.size) { channels[it].key() } })
    val span = if (television) 120 else 150
    BoxWithConstraints(Modifier.fillMaxWidth().clipToBounds()) {
        val channelWidth = if (television) 300.dp * scale else 192.dp
        val numberWidth = liveGuideNumberWidth(channels, television, scale)
        val gap = (if (television) 28 else 8).dp * scale
        val unit = (maxWidth - channelWidth - gap + if (television) 4.dp * scale else 0.dp) / span
        val firstChannel = channels.firstOrNull()
        val rowHeight = if (television) 72.dp * scale else 56.dp
        val headerHeight = (if (television) 44 else 34).dp * scale
        val spacing = (if (television) 8 else 6).dp * scale
        val programGap = if (television) 8.dp * scale else gap / 2
        val minimumMinutes = liveGuideMinimumMinutes(television, scale, unit, programGap)
        val initialProgram = firstChannel?.let { liveGuideSlots(it.programs, start, span, minimumMinutes).initial(now) }?.program
        Column {
            Row(Modifier.fillMaxWidth().heightIn(min = headerHeight)) {
                Spacer(Modifier.width(channelWidth + gap))
                Box(Modifier.weight(1f)) {
                    repeat(if (television) 4 else 5) { index -> Text(liveTime(start + index * 30, period = index == 0), Modifier.offset(x = unit * index * 30 - if (television) 4.dp * scale else 0.dp),
                        fontSize = (if (television) 20 * scale else 12f).sp,
                        lineHeight = (if (television) 24 * scale else 16f).sp, color = Palette.secondary,
                        fontWeight = if (television) FontWeight.SemiBold else FontWeight.Normal) }
                }
            }
            LazyColumn(state = rows, verticalArrangement = Arrangement.spacedBy(spacing)) {
                itemsIndexed(channels, key = { _, channel -> channel.key() }) { index, channel ->
                    val key = channel.key()
                    val row = anchored == index
                    val slots = liveGuideSlots(channel.programs, start, span, minimumMinutes)
                    val initial = slots.initial(now)
                    Row(horizontalArrangement = Arrangement.spacedBy(gap), modifier = Modifier.listItemEntrance(index, entrance.animate)) {
                        if (television) TvLiveChannelLabel(channel, scale, numberWidth,
                            if (channel == firstChannel && initialProgram == null) first else null,
                            if (channel == firstChannel) up else null,
                            Modifier.pageAnchor(restore, key, index, row && initial == null),
                            { restore.mark(key, index); select(channel, channel.current(now)) },
                            { restore.mark(key, index); watch(channel) })
                        else
                        Row(Modifier.width(channelWidth).heightIn(min = rowHeight).clip(RoundedCornerShape(8.dp * scale))
                            .background(Palette.surface).pointerClickable(shape = RoundedCornerShape(8.dp * scale)) { restore.mark(key, index); watch(channel) }.padding(horizontal = (if (television) 18 else 12).dp * scale),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                            channel.number?.let { Text(it, fontSize = (if (television) 20 * scale else 12f).sp, color = Palette.secondary) }
                            Text(channel.name, Modifier.weight(1f, fill = false), fontSize = (if (television) 26 * scale else 14f).sp, lineHeight = (if (television) 32 * scale else 18f).sp,
                                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Box(Modifier.weight(1f).heightIn(min = rowHeight).clipToBounds()) {
                            slots.forEachIndexed { position, slot ->
                                key(slot.program.id) {
                                    LiveProgramCell(slot.program, now, start, television, scale,
                                        Modifier.offset(x = unit * (slot.begin - start)).width((unit * (slot.end - slot.begin) - programGap).coerceAtLeast(1.dp)).fillMaxHeight()
                                            .then(if (first != null && channel == firstChannel && slot.program == initialProgram) Modifier.focusRequester(first) else Modifier)
                                            .focusProperties {
                                                if (up != null && channel == firstChannel) this.up = up
                                                // A row ends at its last programme: Compose's 2D search would otherwise leave the row diagonally.
                                                if (position == slots.lastIndex) this.right = FocusRequester.Cancel
                                            }
                                            .pageAnchor(restore, key, index, row && slot.program == initial?.program),
                                        { restore.mark(key, index); select(channel, slot.program) },
                                        { restore.mark(key, index); if (television) watch(channel) else select(channel, slot.program) })
                                }
                            }
                        }
                    }
                }
                if (channels.isNotEmpty() && !busy && pageError != null) item(key = "footer") {
                    ListEndFooter(failed = true, retry = more, noun = "channels", modifier = Modifier.fillMaxWidth(), television = television, scale = scale)
                } else if (channels.isNotEmpty() && busy) item(key = "footer") {
                    ListEndFooter(loading = true, noun = "channels", modifier = Modifier.fillMaxWidth(), television = television, scale = scale)
                } else if (channels.isNotEmpty() && !busy && pageError == null && more == null) item(key = "footer") {
                    ListEndFooter(ended = true, noun = "channels", modifier = Modifier.fillMaxWidth(), television = television, scale = scale)
                }
            }
        }
        if (now != null && now in start until start + span) {
            val x = channelWidth + gap + unit * (now - start) - if (television) 5.dp * scale else 0.dp
            val bodyHeight = ((rowHeight + spacing) * channels.size - spacing).coerceAtLeast(0.dp)
            val markerTop = if (television) headerHeight - 10.dp * scale else headerHeight
            val markerHeight = minOf(bodyHeight + if (television) 12.dp * scale else 0.dp,
                (maxHeight - markerTop).coerceAtLeast(0.dp))
            val color = if (television) LiveRed else Palette.danger
            Box(Modifier.offset(x = x, y = markerTop).width(2.dp * scale).height(markerHeight).background(color))
            if (television) Box(Modifier.offset(x = x - 5.dp * scale, y = headerHeight - 16.dp * scale)
                .size(12.dp * scale).background(color, CircleShape))
        }
    }
}
