package org.viptv.app.features.live

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.LocalTvScale
import org.viptv.app.components.PageRestoreState
import org.viptv.app.components.TvAction
import org.viptv.app.components.claim
import org.viptv.app.components.rememberPageRestore
import org.viptv.app.components.rememberTvTabPage
import org.viptv.app.components.tvTabPage
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette

@Composable
internal fun TvLiveScreen(channels: List<LiveChannel>, now: Int?, watch: (LiveChannel) -> Unit,
    categories: List<String> = channels.mapNotNull { it.category }.distinct(), groupLabels: Map<String, String> = emptyMap(),
    groupChanged: ((String?) -> Unit)? = null, group: String? = null, more: (() -> Unit)? = null, busy: Boolean = false,
    favoriteChanged: ((LiveChannel) -> Unit)? = null, favoritesOnly: Boolean = false, favoritesFilter: (() -> Unit)? = null,
    sources: Map<String, String> = emptyMap(), selectedSource: String? = null, sourceChanged: ((String?) -> Unit)? = null,
    spread: LiveSpread = LiveSpread.Channels, noChannelsReason: String? = null, noChannelsRetry: (() -> Unit)? = null,
    sourceIntegrations: (() -> Unit)? = null, statusNotice: String? = null, noticeRetry: (() -> Unit)? = null,
    search: String = "", searchChanged: ((String) -> Unit)? = null,
    recent: List<String> = emptyList(), recentChannels: List<LiveChannel> = emptyList(), recentWanted: () -> Unit = {}, playing: LiveChannel? = null, video: (@Composable (Modifier) -> Unit)? = null,
    resume: () -> Unit = {}, guidesWanted: (List<LiveChannel>) -> Unit = {}, pageError: String? = null,
    restore: PageRestoreState = rememberPageRestore("live"),
    organize: (() -> Unit)? = null, modeSummary: LiveModeSummary? = null,
    chooseSources: ((LiveChannel) -> Unit)? = null) {
    var category by rememberLiveCategory(groupChanged != null, group, selectedSource)
    var recentOnly by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<String?>(null) }
    val chooseSource: ((String?) -> Unit)? = sourceChanged?.let { change -> { id -> category = AllGroups; recentOnly = false; change(id) } }
    val groups = liveCategoryChips(if (groupLabels.isNotEmpty()) groupLabels else categories.distinct().associateWith { it }, category, channels)
    val activeCategory = if (groupChanged != null) category else category.takeIf { it == AllGroups || it in groups } ?: AllGroups
    val draft = searchChanged?.let { rememberLiveSearchDraft(search, it) }
    val filtered = channels.filter { (!favoritesOnly || it.favorite) && (groupChanged != null || activeCategory == AllGroups || (it.groupId ?: it.category) == activeCategory) && draft?.matches(it) != false }
    val visible = if (recentOnly) recent.mapNotNull { id -> filtered.find { it.id == id } ?: recentChannels.find { channel -> channel.id == id &&
        (selectedSource == null || channel.connectionId == selectedSource) && (!favoritesOnly || channel.favorite) &&
        channel.card.title.contains(search.trim(), ignoreCase = true) && draft?.matches(channel) != false } } else filtered
    LaunchedEffect(recentOnly, recent) { if (recentOnly) recentWanted() }
    val actual = when { recentOnly -> "recent"; favoritesOnly -> "favourites"; activeCategory == AllGroups -> "all"; else -> "group:$activeCategory" }
    LaunchedEffect(actual) { chosen = null }
    val shown = chosen ?: actual
    val grid = remember { TvLiveGridState() }
    grid.preferred = restore.lastKey ?: (playing?.id ?: recent.firstOrNull())?.let { id -> visible.find { it.id == id }?.key() }
    grid.key?.let { key -> SideEffect { restore.mark(key, visible.indexOfFirst { it.key() == key }.coerceAtLeast(0)) } }
    val gridFocus = remember { FocusRequester() }; val chip = remember { FocusRequester() }
    val tabPage = rememberTvTabPage(Screen.Live, chip)
    var navEntry by remember { mutableStateOf(tabPage.enteredFromNav) }
    val searchField = remember { FocusRequester() }; val previewFocus = remember { FocusRequester() }
    val empty = remember { FocusRequester() }; val integrationsFocus = remember { FocusRequester() }
    val searchable = draft != null && (spread == LiveSpread.Channels || spread == LiveSpread.Filtered)
    val chipsOnly = spread.showsChannelRows()
    val minute = now ?: 0
    val hasRows = visible.isNotEmpty()
    LaunchedEffect(hasRows) {
        if (hasRows && !navEntry) gridFocus.claim()
    }
    fun reset() { if (favoritesOnly || activeCategory != AllGroups) groupChanged?.invoke(null); category = AllGroups }
    val chips = buildList {
        favoritesFilter?.let { filter -> add(TvGuideChip("favourites", "Favourites", shown == "favourites") {
            chosen = "favourites"; recentOnly = false; if (!favoritesOnly) filter() }) }
        add(TvGuideChip("recent", "Recent", shown == "recent") { chosen = "recent"; recentOnly = true; reset() })
        add(TvGuideChip("all", "All channels", shown == "all") { chosen = "all"; recentOnly = false; reset() })
        groups.forEach { (id, label) -> add(TvGuideChip("group:$id", label, shown == "group:$id") {
            chosen = "group:$id"; recentOnly = false; category = id; groupChanged?.invoke(id) }) }
        if (chooseSource != null && sources.size > 1) {
            add(TvGuideChip("source:all", AllSources, selectedSource == null) { chooseSource(null) })
            sources.forEach { (id, name) ->
                add(TvGuideChip("source:$id", name, id == selectedSource) { chooseSource(id) })
            }
        }
        if (organize != null) add(TvGuideChip("organize", "Organize", false) { organize() })
    }
    BoxWithConstraints(Modifier.fillMaxSize().onFocusChanged { if (it.hasFocus) navEntry = false }.tvTabPage(tabPage) {
        grid.top = 0; grid.expanded = false
        visible.firstOrNull()?.let { grid.key = it.key() }
    }) {
        val scale = maxWidth / 1920.dp
        if (chipsOnly) {
            val organizeForBar = organize.takeIf { spread == LiveSpread.NoChannels }
            val hasFilters = (sourceChanged != null && sources.size > 1) || organizeForBar != null
            Box(Modifier.fillMaxSize().focusProperties { onEnter = { when {
                noChannelsRetry != null -> empty.requestFocus()
                hasFilters -> chip.requestFocus()
                sourceIntegrations != null -> integrationsFocus.requestFocus()
            } } }.focusGroup()) {
                Column(Modifier.fillMaxSize().padding(start = 96.dp * scale, end = 96.dp * scale, top = if (hasFilters) 24.dp * scale else 60.dp * scale),
                    verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                    if (hasFilters) Box(Modifier.fillMaxWidth().then(tabPage.topControls()).focusGroup()) {
                        CompositionLocalProvider(LocalTvScale provides scale) {
                            LiveFilters(emptyMap(), null, { _ -> }, false, null, {}, sources, selectedSource, chooseSource, organize = organizeForBar, entry = chip)
                        }
                    }
                    CompositionLocalProvider(LocalTvScale provides scale) {
                        statusNotice?.let { message -> TvLiveNotice(message, noticeRetry, busy, scale) }
                    }
                    if (spread == LiveSpread.Loading) LiveChannelSkeletons(true, scale, false)
                    else if (spread == LiveSpread.Failed) LiveLoadFailed(true, scale, false, noChannelsReason, noChannelsRetry, sourceIntegrations, empty, integrationsFocus)
                    else LiveNoChannels(true, scale, false, noChannelsReason, noChannelsRetry, sourceIntegrations, empty, integrationsFocus)
                }
            }
            return@BoxWithConstraints
        }
        val limit = remember(visible) { liveGridLimit(visible.map { it.programs }) }
        val target = grid.target(visible, limit)
        Column(Modifier.fillMaxSize().padding(start = 96.dp * scale, end = 96.dp * scale, top = 24.dp * scale)
            .focusProperties { onEnter = {
                if (requestedFocusDirection != FocusDirection.Enter) { if (visible.isNotEmpty()) gridFocus.requestFocus() else chip.requestFocus() }
            } }.focusGroup()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 290.dp * scale), horizontalArrangement = Arrangement.spacedBy(48.dp * scale)) {
                TvGuidePanel(target, minute, scale, grid.expanded, Modifier.weight(1f).padding(top = 8.dp * scale), modeSummary = modeSummary)
                TvGuidePreview(playing, target?.channel, scale, previewFocus, chip, resume, video)
            }
            Spacer(Modifier.height(18.dp * scale))
            CompositionLocalProvider(LocalTvScale provides scale) {
                statusNotice?.let { message ->
                    TvLiveNotice(message, noticeRetry, busy, scale)
                    Spacer(Modifier.height(14.dp * scale))
                }
                Row(tabPage.topControls(), horizontalArrangement = Arrangement.spacedBy(16.dp * scale), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    if (searchable) TvLiveSearchField(draft, scale, Modifier.width(420.dp * scale), requester = searchField,
                        down = gridFocus.takeIf { visible.isNotEmpty() })
                    TvGuideChips(chips, scale, chip, gridFocus.takeIf { visible.isNotEmpty() }, previewFocus.takeIf { playing != null }, Modifier.weight(1f))
                }
            }
            Spacer(Modifier.height(14.dp * scale))
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when {
                    visible.isEmpty() && (draft?.typing == true || spread == LiveSpread.Loading) -> LiveChannelSkeletons(true, scale, false)
                    visible.isEmpty() && search.isNotBlank() && draft != null -> LiveSearchEmpty(true, scale, false, Modifier.fillMaxSize(), draft::clear)
                    visible.isEmpty() -> LiveFilteredEmpty(true, scale, false, favoritesOnly, busy, sources[selectedSource]) {
                        chosen = "all"; recentOnly = false; reset()
                    }
                    else -> TvGuideGrid(visible, grid, minute, scale, playing?.id, gridFocus, chip, watch, resume, favoriteChanged,
                        guidesWanted, more, busy, pageError, Modifier.fillMaxSize(), chooseSources = chooseSources)
                }
            }
        }
    }
}

@Composable
internal fun TvLiveNotice(message: String, retry: (() -> Unit)?, busy: Boolean, scale: Float, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().heightIn(min = 52.dp * scale).clip(RoundedCornerShape(12.dp * scale))
        .background(Palette.surface).padding(horizontal = 20.dp * scale, vertical = 10.dp * scale),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
        Text(message, Modifier.weight(1f), color = Palette.secondary, fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        retry?.let { action ->
            TvAction(Modifier.heightIn(min = 48.dp * scale), scale, enabled = !busy, activate = action,
                contentPadding = PaddingValues(horizontal = 20.dp * scale, vertical = 10.dp * scale)) { ink ->
                Text("Retry", color = ink, fontSize = (19 * scale).sp, lineHeight = (24 * scale).sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
