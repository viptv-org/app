package org.viptv.app.features.live

import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.AutomaticPage
import org.viptv.app.components.ListEndFooter
import org.viptv.app.components.PageRestore
import org.viptv.app.components.pageAnchor
import org.viptv.app.components.rememberPageRestore
import org.viptv.app.components.frameDelay
import org.viptv.app.components.listItemEntrance
import org.viptv.app.components.rememberListEntrance
import org.viptv.app.theme.Palette
import org.viptv.app.components.TextButton

@Composable
fun LiveScreen(channels: List<LiveChannel>, television: Boolean, start: Int?, now: Int?, watch: (LiveChannel) -> Unit, groupLabels: Map<String, String> = emptyMap(),
    groupChanged: ((String?) -> Unit)? = null, guideRequested: (LiveChannel) -> Unit = {}, more: (() -> Unit)? = null, busy: Boolean = false, favoriteChanged: ((LiveChannel) -> Unit)? = null,
    favoritesOnly: Boolean = false, favoritesFilter: (() -> Unit)? = null, sources: Map<String, String> = emptyMap(), selectedSource: String? = null,
    sourceChanged: ((String?) -> Unit)? = null, spread: LiveSpread = LiveSpread.Channels,
    noChannelsReason: String? = null, noChannelsRetry: (() -> Unit)? = null, sourceIntegrations: (() -> Unit)? = null,
    statusNotice: String? = null, noticeRetry: (() -> Unit)? = null, pageError: String? = null,
    search: String = "", searchChanged: ((String) -> Unit)? = null, recent: List<String> = emptyList(), playing: LiveChannel? = null,
    recentChannels: List<LiveChannel> = emptyList(), recentWanted: () -> Unit = {},
    guidesWanted: (List<LiveChannel>) -> Unit = {}, video: (@Composable (Modifier) -> Unit)? = null, resume: () -> Unit = {},
    organize: (() -> Unit)? = null, modeSummary: LiveModeSummary? = null,
    chooseSources: ((LiveChannel) -> Unit)? = null, group: String? = null) {
    val restore = rememberPageRestore("live")
<<<<<<< HEAD
    if (television) { TvLiveScreen(channels, now, watch, groupLabels = groupLabels, groupChanged = groupChanged, group = group, more = more, busy = busy, favoriteChanged = favoriteChanged, favoritesOnly = favoritesOnly, favoritesFilter = favoritesFilter, sources = sources, selectedSource = selectedSource, sourceChanged = sourceChanged, spread = spread, noChannelsReason = noChannelsReason, noChannelsRetry = noChannelsRetry, sourceIntegrations = sourceIntegrations, search = search, searchChanged = searchChanged, recent = recent, recentChannels = recentChannels, recentWanted = recentWanted, playing = playing, guidesWanted = guidesWanted, pageError = pageError, restore = restore, video = video, resume = resume, organize = organize, modeSummary = modeSummary); return }
    var fullGuide by remember { mutableStateOf(false) }
    var category by rememberLiveCategory(groupChanged != null, group, selectedSource)
    var selected by remember { mutableStateOf(channels.firstOrNull()) }
    var selectedProgram by remember { mutableStateOf<LiveProgram?>(null) }
    val draft = searchChanged?.let { rememberLiveSearchDraft(search, it) }
    val typing = draft?.typing == true
    val visible = channels.filter { (!favoritesOnly || it.favorite) && (groupChanged != null || category == AllGroups || (it.groupId ?: it.category) == category) && draft?.matches(it) != false }
    val entrance = rememberListEntrance(visible.isNotEmpty())
    LaunchedEffect(category, favoritesOnly, channels) {
        selected = visible.find { it.id == selected?.id && it.connectionId == selected?.connectionId } ?: visible.firstOrNull()
        selectedProgram = selected?.programs?.find { it.id == selectedProgram?.id } ?: selected?.current(now)
    }
    LaunchedEffect(selected?.id) { selected?.let(guideRequested) }
    val channelList = rememberPageListState()
    val anchored = restore.anchor(visible.size) { visible[it].key() }
    AutomaticPage(visible.size, busy, more) { channelList.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
=======
    if (television) { TvLiveScreen(channels, now, watch, groupLabels = groupLabels, groupChanged = groupChanged, group = group, more = more, busy = busy, favoriteChanged = favoriteChanged, favoritesOnly = favoritesOnly, favoritesFilter = favoritesFilter, sources = sources, selectedSource = selectedSource, sourceChanged = sourceChanged, spread = spread, noChannelsReason = noChannelsReason, noChannelsRetry = noChannelsRetry, sourceIntegrations = sourceIntegrations, statusNotice = statusNotice, noticeRetry = noticeRetry, search = search, searchChanged = searchChanged, recent = recent, recentChannels = recentChannels, recentWanted = recentWanted, playing = playing, guidesWanted = guidesWanted, pageError = pageError, restore = restore, video = video, resume = resume, organize = organize, modeSummary = modeSummary, chooseSources = chooseSources); return }
>>>>>>> origin/edge
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val phone = maxWidth < 640.dp || maxHeight < 500.dp
        if (phone) {
            PhoneLiveScreen(
                channels = channels,
                start = start,
                now = now,
                watch = watch,
                groupLabels = groupLabels,
                groupChanged = groupChanged,
                group = group,
                more = more,
                busy = busy,
                favoriteChanged = favoriteChanged,
                favoritesOnly = favoritesOnly,
                favoritesFilter = favoritesFilter,
                sources = sources,
                selectedSource = selectedSource,
                sourceChanged = sourceChanged,
                spread = spread,
                noChannelsReason = noChannelsReason,
                noChannelsRetry = noChannelsRetry,
                sourceIntegrations = sourceIntegrations,
                statusNotice = statusNotice,
                noticeRetry = noticeRetry,
                pageError = pageError,
                search = search,
                searchChanged = searchChanged,
                recent = recent,
                recentChannels = recentChannels,
                recentWanted = recentWanted,
                playing = playing,
                guidesWanted = guidesWanted,
                organize = organize,
                modeSummary = modeSummary,
                chooseSources = chooseSources,
                restore = restore,
            )
            return@BoxWithConstraints
        }
        var fullGuide by remember { mutableStateOf(false) }
        var category by rememberLiveCategory(groupChanged != null, group, selectedSource)
        var selected by remember { mutableStateOf(channels.firstOrNull()) }
        var selectedProgram by remember { mutableStateOf<LiveProgram?>(null) }
        val draft = searchChanged?.let { rememberLiveSearchDraft(search, it) }
        val typing = draft?.typing == true
        val visible = channels.filter { (!favoritesOnly || it.favorite) && (groupChanged != null || category == AllGroups || (it.groupId ?: it.category) == category) && draft?.matches(it) != false }
        val entrance = rememberListEntrance(visible.isNotEmpty())
        LaunchedEffect(category, favoritesOnly, channels) {
            selected = visible.find { it.id == selected?.id && it.connectionId == selected?.connectionId } ?: visible.firstOrNull()
            selectedProgram = selected?.programs?.find { it.id == selectedProgram?.id } ?: selected?.current(now)
        }
        val channelList = rememberLazyListState()
        val anchored = restore.anchor(visible.size) { visible[it].key() }
        AutomaticPage(visible.size, busy, more) { channelList.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
        val firstVisible by remember { derivedStateOf { channelList.firstVisibleItemIndex } }
        val visibleCount by remember { derivedStateOf { channelList.layoutInfo.visibleItemsInfo.size.coerceAtLeast(12) } }
        val scrolling by remember { derivedStateOf { channelList.isScrollInProgress } }
        val visibleKeys = remember(visible) { visible.map(LiveChannel::key) }
        val currentVisible by rememberUpdatedState(visible)
        LaunchedEffect(start, visibleKeys, firstVisible, visibleCount, scrolling) {
            if (start != null || scrolling || visibleKeys.isEmpty()) return@LaunchedEffect
            val from = (firstVisible - 3).coerceAtLeast(0)
            val to = (firstVisible + visibleCount + 24).coerceAtMost(currentVisible.size)
            if (to > from) {
                frameDelay(60)
                guidesWanted(currentVisible.subList(from, to))
            }
        }
        val gutter = 40.dp
        val groups = liveCategoryChips(if (groupLabels.isNotEmpty()) groupLabels else channels.mapNotNull { it.category }.distinct().associateWith { it }, category, channels)
        val chooseGroup: (String?) -> Unit = { category = it ?: AllGroups; groupChanged?.invoke(it) }
        val reset: () -> Unit = { chooseGroup(null) }
        val chipsOnly = spread.showsChannelRows()
        val organizeForBar = organize.takeIf { !chipsOnly }
        val hasFilters = if (chipsOnly) (sourceChanged != null && sources.size > 1) || organizeForBar != null
            else groups.isNotEmpty() || favoritesFilter != null || (sourceChanged != null && sources.size > 1) || organizeForBar != null
        val searchable = draft != null && (spread == LiveSpread.Channels || spread == LiveSpread.Filtered)
        Column(Modifier.fillMaxSize().padding(horizontal = gutter, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (!chipsOnly) modeSummary?.subtitle?.let { subtitle ->
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Palette.surface)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (modeSummary.isLineup || modeSummary.isCombined) {
                            Box(Modifier.size(7.dp).clip(CircleShape).background(Palette.accent))
                        }
                        Text(
                            subtitle,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (modeSummary.isLineup) Palette.text else Palette.secondary,
                        )
                    }
                }
            }
            if (searchable) draft?.let { LiveSearchField(it, maxWidth = true) }
            if (hasFilters) LiveFilters(if (chipsOnly) emptyMap() else groups, if (chipsOnly) null else category.takeUnless { it == AllGroups }, chooseGroup,
                favoritesOnly, if (chipsOnly) null else favoritesFilter, reset,
                sources, selectedSource, sourceChanged, organize = organizeForBar, gutter = gutter)
            statusNotice?.let { message ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(message, Modifier.weight(1f), color = Palette.secondary, fontSize = 15.sp)
                    noticeRetry?.let { retry -> TextButton(retry, enabled = !busy) { Text("Retry") } }
                }
            }
            if (!fullGuide) selected?.let { channel -> LivePreview(channel, selectedProgram ?: channel.current(now), now, false,
                { watch(channel) }, favoriteChanged?.let { save -> { save(channel) } }, if (start != null) ({ fullGuide = true }) else null,
                chooseSources = chooseSources?.let { pick -> { pick(channel) } }) }
            if (fullGuide) TextButton(onClick = { fullGuide = false }) { Text("Show preview") }
            if (visible.isEmpty() && (spread == LiveSpread.Loading || typing)) {
                Box(Modifier.weight(1f)) { LiveChannelSkeletons(false, 1f, false) }
            } else if (visible.isEmpty() && spread == LiveSpread.NoChannels) {
                LiveNoChannels(false, 1f, false, noChannelsReason, noChannelsRetry, sourceIntegrations)
            } else if (visible.isEmpty() && spread == LiveSpread.Failed) {
                LiveLoadFailed(false, 1f, false, noChannelsReason, noChannelsRetry, sourceIntegrations)
            } else if (visible.isEmpty() && search.isNotBlank() && draft != null) {
                Box(Modifier.weight(1f)) { LiveSearchEmpty(false, 1f, false, Modifier.fillMaxSize(), draft::clear) }
            } else if (visible.isEmpty()) {
                LiveFilteredEmpty(false, 1f, false, favoritesOnly, busy, sources[selectedSource]) { chooseGroup(null) }
            } else if (start != null) {
                Box(Modifier.weight(1f)) { LiveGuide(visible, start, now,
                    { channel, program -> selected = channel; selectedProgram = program }, watch, more = more, busy = busy, restore = restore, pageError = pageError,
                    guidesWanted = guidesWanted, chooseSources = chooseSources,
                    selectedChannelKey = selected?.key(), selectedProgramId = (selectedProgram ?: selected?.current(now))?.id) }
            } else {
                PageRestore(channelList, restore, target = { restore.anchor(visible.size) { visible[it].key() } })
                LazyColumn(state = channelList, modifier = Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
                    itemsIndexed(visible, key = { _, channel -> channel.key() }) { index, channel ->
                        LiveChannelRow(channel, now, { restore.mark(channel.key(), index); watch(channel) }, favoriteChanged?.let { save -> { save(channel) } },
                            modifier = Modifier.pageAnchor(restore, channel.key(), index, target = anchored == index).listItemEntrance(index, entrance.animate))
                    }
                    if (visible.isNotEmpty() && !busy && pageError != null) item(key = "footer") {
                        ListEndFooter(failed = true, retry = more, noun = "channels", modifier = Modifier.fillMaxWidth())
                    } else if (visible.isNotEmpty() && busy) item(key = "footer") {
                        ListEndFooter(loading = true, noun = "channels", modifier = Modifier.fillMaxWidth())
                    } else if (visible.isNotEmpty() && !busy && pageError == null && more == null) item(key = "footer") {
                        ListEndFooter(ended = true, noun = "channels", modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}
