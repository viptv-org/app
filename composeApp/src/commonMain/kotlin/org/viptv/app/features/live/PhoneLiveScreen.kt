package org.viptv.app.features.live

import org.viptv.app.components.rememberPageListState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.border
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import org.viptv.app.components.FavouriteStar
import org.viptv.app.components.OwnFocusTreatment
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.viptv.app.components.AutomaticPage
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import org.viptv.app.components.ListEndFooter
import org.viptv.app.components.ListEntrance
import org.viptv.app.components.LiveRed
import org.viptv.app.components.LocalBottomBarFades
import org.viptv.app.components.LocalBottomClearance
import org.viptv.app.components.LocalBottomInset
import org.viptv.app.components.LocalReducedMotion
import org.viptv.app.components.PageRestore
import org.viptv.app.components.PageRestoreState
import org.viptv.app.components.Motion
import org.viptv.app.components.ScrollAwayHeader
import org.viptv.app.components.ScrollEdgeFadeHeight
import org.viptv.app.components.TextButton
import org.viptv.app.components.UnreadPart
import org.viptv.app.components.UnreadPartLine
import org.viptv.app.components.bodyHeight
import org.viptv.app.components.bodyMessage
import org.viptv.app.components.frameDelay
import org.viptv.app.components.isKeyboardFocusVisible
import org.viptv.app.components.keyboardShown
import org.viptv.app.components.listItemEntrance
import org.viptv.app.components.motionSpec
import org.viptv.app.components.pageAnchor
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.rememberListEntrance
import org.viptv.app.components.FilterBarSkeleton
import org.viptv.app.components.ListSkeletonTile
import org.viptv.app.components.ListsLoading
import org.viptv.app.components.cutOffBelow
import org.viptv.app.components.loadingRow
import org.viptv.app.components.pageRow
import org.viptv.app.theme.Palette
import kotlin.math.ceil
import kotlin.math.roundToInt

private val PhoneGuideGap = 4.dp
private val PhoneGuideColumnWidth = 56.dp
private val PhoneGuideLandscapeColumnWidth = 64.dp
private val PhoneGuideBlockMinHeight = 48.dp
private val PhoneGuideRowEstimate = 72.dp
private val PhoneGuideRowShape = RoundedCornerShape(10.dp)
private val PhoneGuideRulerHeight = 30.dp
private val PhoneGuideNameLine = 15.sp
private val PhoneGuideNamePadding = 4.dp
private val PhoneGuidePillLine = 16.sp
private val PhoneGuidePillPadding = 9.dp
private val PhoneGuidePillGap = 8.dp
private val PhoneGuideMinuteWidth = 6.5.dp
private val PhoneGuideNowTagWidth = 52.dp
internal const val PhoneGuideTimelineTag = "phone-live-timeline"
internal const val PhoneGuideChannelTileTag = "phone-live-channel-tile"

