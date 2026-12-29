package org.viptv.app.features.library

import org.viptv.app.components.rememberPageGridState
import org.viptv.app.components.PosterSkeleton
import org.viptv.app.components.FocusLazyVerticalGrid as LazyVerticalGrid
import org.viptv.app.components.tvGridItem
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.features.browse.rememberCatalogGrid
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Bookmark
import com.composables.icons.lucide.ChevronRight
import com.composables.icons.lucide.CloudOff
import com.composables.icons.lucide.History
import com.composables.icons.lucide.Lucide
import org.viptv.app.components.TvAction
import org.viptv.app.components.ListRemoval
import org.viptv.app.components.ListRemovalConfirmation
import org.viptv.app.components.LocalListRemoval
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.LocalTvScale
import org.viptv.app.components.PageRestore
import org.viptv.app.components.PageState
import org.viptv.app.components.PageStateAction
import org.viptv.app.components.PageStateLayout
import org.viptv.app.components.SegmentedControl
import org.viptv.app.components.pageAnchor
import org.viptv.app.components.rememberPageRestore
import org.viptv.app.components.rememberTvTabPage
import org.viptv.app.components.tvSurfaceInk
import org.viptv.app.components.tvTabPage
import org.viptv.app.state.Screen
import org.viptv.app.state.continueTarget
import org.viptv.app.state.saveTarget
import org.viptv.app.components.ServerMessages
import org.viptv.app.features.continuewatching.ContinueWatchingRemoval
import org.viptv.app.features.continuewatching.ContinueWatchingState
import org.viptv.app.features.home.TvCatalogCard
import org.viptv.app.features.home.TvHomeSkeletonCard
import org.viptv.app.components.AutomaticPage
import org.viptv.app.components.ListEndFooter
import org.viptv.app.components.ListPageState
import org.viptv.app.components.claim
import org.viptv.app.components.landOnItem
import org.viptv.app.components.shows
import org.viptv.app.components.rememberTvStandIn
import org.viptv.app.components.ListSkeletonTile
import org.viptv.app.components.loadingRow
import org.viptv.app.components.ListsLoading
import org.viptv.app.components.TvCardName
import org.viptv.app.components.TvStandInTile
import org.viptv.app.components.LIST_TITLES
import org.viptv.app.components.listPageState
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

private const val LIBRARY_COLUMNS = 7
private const val CONTINUE_COLUMNS = 4
private const val CONTINUE_GAP = 24f
private const val CONTINUE_CARD_WIDTH = (1728f - CONTINUE_GAP * (CONTINUE_COLUMNS - 1)) / CONTINUE_COLUMNS

@Composable
internal fun TvLibraryScreen(cards: List<Card>, available: Boolean, open: (Card) -> Unit, home: () -> Unit,
    lastWatched: Map<String, Long> = emptyMap(), snapshot: org.viptv.engine.wire.LibrarySnapshot? = null,
    query: org.viptv.engine.wire.LibraryQuery = org.viptv.app.connection.defaultLibraryQuery(),
    changeQuery: (org.viptv.engine.wire.LibraryQuery) -> Unit = {}, more: (() -> Unit)? = null, busy: Boolean = false, error: String? = null,
    remove: ((Card) -> Unit)? = null, retry: () -> Unit = {}, pageError: String? = null,
    segment: MyListSegment = MyListSegment.Saved, selectSegment: (MyListSegment) -> Unit = {},
    continueWatching: ContinueWatchingSection? = null, history: () -> Unit = {}) {
    key(segment) {
        TvLibraryBody(cards, available, open, home, lastWatched, snapshot, query, changeQuery, more, busy, error, remove, retry,
            pageError, segment, selectSegment, continueWatching, history)
    }
}

