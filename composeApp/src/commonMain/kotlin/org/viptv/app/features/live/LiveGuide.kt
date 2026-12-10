package org.viptv.app.features.live

import androidx.compose.ui.text.style.TextOverflow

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
internal fun LiveGuide(channels: List<LiveChannel>, start: Int, now: Int?,
    select: (LiveChannel, LiveProgram?) -> Unit, watch: (LiveChannel) -> Unit,
    first: FocusRequester? = null, up: FocusRequester? = null, more: (() -> Unit)? = null, busy: Boolean = false,
    restore: PageRestoreState = rememberPageRestore("live"), pageError: String? = null) {
    val rows = rememberLazyListState()
    val entrance = rememberListEntrance(channels.isNotEmpty())
    AutomaticPage(channels.size, busy, more) { rows.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
    val anchored = restore.landing(channels.size) { channels[it].key() }
    PageRestore(rows, restore, claimOnEntry = false, target = { restore.landing(channels.size) { channels[it].key() } })
    val span = 150
    BoxWithConstraints(Modifier.fillMaxWidth().clipToBounds()) {
        val channelWidth = 192.dp
        val gap = 8.dp
        val unit = (maxWidth - channelWidth - gap) / span
        val firstChannel = channels.firstOrNull()
        val rowHeight = 56.dp
        val headerHeight = 34.dp
        val spacing = 6.dp
        val programGap = gap / 2
        val minimumMinutes = liveGuideMinimumMinutes(unit, programGap)
        val initialProgram = firstChannel?.let { liveGuideSlots(it.programs, start, span, minimumMinutes).initial(now) }?.program
        Column {
            Row(Modifier.fillMaxWidth().heightIn(min = headerHeight)) {
                Spacer(Modifier.width(channelWidth + gap))
                Box(Modifier.weight(1f)) {
                    repeat(5) { index -> Text(liveTime(start + index * 30, period = index == 0), Modifier.offset(x = unit * index * 30),
                        fontSize = 12.sp, lineHeight = 16.sp, color = Palette.secondary) }
                }
            }
            LazyColumn(state = rows, verticalArrangement = Arrangement.spacedBy(spacing)) {
                itemsIndexed(channels, key = { _, channel -> channel.key() }) { index, channel ->
                    val key = channel.key()
                    val row = anchored == index
                    val slots = liveGuideSlots(channel.programs, start, span, minimumMinutes)
                    val initial = slots.initial(now)
                    Row(horizontalArrangement = Arrangement.spacedBy(gap), modifier = Modifier.listItemEntrance(index, entrance.animate)) {
                        Row(Modifier.width(channelWidth).heightIn(min = rowHeight).clip(RoundedCornerShape(8.dp))
                            .background(Palette.surface).pointerClickable(shape = RoundedCornerShape(8.dp)) { restore.mark(key, index); watch(channel) }.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            channel.number?.let { Text(it, fontSize = 12.sp, color = Palette.secondary) }
                            Text(channel.name, Modifier.weight(1f, fill = false), fontSize = 14.sp, lineHeight = 18.sp,
                                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Box(Modifier.weight(1f).heightIn(min = rowHeight).clipToBounds()) {
                            slots.forEachIndexed { position, slot ->
                                key(slot.program.id) {
                                    LiveProgramCell(slot.program,
                                        Modifier.offset(x = unit * (slot.begin - start)).width((unit * (slot.end - slot.begin) - programGap).coerceAtLeast(1.dp)).fillMaxHeight()
                                            .then(if (first != null && channel == firstChannel && slot.program == initialProgram) Modifier.focusRequester(first) else Modifier)
                                            .focusProperties {
                                                if (up != null && channel == firstChannel) this.up = up
                                                // A row ends at its last programme: Compose's 2D search would otherwise leave the row diagonally.
                                                if (position == slots.lastIndex) this.right = FocusRequester.Cancel
                                            }
                                            .pageAnchor(restore, key, index, row && slot.program == initial?.program),
                                        { restore.mark(key, index); select(channel, slot.program) },
                                        { restore.mark(key, index); select(channel, slot.program) })
                                }
                            }
                        }
                    }
                }
                if (channels.isNotEmpty() && !busy && pageError != null) item(key = "footer") {
                    ListEndFooter(failed = true, retry = more, noun = "channels", modifier = Modifier.fillMaxWidth())
                } else if (channels.isNotEmpty() && busy) item(key = "footer") {
                    ListEndFooter(loading = true, noun = "channels", modifier = Modifier.fillMaxWidth())
                } else if (channels.isNotEmpty() && !busy && pageError == null && more == null) item(key = "footer") {
                    ListEndFooter(ended = true, noun = "channels", modifier = Modifier.fillMaxWidth())
                }
            }
        }
        if (now != null && now in start until start + span) {
            val x = channelWidth + gap + unit * (now - start)
            val bodyHeight = ((rowHeight + spacing) * channels.size - spacing).coerceAtLeast(0.dp)
            val markerHeight = minOf(bodyHeight, (maxHeight - headerHeight).coerceAtLeast(0.dp))
            Box(Modifier.offset(x = x, y = headerHeight).width(2.dp).height(markerHeight).background(Palette.danger))
        }
    }
}