private class PhoneLiveSelection(val channel: LiveChannel, val programme: LiveProgram?)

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
    unreadAccess: UnreadPart?,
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
    video: (@Composable (Modifier) -> Unit)? = null,
    resume: () -> Unit = {},
) {
    val controls = rememberLiveControls(channels, groupLabels, channels.mapNotNull { it.category }, groupChanged, group,
        favoritesOnly, favoritesFilter, selectedSource, sourceChanged, spread, search, searchChanged, recent, recentChannels, recentWanted)
    val visible = controls.visible
    val draft = controls.draft
    val typing = draft?.typing == true
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedProgramme by rememberSaveable { mutableStateOf<String?>(null) }
    var fullGuide by rememberSaveable { mutableStateOf(false) }
    val preferred = restore.lastKey ?: playing?.id?.let { id -> visible.find { it.id == id }?.key() }
    val selectedChannel = visible.find { it.key() == selectedKey } ?: visible.find { it.key() == preferred } ?: visible.firstOrNull()
    val selection = selectedChannel?.let { channel ->
        PhoneLiveSelection(channel, channel.programs.find { it.id == selectedProgramme && channel.key() == selectedKey } ?: channel.current(now))
    }
    fun select(channel: LiveChannel, programme: LiveProgram?) {
        selectedKey = channel.key(); selectedProgramme = programme?.id
    }
    val tune: (LiveChannel) -> Unit = { channel -> if (channel.id == playing?.id) resume() else watch(channel) }
    val chipsOnly = spread.showsChannelRows()
    val searchable = draft != null && (spread == LiveSpread.Channels || spread == LiveSpread.Filtered)
    val awaited = visible.isEmpty() && (spread.awaitsChannels(busy) || typing)
    val organizeForBar = organize.takeIf { !chipsOnly || spread == LiveSpread.NoChannels }
    val listState = rememberPageListState()
    val horizontalScroll = rememberScrollState()
    val page = rememberScrollState()
    val scope = rememberCoroutineScope()
    val reduceMotion = LocalReducedMotion.current
    val entrance = rememberListEntrance(visible.isNotEmpty())
    val anchored = restore.anchor(visible.size) { visible[it].key() }
    AutomaticPage(visible.size, busy, more) { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val landscape = maxWidth > maxHeight && maxWidth >= 600.dp
        val gutter = 12.dp
        val expectedVisibleRows = ((maxHeight - 130.dp) / (PhoneGuideRowEstimate + PhoneGuideGap)).toInt().coerceAtLeast(6)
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
        val searchAwaited = !searchable && draft != null && spread == LiveSpread.Loading
        val filters: @Composable (Modifier) -> Unit = { modifier ->
            if (spread == LiveSpread.Loading && (sourceChanged == null || sources.size < 2)) Box(modifier) { FilterBarSkeleton(gutter) }
            else LiveFilters(if (chipsOnly) emptyMap() else controls.groupChoices, controls.chosenGroup.takeUnless { chipsOnly }, controls.chooseGroup,
                favoritesOnly, controls.favourites, controls.reset, sources, selectedSource, controls.chooseSource,
                organize = organizeForBar, modifier = modifier, gutter = gutter)
        }

        val viewport = maxHeight
        val gap = if (landscape) 6.dp else 10.dp
        val bars = LocalBottomClearance.current
        ScrollAwayHeader(page, listState, header = { Column(Modifier.padding(top = if (landscape) 4.dp else 6.dp, bottom = gap), verticalArrangement = Arrangement.spacedBy(gap)) {
            if (!chipsOnly) modeSummary?.subtitle?.let { subtitle -> PhoneLiveModePill(modeSummary, subtitle, Modifier.padding(horizontal = gutter)) }
            if (landscape) {
                Row(Modifier.fillMaxWidth().padding(start = gutter), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (searchable) LiveSearchField(draft, Modifier.width(260.dp))
                    else if (searchAwaited) LiveSearchSkeleton(Modifier.width(260.dp))
                    filters(Modifier.weight(1f))
                }
            } else {
                if (searchable) Box(Modifier.fillMaxWidth().padding(horizontal = gutter)) { LiveSearchField(draft) }
                else if (searchAwaited) LiveSearchSkeleton(Modifier.padding(horizontal = gutter))
                filters(Modifier.padding(horizontal = gutter))
            }
            statusNotice?.let { message ->
                Row(Modifier.fillMaxWidth().padding(horizontal = gutter), verticalAlignment = Alignment.CenterVertically) {
                    Text(message, Modifier.weight(1f), color = Palette.secondary, fontSize = 13.sp)
                    noticeRetry?.let { retry -> TextButton(retry, enabled = !busy) { Text("Retry") } }
                }
            }
            unreadAccess?.let { UnreadPartLine(it, Modifier.padding(horizontal = gutter)) }
            if (awaited && !fullGuide) Box(Modifier.padding(horizontal = gutter)) {
                LivePreviewSkeleton(if (landscape) LivePanelLayout.Strip else LivePanelLayout.Stacked)
            }
            if (visible.isNotEmpty()) {
                if (fullGuide) TextButton(onClick = { fullGuide = false }, Modifier.padding(horizontal = gutter / 2)) { Text("Show preview") }
                else selection?.let { picked ->
                    val channel = picked.channel
                    Box(Modifier.padding(horizontal = gutter)) {
                        LivePreview(channel, picked.programme, now, watch = { restore.mark(channel.key(), visible.indexOf(channel)); tune(channel) },
                            favourite = favoriteChanged?.let { save -> { save(channel) } }, guide = { fullGuide = true },
                            chooseSources = chooseSources?.let { pick -> { pick(channel) } },
                            tile = playing?.let { on -> { modifier -> TvGuideTile(on, remember { FocusRequester() }, resume, video, modifier, short = landscape) } },
                            layout = if (landscape) LivePanelLayout.Strip else LivePanelLayout.Stacked)
                    }
                }
            }
        } }) {
            when {
                awaited -> Box(Modifier.bodyHeight { it }) {
                    PhoneGuideSkeleton(if (landscape) PhoneGuideLandscapeColumnWidth else PhoneGuideColumnWidth)
                }
                visible.isEmpty() && spread == LiveSpread.NoChannels ->
                    Box(Modifier.bodyMessage(bars).padding(horizontal = gutter)) {
                        LiveNoChannels(false, 1f, compact = true, noChannelsReason, noChannelsRetry, sourceIntegrations)
                    }
                visible.isEmpty() && spread == LiveSpread.Failed ->
                    Box(Modifier.bodyMessage(bars).padding(horizontal = gutter)) {
                        LiveLoadFailed(false, 1f, compact = true, noChannelsReason, noChannelsRetry, sourceIntegrations)
                    }
                visible.isEmpty() && search.isNotBlank() && draft != null ->
                    Box(Modifier.bodyMessage(bars, PaddingValues(0.dp)).padding(horizontal = gutter).padding(bottom = LocalBottomInset.current)) {
                        LiveSearchEmpty(false, 1f, phone = true, clearSearch = draft::clear)
                    }
                visible.isEmpty() && controls.recentOnly ->
                    Box(Modifier.bodyMessage(bars).padding(horizontal = gutter)) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("No recently watched channels yet.", color = Palette.secondary)
                            TextButton(onClick = { controls.chooseGroup(null) }) { Text(LiveAllChannels) }
                        }
                    }
                visible.isEmpty() ->
                    Box(Modifier.bodyMessage(bars).padding(horizontal = gutter)) {
                        LiveFilteredEmpty(false, 1f, phone = true, favoritesOnly, busy, sources[selectedSource], controls.reset)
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
                        selection = selection,
                        columnWidth = if (landscape) PhoneGuideLandscapeColumnWidth else PhoneGuideColumnWidth,
                        listState = listState,
                        page = page,
                        horizontalScroll = horizontalScroll,
                        restore = restore,
                        anchored = anchored,
                        entrance = entrance,
                        more = more,
                        busy = busy,
                        pageError = pageError,
                        onTap = { channel, index, block ->
                            restore.mark(channel.key(), index)
                            val programme = (block as? LiveGridProgramme)?.program
                            val chosen = selection?.channel?.key() == channel.key()
                            val onNow = block == null || now == null || liveGridOnNow(block, now)
                            val samePick = block == null || programme == null || programme.id == selection?.programme?.id
                            if (chosen && onNow && samePick) tune(channel)
                            else select(channel, programme ?: channel.current(now))
                        },
                        onJumpToNow = {
                            scope.launch {
                                if (reduceMotion) horizontalScroll.scrollTo(0)
                                else horizontalScroll.animateScrollTo(0)
                            }
                        },
                        modifier = Modifier.phoneGuideHeight(page, listState, viewport, visible.size),
                    )
                }
            }
        }
    }
}

