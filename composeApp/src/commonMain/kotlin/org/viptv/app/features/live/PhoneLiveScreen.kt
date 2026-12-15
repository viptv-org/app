package org.viptv.app.features.live

import org.viptv.app.components.rememberPageListState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.composables.icons.lucide.Layers
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.SlidersHorizontal
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.components.ActionChip
import org.viptv.app.components.AutomaticPage
import org.viptv.app.components.Button
import org.viptv.app.components.FavouriteStar
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import org.viptv.app.components.ListEndFooter
import org.viptv.app.components.LiveRed
import org.viptv.app.components.LocalBottomClearance
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.LocalPointerHover
import org.viptv.app.components.LocalReducedMotion
import org.viptv.app.components.LocalSelectPresentation
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.OwnFocusTreatment
import org.viptv.app.components.PageRestore
import org.viptv.app.components.PageRestoreState
import org.viptv.app.components.PhoneSheet
import org.viptv.app.components.SearchableSelect
import org.viptv.app.components.SelectOption
import org.viptv.app.components.SelectPresentation
import org.viptv.app.components.TextButton
import org.viptv.app.components.frameDelay
import org.viptv.app.components.listItemEntrance
import org.viptv.app.components.pageAnchor
import org.viptv.app.components.allowsTruncation
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.rememberListEntrance
import org.viptv.app.format.providerText
import org.viptv.app.resources.Res
import org.viptv.app.resources.ic_play_zip
import org.viptv.app.state.liveFavoriteTarget
import org.viptv.app.theme.Palette
import kotlin.math.ceil
import kotlin.math.roundToInt

private val PhoneGuideLogoWidth = 72.dp
private val PhoneGuideRowHeight = 56.dp
private val PhoneGuideGap = 4.dp
private val PhoneGuideRulerHeight = 30.dp
private val PhoneGuideMinuteWidth = 6.5.dp
private val PhoneGuideNowTagWidth = 52.dp
private val PhoneGuideMuted = Color(0xFF4A4945)
internal const val PhoneGuideTimelineTag = "phone-live-timeline"

private data class PhoneGuideChip(val key: String, val label: String, val selected: Boolean, val choose: () -> Unit)

