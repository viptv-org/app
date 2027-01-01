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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CompletableDeferred
import org.viptv.app.components.LocalTvScale
import org.viptv.app.components.LocalTvTabFocus
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.PageRestoreState
import org.viptv.app.components.TextButton
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvUnreadPart
import org.viptv.app.components.UnreadPart
import org.viptv.app.components.claim
import org.viptv.app.components.rememberPageRestore
import org.viptv.app.components.rememberTvTabPage
import org.viptv.app.components.tvTabPage
import org.viptv.app.state.Screen
import org.viptv.app.state.liveFavoriteTarget
import org.viptv.app.theme.Palette

internal const val LiveRecentGroup = "viptv:recent"
private const val LiveTvControlScale = .75f

@Composable
internal fun TvLiveScreen(channels: List<LiveChannel>, now: Int?, watch: (LiveChannel) -> Unit,
    categories: List<String> = channels.mapNotNull { it.category }.distinct(), groupLabels: Map<String, String> = emptyMap(),
    groupChanged: ((String?) -> Unit)? = null, group: String? = null, more: (() -> Unit)? = null, busy: Boolean = false,
    favoriteChanged: ((LiveChannel) -> Unit)? = null, favoritesOnly: Boolean = false, favoritesFilter: (() -> Unit)? = null,
    sources: Map<String, String> = emptyMap(), selectedSource: String? = null, sourceChanged: ((String?) -> Unit)? = null,
    spread: LiveSpread = LiveSpread.Channels, noChannelsReason: String? = null, noChannelsRetry: (() -> Unit)? = null,
    sourceIntegrations: (() -> Unit)? = null, statusNotice: String? = null, noticeRetry: (() -> Unit)? = null, unreadAccess: UnreadPart? = null,
    search: String = "", searchChanged: ((String) -> Unit)? = null,
    recent: List<String> = emptyList(), recentChannels: List<LiveChannel> = emptyList(), recentWanted: () -> Unit = {}, playing: LiveChannel? = null, video: (@Composable (Modifier) -> Unit)? = null,
    resume: () -> Unit = {}, guidesWanted: (List<LiveChannel>) -> Unit = {}, pageError: String? = null,
    restore: PageRestoreState = rememberPageRestore("live"),
    organize: (() -> Unit)? = null, modeSummary: LiveModeSummary? = null,
    chooseSources: ((LiveChannel) -> Unit)? = null) {
    val chip = remember { FocusRequester() }
    val tabPage = rememberTvTabPage(Screen.Live, chip)
    val controls = rememberLiveControls(channels, groupLabels, categories, groupChanged, group, favoritesOnly, favoritesFilter,
        selectedSource, sourceChanged, spread, search, searchChanged, recent, recentChannels, recentWanted,
        startOver = tabPage.enteredFromNav)
    val visible = controls.visible
    val draft = controls.draft
    val grid = rememberTvLiveGrid(startOver = tabPage.enteredFromNav)
    grid.preferred = restore.lastKey ?: (playing?.id ?: recent.firstOrNull())?.let { id -> visible.find { it.id == id }?.key() }
    grid.key?.let { key -> SideEffect { restore.mark(key, visible.indexOfFirst { it.key() == key }.coerceAtLeast(0)) } }
    val gridFocus = remember { FocusRequester() }
    val tabFocus = LocalTvTabFocus.current
    val tab = tabFocus?.tab
    var navEntry by remember { mutableStateOf(tabPage.enteredFromNav) }
    var pageFocused by remember { mutableStateOf(false) }
    var pageTookFocus by remember { mutableStateOf(false) }
    val searchField = remember { FocusRequester() }; val watchFocus = remember { FocusRequester() }; val tileFocus = remember { FocusRequester() }
    val previewFocus = remember { FocusRequester() }
    val unreadFocus = remember { FocusRequester() }
    val empty = remember { FocusRequester() }; val integrationsFocus = remember { FocusRequester() }
    var watchWanted by remember { mutableStateOf(0) }
    val searchable = draft != null && (spread == LiveSpread.Channels || spread == LiveSpread.Filtered)
    val searchTarget = searchField.takeIf { searchable }
    val chipsOnly = spread.showsChannelRows()
    val minute = now ?: 0
    val hasRows = visible.isNotEmpty()
    // The navigation's entry focus waits on this, so it must be in place before effects run.
    val landed = remember { CompletableDeferred<Boolean>().also { if (hasRows && !navEntry) tabFocus?.restoring = it } }
    DisposableEffect(landed) {
        onDispose {
            if (tabFocus?.restoring === landed) tabFocus.restoring = null
            landed.complete(false)
        }
    }
    LaunchedEffect(hasRows) {
        if (hasRows && !navEntry) try {
            landed.complete(gridFocus.claim { !pageTookFocus } || pageFocused)
        } finally { landed.complete(false) }
    }
    BoxWithConstraints(Modifier.fillMaxSize().onFocusChanged {
        pageFocused = it.hasFocus
        if (it.hasFocus) { navEntry = false; pageTookFocus = true }
    }.tvTabPage(tabPage, restore) {
        if (grid.focused) {
            grid.top = 0; grid.fullGuide = false
            visible.firstOrNull()?.let { grid.key = it.key() }
        }
    }) {
        val scale = maxWidth / 1920.dp
        val limit = remember(visible) { liveGridLimit(visible.map { it.programs }) }
        val target = grid.target(visible, limit)
        val selected = target?.channel
        val panel = !grid.fullGuide && selected != null
        val content = when {
            panel -> watchFocus
            hasRows -> gridFocus
            chipsOnly && noChannelsRetry != null -> empty
            chipsOnly && sourceIntegrations != null -> integrationsFocus
            else -> null
        }
        val down = if (unreadAccess == null) content else unreadFocus
        val outer = LocalDensity.current
        // The page is laid out on the web's 1920-wide grid; one dp here is one reference pixel.
        CompositionLocalProvider(LocalDensity provides Density(outer.density * scale, outer.fontScale), LocalTvScale provides LiveTvControlScale, LocalLiveGuideType provides LiveGuideType.Tv) {
            Column(Modifier.fillMaxSize().padding(start = 96.dp, end = 96.dp, top = 24.dp)
                .focusProperties { onEnter = {
                    if (requestedFocusDirection != FocusDirection.Enter) when {
                        hasRows -> gridFocus.requestFocus()
                        chipsOnly && noChannelsRetry != null -> empty.requestFocus()
                        else -> chip.requestFocus()
                    }
                } }.focusGroup(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(tabPage.topControls().focusGroup(), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    if (searchable) TvLiveSearchField(draft, .55f,
                        Modifier.width(460.dp).focusProperties { tab?.let { up = it } }, requester = searchField, down = chip)
                    else if (draft != null && spread == LiveSpread.Loading) LiveSearchSkeleton(Modifier.width(460.dp))
                    LiveFilters(controls.groupChoices, controls.chosenGroup, controls.chooseGroup, favoritesOnly, controls.favourites, controls.reset,
                        sources, selectedSource, controls.chooseSource, organize = organize, bleed = false, entry = chip,
                        down = down, up = tab, left = searchTarget, groupUp = searchTarget.takeIf { tab != null })
                }
                statusNotice?.let { message -> TvLiveNotice(message, noticeRetry, busy, LiveTvControlScale) }
                TvUnreadPart(unreadAccess, LiveTvControlScale, Modifier.focusProperties { up = chip; content?.let { this.down = it } },
                    requester = unreadFocus) { (content ?: chip).claim() }
                val awaited = !hasRows && (draft?.typing == true || spread.awaitsChannels(busy))
                if (awaited && !grid.fullGuide) LivePreviewSkeleton()
                if (panel && selected != null) {
                    val programme = (target.block as? LiveGridProgramme)?.program ?: selected.current(now)
                    val tune: () -> Unit = { if (selected.id == playing?.id) resume() else watch(selected) }
                    LivePreview(selected, programme, now, watch = tune, favourite = favoriteChanged?.let { save -> { save(selected) } },
                        guide = { grid.fullGuide = true }, chooseSources = chooseSources?.let { pick -> { pick(selected) } },
                        tile = playing?.let { on -> { modifier -> TvGuideTile(on, tileFocus, resume, video, modifier) } },
                        focus = LivePanelFocus(watchFocus, if (unreadAccess == null) chip else unreadFocus, gridFocus.takeIf { hasRows }))
                }
                if (grid.fullGuide) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    TextButton(onClick = { grid.fullGuide = false }, Modifier.focusRequester(previewFocus)
                        .focusProperties { up = chip; if (hasRows) this.down = gridFocus }) { Text("Show preview", fontSize = LiveGuideType.Tv.action) }
                    if (selected != null) MutationFailure(liveFavoriteTarget(selected.id), scale = 1.25f, retry = false)
                }
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    when {
                        spread == LiveSpread.Failed -> LiveLoadFailed(true, LiveTvControlScale, false, noChannelsReason, noChannelsRetry, sourceIntegrations, empty, integrationsFocus)
                        spread == LiveSpread.NoChannels -> LiveNoChannels(true, LiveTvControlScale, false, noChannelsReason, noChannelsRetry, sourceIntegrations, empty, integrationsFocus)
                        awaited -> LiveGuideSkeleton()
                        visible.isEmpty() && search.isNotBlank() && draft != null -> LiveSearchEmpty(true, LiveTvControlScale, false, Modifier.fillMaxSize(), draft::clear)
                        visible.isEmpty() -> LiveFilteredEmpty(true, LiveTvControlScale, false, favoritesOnly, busy, sources[selectedSource], controls.reset)
                        else -> TvGuideGrid(visible, grid, minute, playing?.id, gridFocus, chip, watch, resume, { grid.fullGuide = false; watchWanted++ }, favoriteChanged,
                            guidesWanted, more, busy, pageError, Modifier.fillMaxSize(), chooseSources = chooseSources)
                    }
                }
            }
        }
        LaunchedEffect(grid.fullGuide) { if (grid.fullGuide && hasRows) gridFocus.claim() }
        LaunchedEffect(watchWanted) { if (watchWanted > 0) watchFocus.claim() }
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