@Composable
private fun PhoneLiveModePill(modeSummary: LiveModeSummary, subtitle: String, modifier: Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(50)).background(Palette.surface).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (modeSummary.isLineup || modeSummary.isCombined) Box(Modifier.size(6.dp).clip(CircleShape).background(Palette.accent))
        Text(subtitle, fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold,
            color = if (modeSummary.isLineup) Palette.text else Palette.secondary, maxLines = 1)
    }
}

@Composable
private fun phoneGuideRulerHeight(): Dp = maxOf(PhoneGuideRulerHeight, with(LocalDensity.current) { 20.sp.toDp() } + 8.dp)

@Composable
private fun phoneGuideBlockHeight(): Dp {
    val type = LocalLiveGuideType.current
    return maxOf(PhoneGuideBlockMinHeight, with(LocalDensity.current) { type.titleLine.toDp() + type.timeLine.toDp() } + 16.dp)
}

@Composable
private fun phoneGuideNameHeight(): Dp = with(LocalDensity.current) { PhoneGuideNameLine.toDp() } + PhoneGuideNamePadding * 2

@Composable
private fun PhoneGuideSkeleton(columnWidth: Dp) {
    val nameHeight = phoneGuideNameHeight()
    val blockHeight = phoneGuideBlockHeight()
    Column(Modifier.fillMaxWidth().semantics { contentDescription = ListsLoading }.cutOffBelow().padding(top = phoneGuideRulerHeight()),
        verticalArrangement = Arrangement.spacedBy(PhoneGuideGap)) {
        repeat(6) {
            Row(Modifier.loadingRow().fillMaxWidth().height(nameHeight + blockHeight), horizontalArrangement = Arrangement.spacedBy(PhoneGuideGap)) {
                ListSkeletonTile(Modifier.width(columnWidth).fillMaxHeight(), radius = 10.dp)
                Column(Modifier.weight(1f)) {
                    Box(Modifier.height(nameHeight).padding(start = 4.dp), contentAlignment = Alignment.CenterStart) {
                        ListSkeletonTile(Modifier.width(110.dp).height(11.dp), radius = 4.dp)
                    }
                    ListSkeletonTile(Modifier.fillMaxWidth().height(blockHeight), radius = 10.dp)
                }
            }
        }
    }
}