@Composable
private fun TvLibraryBody(cards: List<Card>, available: Boolean, open: (Card) -> Unit, home: () -> Unit,
    lastWatched: Map<String, Long>, snapshot: org.viptv.engine.wire.LibrarySnapshot?,
    query: org.viptv.engine.wire.LibraryQuery, changeQuery: (org.viptv.engine.wire.LibraryQuery) -> Unit,
    more: (() -> Unit)?, busy: Boolean, error: String?, remove: ((Card) -> Unit)?, retry: () -> Unit, pageError: String?,
    segment: MyListSegment, selectSegment: (MyListSegment) -> Unit, continueWatching: ContinueWatchingSection?,
    history: () -> Unit) {
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val saved = segment == MyListSegment.Saved
    val section = continueWatching
    var filter by remember { mutableStateOf("All") }
    var sort by remember { mutableStateOf(if (lastWatched.isEmpty()) "Date added" else "Last watched") }
    val segmentEntry = remember { FocusRequester() }
    val selectedFilter = remember { FocusRequester() }
    val gridFocus = remember { FocusRequester() }
    val action = remember { FocusRequester() }
    var lastFocused by remember { mutableStateOf<Card?>(null) }
    var confirming by remember { mutableStateOf<Card?>(null) }
    val visible = remember(cards, saved, snapshot, filter, sort, lastWatched) {
        val filtered = if (snapshot != null || filter == "All") cards else cards.filter { it.identity.kind == if (filter == "Movies") "movie" else "series" }
        when {
            !saved -> emptyList()
            snapshot != null -> cards
            else -> when (sort) {
                "A–Z" -> filtered.sortedBy { it.title.lowercase() }
                "Z–A" -> filtered.sortedByDescending { it.title.lowercase() }
                "Last watched" -> filtered.sortedByDescending { lastWatched[it.identity.id] ?: Long.MIN_VALUE }
                else -> filtered
            }
        }.distinctBy(::cardLookupKey)
    }
    val continueCards = remember(section?.page?.cards) { section?.page?.cards.orEmpty().distinctBy(::cardLookupKey) }
    val shown = if (saved) visible else continueCards
    val columns = if (saved) LIBRARY_COLUMNS else CONTINUE_COLUMNS
    val grid = rememberPageGridState()
    val tabPage = rememberTvTabPage(Screen.Library, segmentEntry)
    val restore = rememberPageRestore(if (saved) "library" else "continue")
    val collection = rememberCatalogGrid(Screen.Library.takeIf { saved }, shown, grid, restore)
    val empty = libraryEmptyState(snapshot, query, available)
    val pageState = if (saved) listPageState(visible.size, busy, error,
        answered = snapshot != null && (!busy || snapshot.query.sameList(query))) else section?.page?.state ?: ListPageState.Empty
    val moreAction = if (saved) more else section?.more
    val barBusy = if (saved) busy else section?.page?.busy ?: false
    val removeAction = if (saved) remove else section?.remove
    val removal = remember(remove, saved) {
        remove?.let { ListRemoval(REMOVE_LIBRARY_LABEL, replacesSave = true) { card -> confirming = card } }
    }
    val continueRemoval = remember(section?.remove) { ContinueWatchingRemoval(section?.remove) }
    suspend fun claim(requester: FocusRequester) {
        repeat(30) { if (runCatching { requester.requestFocus() }.getOrDefault(false)) return; withFrameNanos { } }
    }
    val standIn = rememberTvStandIn(pageState, page = saved, failure = action) { if (shown.isEmpty()) action.claim() else restore.focus.claim() }
    PageRestore(grid, restore, claimOnEntry = true, stayOnNav = tabPage.enteredFromNav || standIn.movedAway, target = {
        if (!saved && section?.page?.loaded == false) null else collection.landing()
    })
    if (!saved) LaunchedEffect(continueCards.isEmpty(), pageState) {
        if (continueCards.isEmpty() && pageState != ListPageState.Loading && !standIn.movedAway) claim(action)
    } else LaunchedEffect(shown.isEmpty(), pageState) {
        if (shown.isEmpty() && pageState != ListPageState.Loading && !standIn.held && !standIn.movedAway) claim(segmentEntry)
    }
    val mutations = LocalPendingMutation.current
    var gone by remember { mutableStateOf<Card?>(null) }
    var landed by remember { mutableStateOf<Card?>(null) }
    var gridHasRemote by remember { mutableStateOf(false) }
    LaunchedEffect(shown) {
        gone?.let { card ->
            val index = collection.keys.indexOf(cardLookupKey(card))
            if (index < 0) return@let
            gone = null
            val moved = landed != null && !(gridHasRemote && lastFocused == landed)
            if (moved || mutations.failure(if (saved) saveTarget(card) else continueTarget(card)) == null) return@let
            restore.mark(cardLookupKey(card), index)
            withFrameNanos { }
            grid.landOnItem(index + collection.extra)
            claim(restore.focus)
            return@LaunchedEffect
        }
        val lost = lastFocused ?: return@LaunchedEffect
        if (cardLookupKey(lost) in collection.keys) return@LaunchedEffect
        gone = lost
        landed = null
        if (shown.isEmpty()) return@LaunchedEffect
        lastFocused = null
        claim(restore.focus)
        landed = lastFocused
    }
    AutomaticPage(shown.size, barBusy, moreAction) { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) - collection.extra }
    BoxWithConstraints(Modifier.fillMaxSize().tvTabPage(tabPage, restore) { grid.scrollToItem(0) }) {
        val scale = maxWidth / 1920.dp
        val hasFilters = saved && (snapshot == null || snapshot.hasFilterChips(query))
        val belowFilters = if (pageState == ListPageState.Failed || pageState == ListPageState.Empty) action
            else collection.entry(gridFocus).takeIf { shown.isNotEmpty() }
        val belowSegments = if (hasFilters) selectedFilter else belowFilters
        val aboveBody = if (hasFilters) selectedFilter else segmentEntry
        CompositionLocalProvider(LocalTvScale provides scale, LocalListRemoval provides if (saved) removal else continueRemoval.offer) {
            Column(Modifier.fillMaxSize().focusGroup()
                .padding(horizontal = 96.dp * scale).padding(top = 8.dp * scale)) {
                Row(Modifier.fillMaxWidth().then(tabPage.topControls()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    SegmentedControl(MyListSegmentLabels, segmentIndex(segment), { index -> selectSegment(MyListSegment.entries[index]) },
                        down = belowSegments, entry = segmentEntry)
                    if (saved) TvLibraryHistoryRow(scale, down = belowSegments, open = history)
                }
                Spacer(Modifier.height(24.dp * scale))
                if (saved) {
                    if (snapshot != null) LibraryFilterBar(snapshot, query, changeQuery, down = belowFilters, up = segmentEntry, entry = selectedFilter)
                    else LibraryControls(filter, { filter = it }, sort, { sort = it }, watchedAvailable = lastWatched.isNotEmpty(),
                        down = belowFilters, up = segmentEntry, entry = selectedFilter)
                    Spacer(Modifier.height(32.dp * scale))
                    if (pageState != ListPageState.Failed) (error ?: snapshot?.reason?.let { ServerMessages.human(it, ServerMessages.LIST_REASON) })?.let {
                        Text(it, color = if (error != null) Palette.danger else Palette.secondary, fontSize = (24 * scale).sp)
                    }
                }
                if (!saved && (pageState == ListPageState.Failed || pageState == ListPageState.Empty)) {
                    ContinueWatchingState(pageState, section?.page?.error, { section?.retry?.invoke() },
                        { section?.home?.invoke() ?: home() }, standIn.watch().weight(1f), layout = PageStateLayout.Tv,
                        scale = scale, focus = action, up = segmentEntry, requestFocus = !standIn.movedAway)
                } else if (saved && pageState == ListPageState.Loading) {
                    PosterSkeleton(false, Modifier.width(1720.dp * scale).weight(1f), columns = LIBRARY_COLUMNS,
                        gap = 16.dp * scale, verticalGap = 22.dp * scale, rows = 2, remote = standIn.placeholder, scale = scale)
                } else if (pageState == ListPageState.Loading) {
                    TvContinueWatchingSkeleton(scale, Modifier.weight(1f), remote = standIn.placeholder)
                } else if (pageState == ListPageState.Failed) {
                    PageState(
                        icon = Lucide.CloudOff,
                        title = MY_LIST_FAILED_TITLE,
                        message = error.orEmpty(),
                        actions = listOf(PageStateAction("Try again", primary = true, activate = retry)),
                        modifier = standIn.watch().weight(1f),
                        layout = PageStateLayout.Tv,
                        scale = scale,
                        focus = action,
                        requestFocus = false,
                        up = aboveBody,
                    )
                } else if (pageState == ListPageState.Empty) {
                    PageState(
                        icon = Lucide.Bookmark,
                        title = empty.title,
                        message = empty.message,
                        actions = listOf(PageStateAction(if (empty.clearFilters) "Clear filters" else "Browse Home", primary = true) {
                            if (empty.clearFilters) changeQuery(org.viptv.app.connection.defaultLibraryQuery().copy(source = query.source)) else home()
                        }),
                        modifier = Modifier.weight(1f),
                        layout = PageStateLayout.Tv,
                        scale = scale,
                        focus = action,
                        requestFocus = false,
                        up = aboveBody,
                    )
                } else {
                    LazyVerticalGrid(GridCells.Fixed(columns), (if (saved) Modifier.width(1720.dp * scale) else Modifier.fillMaxWidth())
                        .weight(1f).onFocusChanged { gridHasRemote = it.hasFocus }.focusGroup(),
                        state = grid,
                        entry = gridFocus, cardIndices = collection.cardIndices,
                        horizontalArrangement = Arrangement.spacedBy((if (saved) 16f else CONTINUE_GAP).dp * scale),
                        verticalArrangement = Arrangement.spacedBy((if (saved) 22f else 16f).dp * scale),
                        contentPadding = PaddingValues(top = if (saved) 0.dp else 8.dp * scale, bottom = 8.dp * scale)) {
                        collection.header(this, shown, open, above = aboveBody)
                        if (saved) itemsIndexed(visible, key = { index, _ -> collection.keys[index] }) { index, card ->
                            val key = collection.keys[index]
                            TvCatalogCard(card, scale, true, Modifier.tvGridItem(index)
                                .then(collection.card(index))
                                .focusProperties {
                                    if (index < LIBRARY_COLUMNS) up = aboveBody
                                    if (index % LIBRARY_COLUMNS == LIBRARY_COLUMNS - 1) { if (rtl) left = FocusRequester.Cancel else right = FocusRequester.Cancel }
                                }, { lastFocused = it }, { restore.mark(key, index); open(it) },
                                onUp = collection.returnToCollection(index, LIBRARY_COLUMNS))
                        } else {
                            val activate = section?.play ?: {}
                            itemsIndexed(continueCards, key = { _, card -> cardLookupKey(card) }, contentType = { _, _ -> "wide" }) { index, card ->
                                TvCatalogCard(card, scale, false, Modifier.tvGridItem(index)
                                    .then(collection.card(index))
                                    .focusProperties {
                                        if (index < CONTINUE_COLUMNS) up = segmentEntry
                                        if (index % CONTINUE_COLUMNS == CONTINUE_COLUMNS - 1) { if (rtl) left = FocusRequester.Cancel else right = FocusRequester.Cancel }
                                    },
                                    { lastFocused = it }, { restore.mark(cardLookupKey(card), index); activate(card) },
                                    artworkWidth = CONTINUE_CARD_WIDTH.dp * scale,
                                    info = open)
                            }
                        }
                        val footerError = if (saved) pageError else section?.page?.pageError
                        if (shown.isNotEmpty() && !barBusy && footerError != null) item(span = { GridItemSpan(maxLineSpan) }, key = "footer") {
                            ListEndFooter(failed = true, retry = moreAction ?: retry, noun = LIST_TITLES, modifier = Modifier.fillMaxWidth(), television = true, scale = scale)
                        } else if (shown.isNotEmpty() && barBusy) item(span = { GridItemSpan(maxLineSpan) }, key = "footer") {
                            ListEndFooter(loading = true, noun = LIST_TITLES, modifier = Modifier.fillMaxWidth(), television = true, scale = scale)
                        } else if (shown.isNotEmpty() && !barBusy && footerError == null && moreAction == null) item(span = { GridItemSpan(maxLineSpan) }, key = "footer") {
                            ListEndFooter(ended = true, noun = LIST_TITLES, modifier = Modifier.fillMaxWidth(), television = true, scale = scale)
                        }
                    }
                }
            }
            if (saved) confirming?.let { card ->
                ListRemovalConfirmation(card, REMOVE_LIBRARY_LABEL, confirm = { confirming = null; remove?.invoke(card) },
                    dismiss = { confirming = null }, television = true, scale = scale)
            } else continueRemoval.confirmation(television = true, scale = scale)
        }
    }
}

