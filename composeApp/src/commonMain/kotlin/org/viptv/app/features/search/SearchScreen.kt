package org.viptv.app.features.search

import org.viptv.app.components.pageBottomMargin
import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.rememberPageGridState
import org.viptv.app.components.responseSpec
import org.viptv.app.components.FocusLazyVerticalGrid as LazyVerticalGrid
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import org.viptv.app.components.FocusLazyRow as LazyRow
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed as rowItemsIndexed
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.TextUnit
import kotlinx.coroutines.launch
import org.viptv.app.components.LocalBottomClearance
import org.viptv.app.components.ScrollAwayHeader
import org.viptv.app.components.bodyMessage
import org.viptv.app.components.PageRestore
import org.viptv.app.components.PageRestoreState
import org.viptv.app.components.ListEntrance
import org.viptv.app.components.ListEndFooter
import org.viptv.app.components.LIST_TITLES
import org.viptv.app.components.ListPageState
import org.viptv.app.components.listPageState
import org.viptv.app.components.pageAnchor
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.components.pageGutter
import org.viptv.app.components.rememberPageRestore
import org.viptv.app.components.insetFocusOutline
import org.viptv.app.components.listItemEntrance
import org.viptv.app.components.rememberListEntrance
import org.viptv.app.features.home.CarouselArrows
import org.viptv.app.features.home.MediaCard
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.IntegrationConnection
import org.viptv.app.connection.SearchResultRow
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.ShelfSkeleton
import org.viptv.app.components.TapTargetMinimum
import org.viptv.app.components.ListsLoading
import org.viptv.app.components.cutOffBelow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