@Composable
private fun Modifier.phoneGuideHeight(page: ScrollState, list: LazyListState, viewport: Dp, rows: Int): Modifier {
    val bars = LocalBottomClearance.current
    val ruler = phoneGuideRulerHeight()
    val row = phoneGuideBlockHeight() + phoneGuideNameHeight() + PhoneGuideGap
    val scrolledBesideHeader by remember(page, list) {
        derivedStateOf { (page.maxValue == 0 || page.maxValue == Int.MAX_VALUE) && (list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0) }
    }
    val rowsBesideHeader = if (keyboardShown() || scrolledBesideHeader) 1 else 2
    val rulerStays = viewport - bars - ruler >= row
    val scrolledAway by remember(page) { derivedStateOf { page.value > 0 } }
    return with(LocalDensity.current) {
        val all = (ruler + row * rows + bars).roundToPx()
        val enough = minOf(all, (ruler + row * rowsBesideHeader + bars).roundToPx())
        val window = (if (rulerStays) viewport else viewport + ruler).roundToPx()
        bodyHeight { left -> if (left >= enough && !scrolledAway) left else maxOf(left, minOf(all, window)) }
    }
}

@Composable
private fun PhoneLiveGrid(
    channels: List<LiveChannel>,
    origin: Int,
    now: Int?,
    contentLimit: Int,
    playingId: String?,
    selection: PhoneLiveSelection?,
    columnWidth: Dp,
    listState: LazyListState,
    page: ScrollState,
    horizontalScroll: ScrollState,
    restore: PageRestoreState,
    anchored: Int?,
    entrance: ListEntrance,
    more: (() -> Unit)?,
    busy: Boolean,
    pageError: String?,
    onTap: (LiveChannel, Int, LiveGridBlock?) -> Unit,
    onJumpToNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val bottomClearance = LocalBottomClearance.current
    val barFades = LocalBottomBarFades.current
    BoxWithConstraints(modifier.clipToBounds()) {
        val timelineViewportWidth = (maxWidth - columnWidth - PhoneGuideGap).coerceAtLeast(120.dp)
        val viewportMinutes = ceil(timelineViewportWidth.value / PhoneGuideMinuteWidth.value).toInt()
        val minimumSpan = ((viewportMinutes + LiveGridStep - 1) / LiveGridStep * LiveGridStep).coerceAtLeast(LiveGridSpan)
        val gridLimit = maxOf(contentLimit, minimumSpan)
        val timelineTotalWidth = PhoneGuideMinuteWidth * gridLimit
        val rulerHeight = phoneGuideRulerHeight()
        val blockHeight = phoneGuideBlockHeight()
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
        val selectedKey = selection?.channel?.key()
        val pillInset = if (barFades) ScrollEdgeFadeHeight else 14.dp
        val pillHeight = with(density) { PhoneGuidePillLine.toDp() } + PhoneGuidePillPadding * 2
        val pillRise = (maxHeight - rulerHeight - bottomClearance - pillInset - pillHeight - PhoneGuidePillGap).coerceAtLeast(0.dp)
        val pillRoom by animateDpAsState(if (nowOutOfView) pillInset + pillHeight + PhoneGuidePillGap else 0.dp,
            if (nowOutOfView) snap() else motionSpec(tween(Motion.leave, easing = Motion.exit)), label = "jump to now room")
        Column(Modifier.fillMaxSize()) {
            PhoneGuideRuler(
                origin = origin,
                gridLimit = gridLimit,
                now = now,
                nowInRange = nowInRange,
                columnWidth = columnWidth,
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
                    contentPadding = PaddingValues(bottom = bottomClearance + pillRoom),
                    verticalArrangement = Arrangement.spacedBy(PhoneGuideGap),
                ) {
                    itemsIndexed(channels, key = { _, channel -> channel.key() }) { index, channel ->
                        val key = channel.key()
                        val chosen = key == selectedKey
                        val blocks = remember(channel.programs, origin, gridLimit) {
                            liveGridBlocks(channel.programs, origin, origin + gridLimit)
                        }
                        val chosenBlock = when {
                            !chosen -> null
                            else -> selection?.programme?.let { programme -> blocks.firstOrNull { (it as? LiveGridProgramme)?.program?.id == programme.id } }
                                ?: now?.let { minute -> blocks.firstOrNull { liveGridOnNow(it, minute) } }
                        }
                        PhoneGuideRow(
                            channel = channel,
                            chosen = chosen,
                            playing = channel.id == playingId,
                            columnWidth = columnWidth,
                            onClick = { onTap(channel, index, null) },
                            modifier = Modifier.pageAnchor(restore, key, index, target = anchored == index).listItemEntrance(index, entrance),
                        ) {
                            PhoneGuideRowTrack(
                                channel = channel,
                                blocks = blocks,
                                origin = origin,
                                now = now,
                                nowInRange = nowInRange,
                                chosen = chosenBlock,
                                timelineTotalWidth = timelineTotalWidth,
                                scrollPx = { horizontalScroll.value },
                                scrollDp = scrollDp,
                                onActivate = { block -> onTap(channel, index, block) },
                                modifier = Modifier.fillMaxWidth().height(blockHeight),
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
                if (nowOutOfView) {
                    JumpToNowPill(
                        onClick = onJumpToNow,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .offset { IntOffset(0, -(page.maxValue - page.value).coerceIn(0, pillRise.roundToPx())) }
                            .padding(bottom = pillInset + bottomClearance),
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
    columnWidth: Dp,
    rulerHeight: Dp,
    timelineTotalWidth: Dp,
    horizontalScroll: ScrollState,
) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val base = LocalTextStyle.current
    val tickStyle = base.merge(TextStyle(fontSize = 11.sp, lineHeight = 14.sp))
    val headerFit = remember(measurer, density, base, columnWidth) {
        val wanted = measurer.measure("Channel", base.merge(TextStyle(fontSize = 10.sp, fontWeight = FontWeight.SemiBold)), softWrap = false).size.width
        val room = with(density) { (columnWidth - 12.dp).toPx() }
        minOf(1f, room / wanted.coerceAtLeast(1))
    }
    val nowStyle = base.merge(TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold))
    val nowLabel = if (nowInRange && now != null) liveTime(now) else null
    val nowTagWidth = remember(measurer, density, nowLabel, base) {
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
            Modifier.width(columnWidth).fillMaxHeight(),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                "Channel",
                Modifier.padding(start = 4.dp),
                fontSize = 10.sp * headerFit,
                lineHeight = 14.sp * headerFit,
                fontWeight = FontWeight.SemiBold,
                color = Palette.secondary,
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
private fun PhoneGuideRowTrack(
    channel: LiveChannel,
    blocks: List<LiveGridBlock>,
    origin: Int,
    now: Int?,
    nowInRange: Boolean,
    chosen: LiveGridBlock?,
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
                val inset = (scrollDp - blockLeft).coerceIn(0.dp, (blockWidth - 72.dp).coerceAtLeast(0.dp))
                val programme = (block as? LiveGridProgramme)?.program
                key(block.begin, programme?.id ?: "open") {
                    var focused by remember { mutableStateOf(false) }
                    val keyboardFocus = isKeyboardFocusVisible()
                    val mark = when { focused && keyboardFocus -> LiveGuideMark.Lit; block == chosen -> LiveGuideMark.Ringed; else -> LiveGuideMark.None }
                    val place = Modifier.offset(x = blockLeft).width(blockWidth).fillMaxHeight().onFocusChanged { focused = it.isFocused }
                    if (programme == null) LiveGuideLiveBlock(channel, mark, place, inset) { onActivate(block) }
                    else LiveGuideProgrammeBlock(programme, mark, now != null && liveGridOnNow(block, now), place,
                        clipped = programme.start < origin || scrollDp > blockLeft + 1.dp, inset = inset) { onActivate(block) }
                }
            }
            if (nowInRange && now != null) {
                Box(Modifier.offset(x = PhoneGuideMinuteWidth * (now - origin)).width(2.dp).fillMaxHeight().background(LiveRed))
            }
        }
    }
}

@Composable
private fun PhoneGuideRow(
    channel: LiveChannel,
    chosen: Boolean,
    playing: Boolean,
    columnWidth: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    track: @Composable () -> Unit,
) {
    var hasFocus by remember { mutableStateOf(false) }
    val keyboardFocus = isKeyboardFocusVisible()
    val focused = hasFocus && keyboardFocus
    val ring = when { focused -> Palette.text; chosen -> Palette.accent; else -> null }
    val description = listOfNotNull(channel.number, channel.name).joinToString(" ")
    OwnFocusTreatment {
        Box(
            modifier
                .pageRow()
                .fillMaxWidth()
                .clip(PhoneGuideRowShape)
                .then(if (ring != null) Modifier.border(if (focused) 1.5.dp else 2.5.dp, ring, PhoneGuideRowShape) else Modifier)
                .onFocusChanged { hasFocus = it.isFocused }
                .semantics { contentDescription = description }
                .pointerClickable(shape = PhoneGuideRowShape, onClick = onClick),
        ) {
            Box(Modifier.matchParentSize()) {
                PhoneGuideChannelTile(channel, chosen || focused, playing, Modifier.width(columnWidth).fillMaxHeight())
            }
            Column(Modifier.fillMaxWidth().padding(start = columnWidth + PhoneGuideGap)) {
                PhoneGuideNameStrip(channel)
                track()
            }
        }
    }
}

@Composable
internal fun PhoneGuideChannelTile(channel: LiveChannel, marked: Boolean, playing: Boolean, modifier: Modifier) {
    Column(
        modifier.testTag(PhoneGuideChannelTileTag).clip(PhoneGuideRowShape).background(if (marked) Palette.raised else Palette.surface),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        LiveGuideLogo(channel, 40.dp, 24.dp, 9.sp)
        channel.number?.let {
            Text(it, fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false,
                color = if (playing) TvGuidePlaying else Palette.secondary)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhoneGuideNameStrip(channel: LiveChannel) {
    FlowRow(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = PhoneGuideNamePadding, bottom = PhoneGuideNamePadding),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(channel.name, fontSize = 12.sp, lineHeight = PhoneGuideNameLine, fontWeight = FontWeight.SemiBold,
            color = if (channel.isOffline() || channel.emptySlot) Palette.tertiary else Palette.text)
        LiveChannelMetaBadges(channel)
        if (channel.favorite) FavouriteStar(true, 11.dp, Palette.accent)
        channel.category?.takeIf { it.isNotBlank() }?.let {
            Text(it, fontSize = 11.sp, lineHeight = 15.sp, color = Palette.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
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
            .padding(horizontal = 16.dp, vertical = PhoneGuidePillPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(7.dp).background(LiveRed, CircleShape))
        Text(
            "Jump to now",
            fontSize = 13.sp,
            lineHeight = PhoneGuidePillLine,
            fontWeight = FontWeight.Bold,
            color = Palette.background,
            maxLines = 1,
            softWrap = false,
        )
    }
}