@Composable
private fun TvContinueWatchingSkeleton(scale: Float, modifier: Modifier, remote: Modifier?) {
    val resting = remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().clipToBounds().semantics { contentDescription = ListsLoading }
        .padding(top = 8.dp * scale).wrapContentHeight(Alignment.Top, unbounded = true),
        verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
        repeat(3) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(CONTINUE_GAP.dp * scale)) {
                repeat(CONTINUE_COLUMNS) { column ->
                    val held = remote.takeIf { row == 0 && column == 0 }
                    val artwork = Modifier.fillMaxWidth().aspectRatio(16f / 9)
                    Column(Modifier.loadingRow().width(CONTINUE_CARD_WIDTH.dp * scale)) {
                        if (held != null) TvStandInTile(held.then(artwork), scale, 10.dp * scale, ListsLoading) {
                            ListSkeletonTile(Modifier.fillMaxSize(), radius = 10.dp * scale)
                        } else ListSkeletonTile(artwork, radius = 10.dp * scale)
                        Box(Modifier.clearAndSetSemantics {}) {
                            TvCardName("", resting, scale) { Text("", fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvLibraryHistoryRow(scale: Float, down: FocusRequester?, open: () -> Unit) {
    TvAction(
        Modifier.heightIn(min = 56.dp * scale)
            .then(if (down != null) Modifier.focusProperties { this.down = down } else Modifier),
        scale,
        activate = open,
        background = Palette.surface,
        cornerRadius = 16.dp * scale,
        contentPadding = PaddingValues(horizontal = 20.dp * scale, vertical = 10.dp * scale),
    ) { ink ->
        val secondary = tvSurfaceInk().secondary
        Icon(Lucide.History, null, Modifier.size(24.dp * scale), tint = ink)
        Spacer(Modifier.width(12.dp * scale))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp * scale)) {
            Text("History", color = ink, fontSize = (22 * scale).sp, lineHeight = (26 * scale).sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            Text("Everything you've played", color = secondary, fontSize = (18 * scale).sp,
                lineHeight = (22 * scale).sp, maxLines = 1, softWrap = false)
        }
        Spacer(Modifier.width(12.dp * scale))
        Icon(Lucide.ChevronRight, null, Modifier.size(22.dp * scale), tint = secondary)
    }
}