@Composable
fun SearchScreen(term: String, results: List<Card>, addons: List<IntegrationConnection>, busy: Boolean, error: String?, desktop: Boolean,
    query: (String) -> Unit, open: (Card) -> Unit, television: Boolean = false, editQuery: ((String) -> String) -> Unit,
    searchRows: List<SearchResultRow> = emptyList(), filters: Set<String> = emptySet(), filterChanged: (Set<String>) -> Unit = {},
    focusResults: Boolean = false, retry: (() -> Unit)? = null,
    recentSearches: List<String> = emptyList(), trendingSearches: List<String> = emptyList(),
    clearRecents: () -> Unit = {}, submit: () -> Unit = {},
    browser: Boolean = false, tablet: Boolean = false, systemSearch: Long = 0) {
    if (television) {
        TvSearchScreen(term, results, addons, busy, error, query, open, editQuery, searchRows = searchRows, focusResults = focusResults,
            filters = filters, filterChanged = filterChanged, retry = retry, recentSearches = recentSearches,
            trendingSearches = trendingSearches, clearRecents = clearRecents, submit = submit, systemSearch = systemSearch)
        return
    }
    val restore = rememberPageRestore("search")
    var openedResult by rememberSaveable { mutableStateOf(false) }
    val backFromResult = remember { openedResult }
    LaunchedEffect(Unit) { openedResult = false }
    val visible = results.distinctBy(::searchCardKey).filter { it.matchesSearchFilter(filters) }
    val answeredGroups = searchResultGroups(searchRows, filters, addons)
    val answered = answeredGroups.any { it.cards.isNotEmpty() }
    val groups = if (answered) answeredGroups else searchGroups(visible, addons)
    val hasResults = groups.any { it.cards.isNotEmpty() }
    val pageState = listPageState(if (hasResults) 1 else 0, busy, error)
    val entrance = rememberListEntrance(hasResults)
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val phone = maxWidth < 640.dp
    val gutter = pageGutter(false, tablet, browser, maxWidth)
    val margin = if (phone) 8.dp else 24.dp
    val bottomMargin = pageBottomMargin(margin)
    val idle = term.isBlank() && pageState != ListPageState.Failed
    val message = !idle && (pageState == ListPageState.Failed || pageState == ListPageState.Empty)
    val bars = LocalBottomClearance.current
    ScrollAwayHeader(modifier = Modifier.imePadding().padding(top = margin, bottom = bottomMargin.page), scrolls = message, header = {
    Column(verticalArrangement = Arrangement.spacedBy(if (phone) 12.dp else 18.dp)) {
        if (!phone) Text(if (desktop && term.isNotBlank()) "Results for “$term”" else "Search",
            Modifier.padding(horizontal = gutter),
            style = if (desktop) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineLarge)
        if (!desktop) Box(Modifier.fillMaxWidth().padding(horizontal = gutter)) { SearchField(term, query, autoFocus = !backFromResult, systemSearch = systemSearch, onSubmit = submit) }
        if (term.isNotBlank()) LazyRow(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = gutter),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(searchFilterOptions) { tab ->
                val active = if (tab == "All") filters.isEmpty() else tab in filters
                val interactions = remember { MutableInteractionSource() }
                val hovered by interactions.collectIsHoveredAsState()
                var focused by remember { mutableStateOf(false) }
                val fill by animateColorAsState(if (hovered) (if (active) Color.White else Color(0xFF2A2A2E))
                    else (if (active) Palette.text else Color(0xFF202022)), responseSpec(), label = "Search tab fill")
                Text(tab, Modifier
                    .onFocusChanged { focused = it.isFocused }
                    .insetFocusOutline(focused, 18.dp, width = 2.dp, darkGap = if (active) 1.5.dp else 0.dp)
                    .background(fill, RoundedCornerShape(18.dp))
                    .pointerClickable(interactionSource = interactions, indication = null, onClickLabel = tab, shape = RoundedCornerShape(18.dp), hover = null) {
                        filterChanged(if (tab == "All") emptySet() else if (tab in filters) filters - tab else filters + tab) }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                    color = if (active) Palette.background else Palette.text,
                    fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier)
    } }) {
        val footer: (@Composable (Modifier) -> Unit)? = when {
            !busy && error != null && hasResults -> { { ListEndFooter(failed = true, retry = retry, noun = LIST_TITLES, modifier = it, television = false, scale = 1f) } }
            busy && hasResults -> { { ListEndFooter(loading = true, noun = LIST_TITLES, modifier = it, television = false, scale = 1f) } }
            !busy && error == null && hasResults -> { { ListEndFooter(ended = true, noun = LIST_TITLES, modifier = it, television = false, scale = 1f) } }
            else -> null
        }
        if (idle) {
            SearchIdle(recentSearches, trendingSearches, gutter, query, clearRecents, Modifier)
        } else when (pageState) {
            ListPageState.Failed -> SearchFailureLine(error.orEmpty(), retry, Modifier.bodyMessage(bars).fillMaxWidth().padding(horizontal = gutter))
            ListPageState.Loading -> SearchSkeleton(phone, tablet, gutter)
            ListPageState.Empty -> {
                val copy = searchNoResultsCopy(searchRows, filters)
                if (searchFailed(searchRows)) SearchFailureLine(copy, retry, Modifier.bodyMessage(bars).fillMaxWidth().padding(horizontal = gutter))
                else Text(copy, Modifier.bodyMessage(bars).padding(horizontal = gutter), color = Palette.secondary)
            }
            else -> Column(verticalArrangement = Arrangement.spacedBy(if (phone) 12.dp else 18.dp)) {
                SearchResults(visible, groups, answered, footer, restore, entrance, phone, tablet, browser, gutter, bottomMargin.list, term, searchRows, retry) { openedResult = true; open(it) }
            }
        }
    }
}
}

@Composable
private fun SearchSkeleton(phone: Boolean, tablet: Boolean, gutter: Dp) {
    Column(Modifier.fillMaxWidth().semantics { contentDescription = ListsLoading }.cutOffBelow(),
        verticalArrangement = Arrangement.spacedBy(searchShelfSpacing(phone))) {
        repeat(2) {
            ShelfSkeleton(searchCardWidth(phone, tablet).dp, searchCardGap(phone), searchHeadingSize(phone, tablet), searchHeadingLine(phone, tablet),
                inset = gutter, spacing = searchHeadingGap(phone), headingHeight = if (phone) 0.dp else TapTargetMinimum, radius = 8.dp)
        }
    }
}

