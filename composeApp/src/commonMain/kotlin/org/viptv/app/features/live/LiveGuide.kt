package org.viptv.app.features.live

import org.viptv.app.components.rememberPageListState
import androidx.compose.ui.text.style.TextOverflow

import org.viptv.app.components.LiveRed
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.composables.icons.lucide.Layers
import com.composables.icons.lucide.Lucide
import org.viptv.app.components.AccessibleIconButton
import org.viptv.app.components.AutomaticPage
import org.viptv.app.components.ListEndFooter
import org.viptv.app.components.PageRestore
import org.viptv.app.components.PageRestoreState
import org.viptv.app.components.frameDelay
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
    restore: PageRestoreState = rememberPageRestore("live"), pageError: String? = null,
    guidesWanted: (List<LiveChannel>) -> Unit = {}, chooseSources: ((LiveChannel) -> Unit)? = null,
    selectedChannelKey: String? = null, selectedProgramId: String? = null) {
    val rows = rememberPageListState()
    val entrance = rememberListEntrance(channels.isNotEmpty())
    AutomaticPage(channels.size, busy, more) { rows.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
    val anchored = restore.landing(channels.size) { channels[it].key() }
    PageRestore(rows, restore, claimOnEntry = false, target = { restore.landing(channels.size) { channels[it].key() } })
    val firstVisible by remember { derivedStateOf { rows.firstVisibleItemIndex } }
    val visibleCount by remember { derivedStateOf { rows.layoutInfo.visibleItemsInfo.size.coerceAtLeast(16) } }
    val scrolling by remember { derivedStateOf { rows.isScrollInProgress } }
    val channelKeys = remember(channels) { channels.map(LiveChannel::key) }
    val currentChannels by rememberUpdatedState(channels)
    LaunchedEffect(channelKeys, firstVisible, visibleCount, scrolling) {
        if (scrolling || channelKeys.isEmpty()) return@LaunchedEffect
        val from = (firstVisible - 4).coerceAtLeast(0)
        val to = (firstVisible + visibleCount + 40).coerceAtMost(currentChannels.size)
        if (to > from) {
            frameDelay(60)
            guidesWanted(currentChannels.subList(from, to))
        }
    }
    val span = 150
    BoxWithConstraints(Modifier.fillMaxWidth().clipToBounds()) {
        val channelWidth = if (maxWidth >= 840.dp) 276.dp else 216.dp
        val gap = 8.dp
        val unit = (maxWidth - channelWidth - gap) / span
        val firstChannel = channels.firstOrNull()
        val rowHeight = 60.dp
        val headerHeight = 34.dp
        val spacing = 6.dp
        val programGap = gap / 2
        val minimumMinutes = liveGuideMinimumMinutes(unit, programGap)
        val initialProgram = firstChannel?.let { liveGuideSlots(it.programs, start, span, minimumMinutes).initial(now) }?.program
        Column {
            Row(Modifier.fillMaxWidth().heightIn(min = headerHeight), verticalAlignment = Alignment.CenterVertically) {
                Text("Channel", Modifier.width(channelWidth + gap).padding(start = 12.dp), fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, color = Palette.secondary)
                Box(Modifier.weight(1f)) {
                    repeat(5) { index -> Text(liveTime(start + index * 30, period = index == 0), Modifier.offset(x = unit * index * 30),
                        fontSize = 12.sp, lineHeight = 16.sp, color = Palette.secondary) }
                }
            }
            LazyColumn(state = rows, verticalArrangement = Arrangement.spacedBy(spacing)) {
                itemsIndexed(channels, key = { _, channel -> channel.key() }) { index, channel ->
                    val key = channel.key()
                    val row = anchored == index
                    val isSelectedChannel = key == selectedChannelKey
                    val slots = liveGuideSlots(channel.programs, start, span, minimumMinutes)
                    val initial = slots.initial(now)
                    val tileShape = RoundedCornerShape(8.dp)
                    Row(horizontalArrangement = Arrangement.spacedBy(gap), modifier = Modifier.listItemEntrance(index, entrance.animate)) {
                        Row(Modifier.width(channelWidth).height(rowHeight).clip(tileShape)
                            .background(if (isSelectedChannel) Palette.raised else Palette.surface)
                            .then(if (isSelectedChannel) Modifier.border(1.5.dp, Palette.accent, tileShape) else Modifier)
                            .pointerClickable(shape = tileShape) {
                                restore.mark(key, index)
                                if (isSelectedChannel) watch(channel)
                                else select(channel, channel.current(now))
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            channel.number?.let {
                                Text(it, Modifier.widthIn(min = 28.dp), fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Palette.secondary, maxLines = 1)
                            }
                            DesktopGuideLogo(channel)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(channel.name, fontSize = 13.sp, lineHeight = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (channel.isOffline()) Palette.tertiary else Palette.text,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (channel.hasMetaBadges()) {
                                    LiveChannelMetaBadges(channel)
                                } else channel.category?.takeIf { it.isNotBlank() }?.let { cat ->
                                    Text(cat, fontSize = 10.sp, lineHeight = 13.sp, color = Palette.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            if (chooseSources != null && (channel.sourceCount ?: 0L) > 1L) {
                                AccessibleIconButton(
                                    Lucide.Layers,
                                    "Choose stream for ${channel.name}",
                                    { restore.mark(key, index); chooseSources(channel) },
                                    iconSize = 15.dp,
                                    tint = Palette.secondary,
                                    wash = null,
                                )
                            }
                        }
                        Box(Modifier.weight(1f).height(rowHeight).clipToBounds()) {
                            if (slots.isEmpty()) {
                                DesktopGuideLiveBlock(
                                    channel = channel,
                                    selected = isSelectedChannel,
                                    modifier = Modifier.fillMaxSize().pageAnchor(restore, key, index, row),
                                    onClick = {
                                        restore.mark(key, index)
                                        if (isSelectedChannel) watch(channel)
                                        else select(channel, null)
                                    },
                                )
                            } else {
                                slots.forEachIndexed { position, slot ->
                                    key(slot.program.id) {
                                        val isOnNow = now != null && now in slot.program.start until slot.program.end
                                        val isSelectedProgram = isSelectedChannel && selectedProgramId == slot.program.id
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
                                            {
                                                restore.mark(key, index)
                                                if (isOnNow && isSelectedProgram) watch(channel)
                                                else select(channel, slot.program)
                                            },
                                            selected = isSelectedProgram)
                                    }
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

@Composable
private fun DesktopGuideLogo(channel: LiveChannel) {
    Box(
        Modifier.size(44.dp, 32.dp).clip(RoundedCornerShape(6.dp)).background(Palette.raised),
        contentAlignment = Alignment.Center,
    ) {
        val art = channel.card.logo ?: channel.card.landscape ?: channel.card.poster
        if (art != null) {
            AsyncImage(art, null, Modifier.fillMaxSize().padding(4.dp), contentScale = ContentScale.Fit)
        } else {
            Text(
                liveChannelMonogram(channel.card.title) ?: "TV",
                fontSize = 11.sp,
                lineHeight = 13.sp,
                fontWeight = FontWeight.Bold,
                color = Palette.secondary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun DesktopGuideLiveBlock(channel: LiveChannel, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier
            .clip(shape)
            .background(if (selected) Palette.raised else Palette.surface)
            .then(if (selected) Modifier.border(1.5.dp, Palette.accent, shape) else Modifier)
            .pointerClickable(onClick = onClick, shape = shape)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!channel.emptySlot) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(LiveRed))
            Text("Live", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Palette.text, maxLines = 1)
            channel.category?.takeIf { it.isNotBlank() }?.let {
                Text("·", fontSize = 13.sp, color = Palette.tertiary)
                Text(it, fontSize = 13.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else {
            Text(LiveNothingScheduled, fontSize = 13.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