@Composable
internal fun PhoneLiveScreen(
    channels: List<LiveChannel>,
    start: Int?,
    now: Int?,
    watch: (LiveChannel) -> Unit,
    groupLabels: Map<String, String>,
    groupChanged: ((String?) -> Unit)?,
    group: String?,
    more: (() -> Unit)?,
    busy: Boolean,
    favoriteChanged: ((LiveChannel) -> Unit)?,
    favoritesOnly: Boolean,
    favoritesFilter: (() -> Unit)?,
    sources: Map<String, String>,
    selectedSource: String?,
    sourceChanged: ((String?) -> Unit)?,
    spread: LiveSpread,
    noChannelsReason: String?,
    noChannelsRetry: (() -> Unit)?,
    sourceIntegrations: (() -> Unit)?,
    statusNotice: String?,
    noticeRetry: (() -> Unit)?,
    pageError: String?,
    search: String,
    searchChanged: ((String) -> Unit)?,
    recent: List<String>,
    recentChannels: List<LiveChannel>,
    recentWanted: () -> Unit,
    playing: LiveChannel?,
    guidesWanted: (List<LiveChannel>) -> Unit,
    organize: (() -> Unit)?,
    modeSummary: LiveModeSummary?,
    chooseSources: ((LiveChannel) -> Unit)?,
    restore: PageRestoreState,
) {
    var category by rememberLiveCategory(groupChanged != null, group, selectedSource)
    var recentOnly by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<String?>(null) }
    var detailTarget by remember { mutableStateOf<Pair<LiveChannel, LiveProgram>?>(null) }
    val draft = searchChanged?.let { rememberLiveSearchDraft(search, it) }
    val typing = draft?.typing == true
    val groups = liveCategoryChips(
        if (groupLabels.isNotEmpty()) groupLabels else channels.mapNotNull { it.category }.distinct().associateWith { it },
        category,
        channels,
    )
    val activeCategory = if (groupChanged != null) category else category.takeIf { it == AllGroups || it in groups } ?: AllGroups
    val filtered = channels.filter {
        (!favoritesOnly || it.favorite) &&
            (groupChanged != null || activeCategory == AllGroups || (it.groupId ?: it.category) == activeCategory) &&
            draft?.matches(it) != false
    }
    val visible = if (recentOnly) {
        recent.mapNotNull { id ->
            filtered.find { it.id == id } ?: recentChannels.find { channel ->
                channel.id == id &&
                    (selectedSource == null || channel.connectionId == selectedSource) &&
                    (!favoritesOnly || channel.favorite) &&
                    channel.card.title.contains(search.trim(), ignoreCase = true) &&
                    draft?.matches(channel) != false
            }
        }
    } else filtered
    LaunchedEffect(recentOnly, recent) { if (recentOnly) recentWanted() }
    val actual = when {
        recentOnly -> "recent"
        favoritesOnly -> "favourites"
        activeCategory == AllGroups -> "all"
        else -> "group:$activeCategory"
    }
    LaunchedEffect(actual) { chosen = null }
    val shown = chosen ?: actual
    val chooseSource: ((String?) -> Unit)? = sourceChanged?.let { change ->
        { id -> category = AllGroups; recentOnly = false; change(id) }
    }
    fun reset() {
        if (favoritesOnly || activeCategory != AllGroups) groupChanged?.invoke(null)
        category = AllGroups
    }
    val chipsOnly = spread.showsChannelRows()
    val searchable = draft != null && (spread == LiveSpread.Channels || spread == LiveSpread.Filtered)
    val organizeForBar = organize.takeIf { !chipsOnly || spread == LiveSpread.NoChannels }
    val hasSources = chooseSource != null && sources.size > 1
    val sourceOptions = remember(sources) { sources.map { (id, name) -> SelectOption(id, name) } }
    val chips = if (chipsOnly) emptyList() else buildList {
        add(PhoneGuideChip("all", AllGroups, shown == "all") {
            chosen = "all"; recentOnly = false; reset()
        })
        favoritesFilter?.let { filter ->
            add(PhoneGuideChip("favourites", "Favourites", shown == "favourites") {
                chosen = "favourites"; recentOnly = false; if (!favoritesOnly) filter()
            })
        }
        add(PhoneGuideChip("recent", "Recent", shown == "recent") {
            chosen = "recent"; recentOnly = true; reset()
        })
        groups.forEach { (id, label) ->
            add(PhoneGuideChip("group:$id", label, shown == "group:$id") {
                chosen = "group:$id"; recentOnly = false; category = id; groupChanged?.invoke(id)
            })
        }
    }
    val showChipRow = chips.isNotEmpty() || hasSources || organizeForBar != null
    val listState = rememberPageListState()
    val horizontalScroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val reduceMotion = LocalReducedMotion.current
    val entrance = rememberListEntrance(visible.isNotEmpty())
    val anchored = restore.anchor(visible.size) { visible[it].key() }
    AutomaticPage(visible.size, busy, more) { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val landscape = maxWidth > maxHeight && maxWidth >= 600.dp
        val gutter = 12.dp
        val spacing = if (landscape) 6.dp else 8.dp
        val expectedVisibleRows = ((maxHeight - 130.dp) / (PhoneGuideRowHeight + PhoneGuideGap)).toInt().coerceAtLeast(6)
        val firstVisible by remember { derivedStateOf { listState.firstVisibleItemIndex } }
        val visibleCount by remember(expectedVisibleRows) {
            derivedStateOf {
                listState.layoutInfo.visibleItemsInfo.count { it.key != "footer" }
                    .takeIf { it > 0 } ?: expectedVisibleRows
            }
        }
        val scrolling by remember { derivedStateOf { listState.isScrollInProgress } }
        val visibleKeys = remember(visible) { visible.map(LiveChannel::key) }
        val currentVisible by rememberUpdatedState(visible)
        LaunchedEffect(visibleKeys, firstVisible, visibleCount, scrolling) {
            if (scrolling || visibleKeys.isEmpty()) return@LaunchedEffect
            val from = (firstVisible - visibleCount).coerceAtLeast(0)
            val to = (firstVisible + visibleCount * 2).coerceAtMost(currentVisible.size)
            if (to > from) {
                frameDelay(60)
                guidesWanted(currentVisible.subList(from, to))
            }
        }

        Column(Modifier.fillMaxSize().padding(top = if (landscape) 4.dp else 6.dp), verticalArrangement = Arrangement.spacedBy(spacing)) {
            PhoneLiveHeader(
                channelCount = if (chipsOnly) null else visible.size,
                modeSummary = if (chipsOnly) null else modeSummary,
                draft = if (landscape && searchable) draft else null,
                gutter = gutter,
            )
            if (!landscape && searchable) {
                Box(Modifier.fillMaxWidth().padding(horizontal = gutter)) {
                    LiveSearchField(draft, maxWidth = false)
                }
            }
            if (showChipRow) {
                PhoneLiveChipRow(
                    chips = chips,
                    hasSources = hasSources,
                    sourceOptions = sourceOptions,
                    sources = sources,
                    selectedSource = selectedSource,
                    chooseSource = chooseSource,
                    organize = organizeForBar,
                    gutter = gutter,
                )
            }
            statusNotice?.let { message ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = gutter),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(message, Modifier.weight(1f), color = Palette.secondary, fontSize = 13.sp)
                    noticeRetry?.let { retry -> TextButton(retry, enabled = !busy) { Text("Retry") } }
                }
            }
            when {
                visible.isEmpty() && (spread == LiveSpread.Loading || typing) ->
                    Box(Modifier.weight(1f).padding(horizontal = gutter)) { LiveChannelSkeletons(false, 1f, compact = true) }
                visible.isEmpty() && spread == LiveSpread.NoChannels ->
                    Box(Modifier.weight(1f).padding(horizontal = gutter)) {
                        LiveNoChannels(false, 1f, compact = true, noChannelsReason, noChannelsRetry, sourceIntegrations)
                    }
                visible.isEmpty() && spread == LiveSpread.Failed ->
                    Box(Modifier.weight(1f).padding(horizontal = gutter)) {
                        LiveLoadFailed(false, 1f, compact = true, noChannelsReason, noChannelsRetry, sourceIntegrations)
                    }
                visible.isEmpty() && search.isNotBlank() && draft != null ->
                    Box(Modifier.weight(1f).padding(horizontal = gutter)) {
                        LiveSearchEmpty(false, 1f, phone = true, Modifier.fillMaxSize(), draft::clear)
                    }
                visible.isEmpty() && recentOnly ->
                    Box(Modifier.weight(1f).padding(horizontal = gutter)) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("No recently watched channels yet.", color = Palette.secondary)
                            TextButton(onClick = { chosen = "all"; recentOnly = false; reset() }) { Text(LiveAllChannels) }
                        }
                    }
                visible.isEmpty() ->
                    Box(Modifier.weight(1f).padding(horizontal = gutter)) {
                        LiveFilteredEmpty(false, 1f, phone = true, favoritesOnly, busy, sources[selectedSource]) {
                            chosen = "all"; recentOnly = false; reset()
                        }
                    }
                else -> {
                    val origin = start ?: 0
                    val contentLimit = remember(visible) { liveGridLimit(visible.map { it.programs }) }
                    PageRestore(listState, restore, claimOnEntry = false, target = { restore.anchor(visible.size) { visible[it].key() } })
                    PhoneLiveGrid(
                        channels = visible,
                        origin = origin,
                        now = now,
                        contentLimit = contentLimit,
                        playingId = playing?.id,
                        listState = listState,
                        horizontalScroll = horizontalScroll,
                        restore = restore,
                        anchored = anchored,
                        animateEntrance = entrance.animate,
                        more = more,
                        busy = busy,
                        pageError = pageError,
                        onPlay = { channel, index ->
                            restore.mark(channel.key(), index)
                            watch(channel)
                        },
                        onDetails = { channel, program ->
                            detailTarget = channel to program
                        },
                        onJumpToNow = {
                            scope.launch {
                                if (reduceMotion) horizontalScroll.scrollTo(0)
                                else horizontalScroll.animateScrollTo(0)
                            }
                        },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }
            }
        }
    }

    val liveDetail = detailTarget?.let { (channel, program) ->
        val fresh = visible.find { it.key() == channel.key() } ?: channel
        fresh to (fresh.programs.find { it.id == program.id } ?: program)
    }
    PhoneProgrammeDetailSheet(
        target = liveDetail,
        now = now,
        dismiss = { detailTarget = null },
        watch = { channel -> detailTarget = null; watch(channel) },
        favoriteChanged = favoriteChanged,
        chooseSources = chooseSources,
    )
}