private fun searchCardWidth(phone: Boolean, tablet: Boolean): Int = if (phone) 112 else if (tablet) 164 else 176
private fun searchCardGap(phone: Boolean): Dp = if (phone) 12.dp else 14.dp
private fun searchHeadingGap(phone: Boolean): Dp = if (phone) 12.dp else 14.dp
private fun searchShelfSpacing(phone: Boolean): Dp = if (phone) 22.dp else 28.dp
private fun searchHeadingSize(phone: Boolean, tablet: Boolean): TextUnit = if (tablet) 20.sp else if (phone) 17.sp else 18.sp
private fun searchHeadingLine(phone: Boolean, tablet: Boolean): TextUnit = if (tablet) 26.sp else if (phone) 23.sp else 24.sp

@Composable
private fun ColumnScope.SearchResults(visible: List<Card>, groups: List<SearchGroup>, answered: Boolean,
    footer: (@Composable (Modifier) -> Unit)?, restore: PageRestoreState, entrance: ListEntrance,
    phone: Boolean, tablet: Boolean, browser: Boolean, gutter: Dp, bottomMargin: Dp, term: String, searchRows: List<SearchResultRow>, retry: (() -> Unit)?, open: (Card) -> Unit) {
    val useCarousels = !phone || browser || answered || groups.size > 1
    if (phone && !useCarousels && searchRows.isEmpty()) Text("Top results", Modifier.padding(horizontal = gutter), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    if (useCarousels) {
        val column = rememberPageListState()
        val anchorGroup = remember(restore.lastKey, groups) {
            groups.indexOfFirst { group -> group.cards.any { searchCardKey(it) == restore.lastKey } }
        }
        PageRestore(column, restore, target = { anchorGroup.takeIf { it >= 0 } })
        LazyColumn(Modifier.weight(1f), state = column, verticalArrangement = Arrangement.spacedBy(searchShelfSpacing(phone)), contentPadding = PaddingValues(bottom = 24.dp + bottomMargin)) {
            groups.forEach { group ->
                item(key = group.id) {
                    SearchCarouselRow(group, term, phone, tablet, browser, gutter, restore, entrance, retry, open)
                }
            }
            footer?.let { render -> item(key = "footer") { render(Modifier.fillMaxWidth().padding(horizontal = gutter)) } }
        }
    } else {
        val grid = rememberPageGridState()
        val anchored = restore.anchor(visible.size) { searchCardKey(visible[it]) }
        PageRestore(grid, restore, target = { restore.anchor(visible.size) { searchCardKey(visible[it]) } })
        LazyVerticalGrid(GridCells.Fixed(3), modifier = Modifier.weight(1f), state = grid, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(start = gutter, end = gutter, bottom = 24.dp + bottomMargin)) {
            gridItemsIndexed(visible, key = { _, card -> searchCardKey(card) }) { index, card ->
                val key = searchCardKey(card)
                MediaCard(card, width = 112, portrait = true, showLabels = true,
                    searchQuery = term,
                    open = { restore.mark(key, index); open(it) },
                    modifier = Modifier.pageAnchor(restore, key, index, target = anchored == index).listItemEntrance(index, entrance.animate))
            }
            footer?.let { render -> item(span = { GridItemSpan(maxLineSpan) }, key = "footer") { render(Modifier.fillMaxWidth()) } }
        }
    }
}

@Composable
private fun SearchCarouselRow(group: SearchGroup, term: String, phone: Boolean, tablet: Boolean, browser: Boolean, gutter: Dp,
    restore: PageRestoreState, entrance: ListEntrance, retry: (() -> Unit)?, open: (Card) -> Unit) {
    val anchoredRow = remember(group.cards, restore.lastKey) {
        group.cards.indexOfFirst { searchCardKey(it) == restore.lastKey }
    }
    val row = rememberPageListState()
    val scope = rememberCoroutineScope()
    val cardWidth = searchCardWidth(phone, tablet)
    val cardGap = searchCardGap(phone)
    PageRestore(row, restore, target = { anchoredRow.takeIf { it >= 0 } })
    Column(verticalArrangement = Arrangement.spacedBy(searchHeadingGap(phone))) {
        Row(Modifier.fillMaxWidth().padding(horizontal = gutter).listItemEntrance(0, entrance.animate),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(group.label, Modifier.weight(1f),
                fontSize = searchHeadingSize(phone, tablet),
                lineHeight = searchHeadingLine(phone, tablet),
                letterSpacing = (if (tablet) -0.2f else -0.18f).sp,
                fontWeight = FontWeight.SemiBold)
            if (!phone && group.cards.isNotEmpty()) {
                CarouselArrows(row)
            }
        }
        group.message?.let { message ->
            if (group.failed) SearchFailureLine(message, retry, Modifier.fillMaxWidth().padding(horizontal = gutter))
            else Text(message, Modifier.padding(horizontal = gutter), color = Palette.secondary)
        }
        if (group.cards.isNotEmpty()) {
            LazyRow(Modifier.fillMaxWidth().focusGroup(), state = row,
                contentPadding = PaddingValues(horizontal = gutter),
                horizontalArrangement = Arrangement.spacedBy(cardGap)) {
                rowItemsIndexed(group.cards, key = { _, card -> searchCardKey(card) }) { index, card ->
                    val key = searchCardKey(card)
                    val bringIntoView = remember { BringIntoViewRequester() }
                    Box(Modifier.bringIntoViewRequester(bringIntoView).listItemEntrance(index, entrance.animate)) {
                        MediaCard(card, width = cardWidth, portrait = true, showLabels = true,
                            onFocus = { scope.launch { bringIntoView.bringIntoView() } },
                            labelScale = if (browser) 12f / 14f else 1f,
                            cornerRadius = 8.dp,
                            focusWidth = 3.dp,
                            showFocusOutline = !phone,
                            searchQuery = term,
                            open = { restore.mark(key, index); open(it) },
                            modifier = Modifier.pageAnchor(restore, key, index, target = anchoredRow == index))
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchFailureLine(message: String, retry: (() -> Unit)?, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(message, Modifier.weight(1f, fill = false), color = Palette.danger)
        if (retry != null) Text("Try again", Modifier
            .pointerClickable(onClickLabel = "Try again", shape = RoundedCornerShape(8.dp)) { retry() }
            .padding(horizontal = 8.dp, vertical = 4.dp),
            color = Palette.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SearchIdle(recent: List<String>, trending: List<String>, gutter: Dp, query: (String) -> Unit,
    clearRecents: () -> Unit, modifier: Modifier) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).pageBottomClearance().padding(horizontal = gutter), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (recent.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Recent", color = Palette.secondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text("Clear", Modifier.pointerClickable(onClickLabel = "Clear", shape = RoundedCornerShape(8.dp), hover = null) { clearRecents() }
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                    color = Palette.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            recent.forEach { SearchTermRow(it, query) }
        }
        if (trending.isNotEmpty()) {
            if (recent.isNotEmpty()) Spacer(Modifier.height(16.dp))
            Text("Trending searches", color = Palette.secondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            trending.forEach { SearchTermRow(it, query) }
        }
    }
}

@Composable
private fun SearchTermRow(term: String, run: (String) -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Text(term, Modifier.fillMaxWidth()
        .pointerClickable(interactionSource = interaction, onClickLabel = term, shape = RoundedCornerShape(8.dp), hover = null, onClick = { run(term) })
        .padding(vertical = 6.dp),
        color = Palette.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
}