@Composable
private fun PhoneLiveHeader(
    channelCount: Int?,
    modeSummary: LiveModeSummary?,
    draft: LiveSearchDraft?,
    gutter: Dp,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = gutter),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "Live",
            fontSize = 20.sp,
            lineHeight = 24.sp,
            fontWeight = FontWeight.Bold,
            color = Palette.text,
            maxLines = 1,
        )
        channelCount?.let { count ->
            Text(
                "$count ${if (count == 1) "channel" else "channels"}",
                fontSize = 13.sp,
                lineHeight = 16.sp,
                color = Palette.secondary,
                maxLines = 1,
            )
        }
        modeSummary?.subtitle?.let { subtitle ->
            Row(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Palette.surface)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (modeSummary.isLineup || modeSummary.isCombined) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(Palette.accent))
                }
                Text(
                    subtitle,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (modeSummary.isLineup) Palette.text else Palette.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.weight(1f))
        if (draft != null) {
            LiveSearchField(draft, Modifier.widthIn(max = 260.dp))
        }
    }
}

@Composable
private fun PhoneLiveChipRow(
    chips: List<PhoneGuideChip>,
    hasSources: Boolean,
    sourceOptions: List<SelectOption>,
    sources: Map<String, String>,
    selectedSource: String?,
    chooseSource: ((String?) -> Unit)?,
    organize: (() -> Unit)?,
    gutter: Dp,
) {
    val presentation = if (LocalPointerHover.current) SelectPresentation.Popover else SelectPresentation.Sheet
    val rowState = rememberPageListState()
    val selectedIndex = chips.indexOfFirst { it.selected }
    LaunchedEffect(selectedIndex, chips.size) {
        if (selectedIndex >= 0 && rowState.layoutInfo.visibleItemsInfo.none { it.index == selectedIndex }) {
            rowState.scrollToItem(selectedIndex)
        }
    }
    CompositionLocalProvider(LocalSelectPresentation provides presentation) {
        LazyRow(
            state = rowState,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = gutter),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            itemsIndexed(chips, key = { _, chip -> chip.key }) { _, chip ->
                val shape = RoundedCornerShape(19.dp)
                val fill = if (chip.selected) Palette.text else Palette.surface
                val ink = if (chip.selected) Palette.background else Palette.secondary
                Box(
                    Modifier
                        .heightIn(min = 38.dp)
                        .clip(shape)
                        .background(fill)
                        .semantics { role = Role.Tab; selected = chip.selected }
                        .pointerClickable(onClick = chip.choose, shape = shape)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        chip.label,
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ink,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            if (hasSources && chooseSource != null) {
                item(key = "source") {
                    SearchableSelect(
                        "Source",
                        sourceOptions,
                        listOfNotNull(selectedSource),
                        { ids -> chooseSource(ids.firstOrNull()) },
                        anyLabel = AllSources,
                        anyTrailing = sources.size.toString(),
                        placeholder = AllSources,
                        searchPlaceholder = "Search sources",
                        highlighted = false,
                    )
                }
            }
            if (organize != null) {
                item(key = "organize") {
                    ActionChip("Organize", Lucide.SlidersHorizontal, organize)
                }
            }
        }
    }
}

@Composable
private fun PhoneLiveGrid(
    channels: List<LiveChannel>,
    origin: Int,
    now: Int?,
    contentLimit: Int,
    playingId: String?,
    listState: androidx.compose.foundation.lazy.LazyListState,
    horizontalScroll: ScrollState,
    restore: PageRestoreState,
    anchored: Int?,
    animateEntrance: Boolean,
    more: (() -> Unit)?,
    busy: Boolean,
    pageError: String?,
    onPlay: (LiveChannel, Int) -> Unit,
    onDetails: (LiveChannel, LiveProgram) -> Unit,
    onJumpToNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val bottomClearance = LocalBottomClearance.current
    val measurer = rememberTextMeasurer()
    val todayStyle = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold)
    val logoWidth = remember(measurer, density) {
        val todayWidth = with(density) { measurer.measure("Today", todayStyle, softWrap = false).size.width.toDp() }
        maxOf(PhoneGuideLogoWidth, todayWidth + 16.dp)
    }
    val rowHeight = maxOf(PhoneGuideRowHeight, with(density) { 16.sp.toDp() + 14.sp.toDp() } + 8.dp)
    BoxWithConstraints(modifier.clipToBounds()) {
        val timelineViewportWidth = (maxWidth - logoWidth - PhoneGuideGap).coerceAtLeast(120.dp)
        val viewportMinutes = ceil(timelineViewportWidth.value / PhoneGuideMinuteWidth.value).toInt()
        val minimumSpan = ((viewportMinutes + LiveGridStep - 1) / LiveGridStep * LiveGridStep).coerceAtLeast(LiveGridSpan)
        val gridLimit = maxOf(contentLimit, minimumSpan)
        val timelineTotalWidth = PhoneGuideMinuteWidth * gridLimit
        val rulerHeight = maxOf(PhoneGuideRulerHeight, with(density) { 20.sp.toDp() } + 8.dp)
        val timelineViewportPx = with(density) { timelineViewportWidth.toPx() }
        val nowOffsetPx = now?.let { with(density) { (PhoneGuideMinuteWidth * (it - origin)).toPx() } }
        val nowInRange = now != null && now in origin until origin + gridLimit
        val nowOutOfView by remember(nowOffsetPx, nowInRange, timelineViewportPx) {
            derivedStateOf {
                if (!nowInRange || nowOffsetPx == null || timelineViewportPx <= 0f) false
                else {
                    val scroll = horizontalScroll.value.toFloat()
                    nowOffsetPx < scroll || nowOffsetPx > scroll + timelineViewportPx
                }
            }
        }
        val scrollDp by remember(density) {
            derivedStateOf { with(density) { horizontalScroll.value.toDp() } }
        }
        Column(Modifier.fillMaxSize()) {
            PhoneGuideRuler(
                origin = origin,
                gridLimit = gridLimit,
                now = now,
                nowInRange = nowInRange,
                logoWidth = logoWidth,
                rulerHeight = rulerHeight,
                timelineTotalWidth = timelineTotalWidth,
                horizontalScroll = horizontalScroll,
            )
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .scrollable(horizontalScroll, Orientation.Horizontal, reverseDirection = true),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(PhoneGuideGap),
                ) {
                    itemsIndexed(channels, key = { _, channel -> channel.key() }) { index, channel ->
                        val key = channel.key()
                        val blocks = remember(channel.programs, origin, gridLimit) {
                            liveGridBlocks(channel.programs, origin, origin + gridLimit)
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .height(rowHeight)
                                .listItemEntrance(index, animateEntrance),
                        ) {
                            PhoneGuideLogoCell(
                                channel = channel,
                                playing = channel.id == playingId,
                                width = logoWidth,
                                modifier = Modifier.pageAnchor(restore, key, index, target = anchored == index),
                                onClick = { onPlay(channel, index) },
                            )
                            Spacer(Modifier.width(PhoneGuideGap))
                            PhoneGuideRowTrack(
                                channel = channel,
                                blocks = blocks,
                                origin = origin,
                                now = now,
                                timelineTotalWidth = timelineTotalWidth,
                                scrollPx = { horizontalScroll.value },
                                scrollDp = scrollDp,
                                onActivate = { block ->
                                    when (block) {
                                        is LiveGridOpen -> onPlay(channel, index)
                                        is LiveGridProgramme -> {
                                            if (now == null || liveGridOnNow(block, now)) onPlay(channel, index)
                                            else onDetails(channel, block.program)
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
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
                if (nowInRange && nowOffsetPx != null) {
                    val lastRowBottomPx by remember {
                        derivedStateOf {
                            listState.layoutInfo.visibleItemsInfo
                                .lastOrNull { it.key != "footer" }
                                ?.let { it.offset + it.size }
                                ?: 0
                        }
                    }
                    val nowViewportPx = nowOffsetPx - horizontalScroll.value
                    if (nowViewportPx >= 0f && nowViewportPx <= timelineViewportPx && lastRowBottomPx > 0) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .padding(start = logoWidth + PhoneGuideGap)
                                .clipToBounds(),
                        ) {
                            Box(
                                Modifier
                                    .offset { IntOffset(nowViewportPx.roundToInt(), 0) }
                                    .width(2.dp)
                                    .height(with(density) { lastRowBottomPx.toDp() })
                                    .background(LiveRed),
                            )
                        }
                    }
                }
                if (nowOutOfView) {
                    JumpToNowPill(
                        onClick = onJumpToNow,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 14.dp + bottomClearance),
                    )
                }
            }
        }
    }
}

@Composable
private fun PhoneGuideRuler(
    origin: Int,
    gridLimit: Int,
    now: Int?,
    nowInRange: Boolean,
    logoWidth: Dp,
    rulerHeight: Dp,
    timelineTotalWidth: Dp,
    horizontalScroll: ScrollState,
) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val tickStyle = TextStyle(fontSize = 11.sp, lineHeight = 14.sp)
    val nowStyle = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold)
    val nowLabel = if (nowInRange && now != null) liveTime(now) else null
    val nowTagWidth = remember(measurer, density, nowLabel) {
        val measured = nowLabel?.let {
            with(density) { measurer.measure(it, nowStyle, softWrap = false).size.width.toDp() }
        } ?: 0.dp
        maxOf(PhoneGuideNowTagWidth, measured + 12.dp)
    }
    Row(
        Modifier.fillMaxWidth().height(rulerHeight).background(Palette.background),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.width(logoWidth).fillMaxHeight(),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                "Today",
                Modifier.padding(start = 8.dp),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Bold,
                color = Palette.text,
                maxLines = 1,
                softWrap = false,
            )
        }
        Spacer(Modifier.width(PhoneGuideGap))
        Box(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .clipToBounds()
                .testTag(PhoneGuideTimelineTag)
                .horizontalScroll(horizontalScroll),
        ) {
            Box(Modifier.width(timelineTotalWidth).fillMaxHeight()) {
                val nowX = if (nowLabel != null && now != null) PhoneGuideMinuteWidth * (now - origin) else null
                val tagX = nowX?.let {
                    (it - nowTagWidth / 2).coerceIn(0.dp, (timelineTotalWidth - nowTagWidth).coerceAtLeast(0.dp))
                }
                for (minute in origin until origin + gridLimit step LiveGridStep) {
                    val tickX = PhoneGuideMinuteWidth * (minute - origin)
                    val tickLabel = liveTime(minute)
                    val tickWidth = with(density) { measurer.measure(tickLabel, tickStyle, softWrap = false).size.width.toDp() }
                    val tickLeft = tickX + 6.dp
                    val tickRight = tickLeft + tickWidth
                    val overlapsTag = tagX != null && tickLeft < tagX + nowTagWidth + 4.dp && tickRight + 4.dp > tagX
                    if (!overlapsTag) {
                        Text(
                            tickLabel,
                            Modifier.offset(x = tickX).padding(start = 6.dp).align(Alignment.CenterStart),
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            color = Palette.secondary,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                if (nowLabel != null && tagX != null) {
                    Box(
                        Modifier
                            .offset(x = tagX)
                            .width(nowTagWidth)
                            .align(Alignment.CenterStart)
                            .background(LiveRed, RoundedCornerShape(4.dp))
                            .padding(vertical = 2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            nowLabel,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            softWrap = false,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PhoneGuideLogoCell(channel: LiveChannel, playing: Boolean, width: Dp, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    val art = channel.card.logo ?: channel.card.landscape ?: channel.card.poster
    val description = listOfNotNull(channel.number, channel.name).joinToString(" ")
    Column(
        modifier
            .width(width)
            .fillMaxHeight()
            .clip(shape)
            .background(Palette.surface)
            .semantics { contentDescription = description }
            .pointerClickable(onClick = onClick, shape = shape)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (art != null) {
            AsyncImage(
                art,
                null,
                Modifier.fillMaxWidth().weight(1f),
                contentScale = ContentScale.Fit,
            )
        } else {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(
                    channel.name,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (channel.emptySlot || channel.isOffline()) Palette.tertiary else Palette.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
        channel.number?.let { number ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                if (channel.favorite) FavouriteStar(true, 9.dp, Palette.accent)
                Text(
                    number,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (playing) TvGuidePlaying else Palette.secondary,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun PhoneGuideRowTrack(
    channel: LiveChannel,
    blocks: List<LiveGridBlock>,
    origin: Int,
    now: Int?,
    timelineTotalWidth: Dp,
    scrollPx: () -> Int,
    scrollDp: Dp,
    onActivate: (LiveGridBlock) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.clipToBounds()) {
        Box(
            Modifier
                .wrapContentWidth(Alignment.Start, unbounded = true)
                .width(timelineTotalWidth)
                .fillMaxHeight()
                .offset { IntOffset(-scrollPx(), 0) },
        ) {
            blocks.forEach { block ->
                val blockLeft = PhoneGuideMinuteWidth * (block.begin - origin)
                val blockWidth = (PhoneGuideMinuteWidth * (block.end - block.begin) - PhoneGuideGap).coerceAtLeast(1.dp)
                val pinnedStart = (scrollDp - blockLeft).coerceIn(0.dp, (blockWidth - 72.dp).coerceAtLeast(0.dp))
                val onNow = now != null && liveGridOnNow(block, now)
                key(block.begin, (block as? LiveGridProgramme)?.program?.id ?: "open") {
                    PhoneGuideBlockCell(
                        channel = channel,
                        block = block,
                        origin = origin,
                        onNow = onNow,
                        clippedLeft = scrollDp > blockLeft + 1.dp,
                        pinnedStart = pinnedStart,
                        width = blockWidth,
                        onClick = { onActivate(block) },
                        modifier = Modifier.offset(x = blockLeft).width(blockWidth).fillMaxHeight(),
                    )
                }
            }
        }
    }
}

@Composable
private fun PhoneGuideBlockCell(
    channel: LiveChannel,
    block: LiveGridBlock,
    origin: Int,
    onNow: Boolean,
    clippedLeft: Boolean,
    pinnedStart: Dp,
    width: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val interactionFocused by interaction.collectIsFocusedAsState()
    var nodeFocused by remember { mutableStateOf(false) }
    val focused = interactionFocused || nodeFocused
    val shape = RoundedCornerShape(8.dp)
    val fill = when {
        focused -> Palette.text
        onNow -> Palette.raised
        else -> Palette.surface
    }
    val primaryInk = if (focused) Palette.background else Palette.text
    val secondaryInk = if (focused) PhoneGuideMuted else Palette.secondary
    val tertiaryInk = if (focused) PhoneGuideMuted else Palette.tertiary
    val horizontalPad = if (width < 100.dp) 6.dp else 10.dp
    OwnFocusTreatment {
        Column(
            modifier
                .clip(shape)
                .background(fill)
                .onFocusChanged { nodeFocused = it.isFocused }
                .pointerClickable(interactionSource = interaction, onClick = onClick, shape = shape)
                .padding(start = horizontalPad + pinnedStart, end = horizontalPad),
            verticalArrangement = Arrangement.Center,
        ) {
            when (block) {
                is LiveGridOpen -> PhoneGuideLiveBlockLabel(channel, primaryInk, secondaryInk, tertiaryInk, compact = width < 100.dp)
                is LiveGridProgramme -> {
                    val program = block.program
                    val startedEarlier = program.start < origin || clippedLeft
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (startedEarlier) {
                            Text(
                                "‹",
                                fontSize = 13.sp,
                                lineHeight = 16.sp,
                                color = tertiaryInk,
                                maxLines = 1,
                            )
                        }
                        Text(
                            program.title,
                            Modifier.weight(1f, fill = false).allowsTruncation("EPG programme title clamped to time slot"),
                            fontSize = 13.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = primaryInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        program.flag?.let { PhoneGuideFlag(it) }
                    }
                    Text(
                        "${liveTime(program.start)} – ${liveTime(program.end)}",
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = tertiaryInk,
                        maxLines = 1,
                        overflow = TextOverflow.Clip,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

@Composable
private fun PhoneGuideLiveBlockLabel(
    channel: LiveChannel,
    primaryInk: Color,
    secondaryInk: Color,
    tertiaryInk: Color,
    compact: Boolean = false,
) {
    val detail = channel.category?.takeIf { it.isNotBlank() } ?: channel.card.subtitle?.takeIf { it.isNotBlank() }
    val fontSize = if (compact) 11.sp else 12.sp
    val lineHeight = if (compact) 14.sp else 16.sp
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 5.dp),
    ) {
        if (channel.emptySlot) {
            Text(
                LiveNothingScheduled,
                fontSize = fontSize,
                lineHeight = lineHeight,
                color = secondaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Box(Modifier.size(if (compact) 5.dp else 6.dp).background(LiveRed, CircleShape))
            Text(
                "Live",
                fontSize = fontSize,
                lineHeight = lineHeight,
                fontWeight = FontWeight.Bold,
                color = primaryInk,
                maxLines = 1,
                softWrap = false,
            )
            if (detail != null) {
                Text("·", fontSize = fontSize, lineHeight = lineHeight, color = tertiaryInk, maxLines = 1)
                Text(
                    detail,
                    fontSize = fontSize,
                    lineHeight = lineHeight,
                    color = secondaryInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun PhoneGuideFlag(flag: String) {
    val shape = RoundedCornerShape(4.dp)
    Row(
        Modifier
            .border(1.dp, Palette.surface3, shape)
            .background(Palette.background.copy(alpha = 0.72f), shape)
            .padding(horizontal = 4.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        if (flag == "LIVE") Box(Modifier.size(5.dp).background(LiveRed, CircleShape))
        Text(
            flag,
            fontSize = 9.sp,
            lineHeight = 11.sp,
            fontWeight = FontWeight.Bold,
            color = Palette.text,
            letterSpacing = 0.3.sp,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun JumpToNowPill(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier
            .shadow(10.dp, shape)
            .clip(shape)
            .background(Palette.text)
            .pointerClickable(onClick = onClick, shape = shape)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(7.dp).background(LiveRed, CircleShape))
        Text(
            "Jump to now",
            fontSize = 13.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Bold,
            color = Palette.background,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun PhoneProgrammeDetailSheet(
    target: Pair<LiveChannel, LiveProgram>?,
    now: Int?,
    dismiss: () -> Unit,
    watch: (LiveChannel) -> Unit,
    favoriteChanged: ((LiveChannel) -> Unit)?,
    chooseSources: ((LiveChannel) -> Unit)?,
) {
    val touch = !LocalPointerHover.current
    val bottomClearance = LocalBottomClearance.current
    PhoneSheet(
        visible = target != null,
        title = target?.second?.title.orEmpty(),
        dismiss = dismiss,
        touch = touch,
    ) {
        val (channel, program) = target ?: return@PhoneSheet
        val mutations = LocalPendingMutation.current
        val favoriteTarget = liveFavoriteTarget(channel.id)
        val favoritePending = mutations.isPending(favoriteTarget)
        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 20.dp + bottomClearance),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    listOfNotNull(channel.number, channel.name).joinToString(" · "),
                    Modifier.weight(1f, fill = false),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Palette.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                LiveChannelMetaBadges(channel)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                program.flag?.let { PhoneGuideFlag(it) }
                Text(
                    "${liveTime(program.start)} – ${liveTime(program.end, period = true)}${liveRangeStatus(program, now)}",
                    fontSize = 13.sp,
                    color = Palette.body,
                    maxLines = 1,
                )
            }
            program.description.providerText()?.let { description ->
                Text(description, fontSize = 14.sp, lineHeight = 20.sp, color = Palette.body)
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = { watch(channel) },
                    modifier = Modifier.heightIn(min = 42.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Palette.background),
                ) {
                    Icon(painterResource(Res.drawable.ic_play_zip), null, Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Watch")
                }
                if (chooseSources != null && (channel.sourceCount ?: 0L) > 1L) {
                    Button(
                        onClick = { dismiss(); chooseSources(channel) },
                        modifier = Modifier.heightIn(min = 42.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.raised, contentColor = Palette.text),
                    ) {
                        Icon(Lucide.Layers, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Sources (${channel.sourceCount})")
                    }
                }
                favoriteChanged?.let { save ->
                    Button(
                        onClick = { save(channel) },
                        modifier = Modifier.heightIn(min = 42.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.raised, contentColor = Palette.text),
                    ) {
                        if (favoritePending) MutationSpinner(16.dp, color = Palette.text)
                        else FavouriteStar(channel.favorite, 16.dp, Palette.text)
                        Spacer(Modifier.width(6.dp))
                        Text(if (favoritePending) "Saving…" else favouriteActionLabel(channel.favorite))
                    }
                }
            }
            MutationFailure(favoriteTarget)
        }
    }
}
