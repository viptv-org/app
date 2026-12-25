package org.viptv.app.features.search

import org.viptv.app.components.onFocusLook
import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.rememberTvRowFocus
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import org.viptv.app.components.FocusLazyRow as LazyRow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.components.ListEndFooter
import org.viptv.app.components.ListPageState
import org.viptv.app.components.TvStandInTile
import org.viptv.app.components.claim
import org.viptv.app.components.rememberTvStandIn
import org.viptv.app.components.LIST_TITLES
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvLoadFailure
import org.viptv.app.components.readsInFull
import org.viptv.app.components.TvTextField
import org.viptv.app.components.tvListItem
import org.viptv.app.components.tvPagePadding
import org.viptv.app.components.bleedHorizontally
import org.viptv.app.components.requestPlacedFocus
import org.viptv.app.features.home.MediaCard
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.IntegrationConnection
import org.viptv.app.connection.SearchResultRow
import kotlinx.coroutines.launch

private const val SEARCH_FOCUS_RETRY_FRAMES = 32

@Composable
internal fun TvSearchScreen(term: String, results: List<Card>, addons: List<IntegrationConnection>, busy: Boolean,
    error: String?, query: (String) -> Unit, open: (Card) -> Unit, editQuery: ((String) -> String) -> Unit,
    suggestions: List<String> = emptyList(), searchRows: List<SearchResultRow> = emptyList(), focusResults: Boolean = false,
    retry: (() -> Unit)? = null, recentSearches: List<String> = emptyList(), trendingSearches: List<String> = emptyList(),
    clearRecents: () -> Unit = {}, filters: Set<String> = emptySet(), filterChanged: (Set<String>) -> Unit = {},
    submit: () -> Unit = {}, systemSearch: Long = 0) {
    BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
        val scale = maxWidth / 1920.dp
        val gutter = 96.dp * scale
        var focusedId by rememberSaveable(term) { mutableStateOf<String?>(null) }
        val restoreId = remember(term) { focusedId.takeIf { systemSearch == 0L } }
        // Entry decides once: a later focus change inside this screen must not pull the remote back into the field.
        val enterWithInput = remember { restoreId == null && !focusResults }
        val field = remember { FocusRequester() }
        val resultsAction = remember { FocusRequester() }
        val idleTerms = recentSearches + trendingSearches
        val idleRows = remember(idleTerms) { idleTerms.map { FocusRequester() } }
        val recentClear = remember { FocusRequester() }
        // A list that leaves with its last term cannot hand the focus on, so the empty one stays.
        val idle = term.isBlank() && !busy && error == null
        val idleFirst = if (recentSearches.isNotEmpty()) recentClear else idleRows.firstOrNull()
        val firstResultFocus = remember { FocusRequester() }
        val keyboard = LocalSoftwareKeyboardController.current
        var resultsHaveFocus by remember { mutableStateOf(false) }
        var fieldFocused by remember { mutableStateOf(false) }
        var inputShown by remember { mutableStateOf(false) }
        var resultsRequested by remember { mutableStateOf(false) }
        val unique = results.distinctBy(::searchCardKey).filter { it.matchesSearchFilter(filters) }
        val titles = unique.filter { it.identity.kind !in listOf("channel", "tv") }
        val channels = if (searchRows.isEmpty()) unique.filter { it.identity.kind in listOf("channel", "tv") } else emptyList()
        val groups = if (searchRows.isNotEmpty()) searchResultGroups(searchRows, filters, addons) else searchGroups(titles, addons)
        val hasResults = if (searchRows.isNotEmpty()) groups.any { it.cards.isNotEmpty() } else unique.isNotEmpty()
        val firstResultGroup = groups.indexOfFirst { it.cards.isNotEmpty() }
        var pressed by remember(term) { mutableStateOf<String?>(null) }
        val pressedFocus = remember { FocusRequester() }
        val pressedGroup = groups.indexOfFirst { it.id == pressed }
        val searchState = when {
            busy -> ListPageState.Loading
            error != null || searchFailed(searchRows) || groups.any { it.failed } -> ListPageState.Failed
            hasResults -> ListPageState.Content
            else -> ListPageState.Empty
        }
        val failure = remember { FocusRequester() }
        val standIn = rememberTvStandIn(searchState, page = term, failure = failure) {
            val landed = when {
                !hasResults -> false
                pressedGroup > firstResultGroup && groups[pressedGroup].cards.isNotEmpty() -> pressedFocus.claim()
                else -> firstResultFocus.claim()
            }
            if (!landed) field.claim()
        }
        val failedGroup = groups.getOrNull(pressedGroup)?.takeIf { it.failed } ?: groups.firstOrNull { it.failed }
        val waitsAbove = standIn.waiting && hasResults && groups.getOrNull(pressedGroup)?.message == null
        val above = if (error != null || waitsAbove) 1 else 0
        val again: (String?) -> (() -> Unit)? = { group -> retry?.let { ask -> { pressed = group; ask() } } }
        val showResults: () -> Unit = { submit(); keyboard?.hide(); resultsRequested = true }
        LaunchedEffect(systemSearch) {
            if (systemSearch == 0L || term.isNotBlank()) return@LaunchedEffect
            if (fieldFocused) { keyboard?.show(); return@LaunchedEffect }
            inputShown = false
            repeat(SEARCH_FOCUS_RETRY_FRAMES) {
                withFrameNanos { }
                if (field.requestPlacedFocus()) return@LaunchedEffect
            }
        }
        LaunchedEffect(systemSearch, focusResults, resultsRequested, hasResults) {
            if (systemSearch != 0L && focusResults && !hasResults) {
                repeat(SEARCH_FOCUS_RETRY_FRAMES) {
                    withFrameNanos { }
                    if (field.requestPlacedFocus()) {
                        withFrameNanos { }
                        keyboard?.hide()
                        return@LaunchedEffect
                    }
                }
                return@LaunchedEffect
            }
            if (!focusResults && !resultsRequested) return@LaunchedEffect
            if (!hasResults || standIn.movedAway) { resultsRequested = false; return@LaunchedEffect }
            repeat(SEARCH_FOCUS_RETRY_FRAMES) {
                withFrameNanos { }
                if (firstResultFocus.requestPlacedFocus()) { resultsRequested = false; return@LaunchedEffect }
            }
        }
        // Focus alone opens the device IME again, so a field that regains focus from a shelf keeps input closed until Select asks for it.
        LaunchedEffect(fieldFocused) {
            if (!fieldFocused) return@LaunchedEffect
            if (!inputShown) { inputShown = true; return@LaunchedEffect }
            withFrameNanos { }
            keyboard?.hide()
        }
        LaunchedEffect(restoreId) {
            if (restoreId == null) return@LaunchedEffect
            withFrameNanos { }; withFrameNanos { }
            if (resultsHaveFocus) return@LaunchedEffect
            runCatching { field.requestFocus() }
            withFrameNanos { }
            keyboard?.hide()
        }

        Column(Modifier.fillMaxSize().tvPagePadding(scale)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp * scale)) {
                TvTextField(term, { next -> editQuery { next } }, scale, Modifier.width(960.dp * scale),
                    placeholder = SEARCH_PLACEHOLDER, imeAction = ImeAction.Search, submit = showResults,
                    requester = field, systemSearch = systemSearch, focusOnEnter = enterWithInput, down = idleFirst.takeIf { idle },
                    onFocusChanged = { fieldFocused = it })
                TvVoiceSearchAction(scale) { recognized -> editQuery { recognized } }
                TvAction(Modifier.heightIn(min = 80.dp * scale).widthIn(min = 240.dp * scale), scale, primary = true,
                    requester = resultsAction, enabled = hasResults, contentPadding = PaddingValues(horizontal = 44.dp * scale),
                    activate = showResults) { tint ->
                    Text("Results", color = tint, fontSize = (28 * scale).sp, lineHeight = (34 * scale).sp, fontWeight = FontWeight.Bold)
                }
            }
            if (term.isNotBlank()) {
                Spacer(Modifier.height(20.dp * scale))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp * scale), tvScale = scale) {
                    items(searchFilterOptions, key = { it }) { tab ->
                        val active = if (tab == "All") filters.isEmpty() else tab in filters
                        TvAction(Modifier.heightIn(min = 56.dp * scale), scale, selected = active, ring = false,
                            cornerRadius = 28.dp * scale,
                            background = if (active) Palette.text.copy(alpha = .22f) else Color(0xFF191919),
                            contentPadding = PaddingValues(horizontal = 22.dp * scale),
                            activate = {
                                filterChanged(if (tab == "All") emptySet() else if (tab in filters) filters - tab else filters + tab)
                            }) { tint ->
                            Text(tab, color = tint, fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
            if (suggestions.isNotEmpty()) {
                Spacer(Modifier.height(20.dp * scale))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp * scale)) {
                    suggestions.forEach { suggestion ->
                        var focused by remember { mutableStateOf(false) }
                        TvAction(Modifier.heightIn(min = 56.dp * scale).widthIn(max = 640.dp * scale).onFocusLook { focused = it }, scale, ring = false, cornerRadius = 28.dp * scale,
                            background = Color.White.copy(alpha = .09f), contentPadding = PaddingValues(horizontal = 22.dp * scale),
                            activate = { query(suggestion) }) { tint ->
                            Icon(Lucide.Search, null, Modifier.size(22.dp * scale), tint)
                            Spacer(Modifier.width(10.dp * scale))
                            Text(suggestion, Modifier.readsInFull(focused), color = tint, fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Spacer(Modifier.height(36.dp * scale))
            if (idle) TvSearchIdle(recentSearches, trendingSearches, idleRows, recentClear, scale, gutter, query, clearRecents, field)
            else key(term) {
                val rows = rememberPageListState()
                val sectionScroll = org.viptv.app.components.rememberTvSectionScroll(rows)
                LazyColumn(Modifier.weight(1f).bleedHorizontally(left = 0.dp, right = gutter)
                    .onFocusChanged { resultsHaveFocus = it.hasFocus }, state = rows, sections = sectionScroll, whenEmptied = field,
                    verticalArrangement = Arrangement.spacedBy(36.dp * scale), contentPadding = PaddingValues(bottom = gutter)) {
                    if (busy && !hasResults && groups.none { it.message != null }) item { TvSearchLoading(scale, standIn.placeholder) }
                    if (above == 1) item(key = "failure") {
                        if (error != null) TvLoadFailure(error, again(null), scale, standIn.watch(), requester = failure)
                        else standIn.placeholder?.let { TvSearchWaiting(it, scale) }
                    }
                    groups.forEachIndexed { rowIndex, group -> item(key = group.id) {
                        Column(if (group.cards.isEmpty()) Modifier else Modifier.tvListItem(rowIndex), verticalArrangement = Arrangement.spacedBy(20.dp * scale)) {
                            Text(group.label,
                                Modifier.heightIn(min = 40.dp * scale), fontSize = (30 * scale).sp, lineHeight = (36 * scale).sp,
                                letterSpacing = (-.3f * scale).sp, fontWeight = FontWeight.SemiBold)
                            group.message?.let { message ->
                                val waiting = standIn.placeholder.takeIf { group.id == pressed }
                                if (group.failed) TvLoadFailure(message, again(group.id), scale, standIn.watch(group.id),
                                    requester = failure.takeIf { error == null && group == failedGroup })
                                else if (waiting != null) TvSearchWaiting(waiting, scale)
                                else Text(message, fontSize = (22 * scale).sp, color = Palette.secondary)
                            }

                            val rowFocus = rememberTvRowFocus(group.id, remember(group.cards) { group.cards.map(::searchCardKey) })
                            LazyRow(modifier = rowFocus.modifier, horizontalArrangement = Arrangement.spacedBy(16.dp * scale), tvScale = scale) {
                                itemsIndexed(group.cards, key = { _, card -> searchCardKey(card) }) { index, card ->
                                    val key = searchFocusKey(group, card)
                                    val own = remember { FocusRequester() }
                                    val requester = when {
                                        index == 0 && rowIndex == firstResultGroup -> firstResultFocus
                                        index == 0 && group.id == pressed -> pressedFocus
                                        else -> own
                                    }
                                    if (key == restoreId) LaunchedEffect(Unit) { withFrameNanos { }; requester.requestFocus() }
                                    MediaCard(card, (212 * scale).toInt(), portrait = true, showLabels = true, labelScale = scale * 1.7f,
                                    searchQuery = term,
                                    open = open, onFocus = {
                                        focusedId = key
                                        rowFocus.focused(searchCardKey(card), index)
                                        sectionScroll.focus(rowIndex + above)
                                    },
                                        modifier = Modifier.tvListItem(index).focusRequester(requester).then(rowFocus.item(index)).then(
                                            if (index == 0) Modifier.focusProperties { left = field } else Modifier),
                                        cornerRadius = 12.dp * scale, focusWidth = 3.dp * scale,
                                        watchedBadgeSize = 34.dp * scale, scale = scale) }
                            }

                        }
                    } }
                    if (channels.isNotEmpty()) item {
                        Column(Modifier.tvListItem(groups.size), verticalArrangement = Arrangement.spacedBy(20.dp * scale)) {
                            Text("Channels", Modifier.heightIn(min = 36.dp * scale), fontSize = (30 * scale).sp, lineHeight = (36 * scale).sp,
                                letterSpacing = (-.3f * scale).sp, fontWeight = FontWeight.SemiBold)

                            val rowFocus = rememberTvRowFocus("channels", remember(channels) {
                                channels.map { it.provider_id + ":" + it.identity.id }
                            })
                            LazyRow(modifier = rowFocus.modifier, horizontalArrangement = Arrangement.spacedBy(20.dp * scale), tvScale = scale) {
                                itemsIndexed(channels, key = { _, it -> it.provider_id + ":" + it.identity.id }) { index, channel ->
                                    TvSearchChannel(channel, scale, open,
                                        onFocus = {
                                            rowFocus.focused(channel.provider_id + ":" + channel.identity.id, index)
                                            sectionScroll.focus(groups.size + above)
                                        },
                                        last = index == channels.lastIndex,
                                        modifier = Modifier.tvListItem(index).then(rowFocus.item(index)).then(
                                            if (index == 0) Modifier.focusProperties { left = field } else Modifier))
                                }
                            }
                        }
                    }
                    if (busy && hasResults) item(key = "footer") {
                        ListEndFooter(loading = true, noun = LIST_TITLES, modifier = Modifier.fillMaxWidth(), television = true, scale = scale)
                    } else if (!busy && error == null && hasResults) item(key = "footer") {
                        ListEndFooter(ended = true, noun = LIST_TITLES, modifier = Modifier.fillMaxWidth(), television = true, scale = scale)
                    }
                    if (!busy && term.isNotBlank() && error == null && !hasResults) item {
                        val copy = searchNoResultsCopy(searchRows, filters)
                        if (searchFailed(searchRows)) TvLoadFailure(copy, again(null), scale, standIn.watch(), requester = failure)
                        else Text(copy, fontSize = (24 * scale).sp, color = Palette.secondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun TvSearchWaiting(remote: Modifier, scale: Float) {
    TvStandInTile(remote.heightIn(min = 72.dp * scale).widthIn(min = 260.dp * scale), scale, 12.dp * scale, SEARCHING) {
        Text(SEARCHING, Modifier.padding(horizontal = 34.dp * scale), color = Palette.secondary, fontSize = (22 * scale).sp)
    }
}

@Composable
private fun ColumnScope.TvSearchIdle(recentSearches: List<String>, trendingSearches: List<String>,
    rowFocus: List<FocusRequester>, clearFocus: FocusRequester, scale: Float, gutter: Dp, query: (String) -> Unit,
    clearRecents: () -> Unit, field: FocusRequester) {
    val scope = rememberCoroutineScope()
    val trendingOffset = recentSearches.size
    LazyColumn(Modifier.weight(1f), tvScale = scale, contentPadding = PaddingValues(bottom = gutter), whenEmptied = field,
        verticalArrangement = Arrangement.spacedBy(8.dp * scale)) {
        if (recentSearches.isNotEmpty()) {
            item(key = "recent") {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp * scale), verticalAlignment = Alignment.CenterVertically) {
                    TvSearchSectionHeading("Recent", Modifier.weight(1f), scale)
                    TvAction(Modifier.heightIn(min = 56.dp * scale).widthIn(min = 200.dp * scale), scale, requester = clearFocus,
                        left = field, contentPadding = PaddingValues(horizontal = 32.dp * scale), activate = {
                            clearRecents()
                            // The action leaves with the Recent section it sits in, so focus goes back to the field below no rows.
                            scope.launch { withFrameNanos { }; runCatching { field.requestFocus() } }
                        }) { tint -> Text("Clear", color = tint, fontSize = (24 * scale).sp, fontWeight = FontWeight.SemiBold) }
                }
            }
            itemsIndexed(recentSearches, key = { _, next -> "recent:$next" }) { index, next ->
                TvSearchTermRow(next, scale, rowFocus[index], field, Modifier.tvListItem(index)) { query(next) }
            }
        }
        if (trendingSearches.isNotEmpty()) {
            item(key = "trending") {
                TvSearchSectionHeading("Trending searches",
                    Modifier.padding(top = if (recentSearches.isEmpty()) 0.dp else 32.dp * scale), scale)
            }
            itemsIndexed(trendingSearches, key = { _, next -> "trending:$next" }) { index, next ->
                TvSearchTermRow(next, scale, rowFocus[trendingOffset + index], field, Modifier.tvListItem(trendingOffset + index)) { query(next) }
            }
        }
    }
}

@Composable
private fun TvSearchSectionHeading(text: String, modifier: Modifier, scale: Float) {
    Text(text, modifier.heightIn(min = 40.dp * scale), fontSize = (30 * scale).sp, lineHeight = (36 * scale).sp,
        letterSpacing = (-.3f * scale).sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun TvSearchTermRow(term: String, scale: Float, requester: FocusRequester, field: FocusRequester,
    modifier: Modifier, run: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    TvAction(modifier.fillMaxWidth().heightIn(min = 72.dp * scale).onFocusLook { focused = it }, scale, requester = requester,
        background = Color.White.copy(alpha = .06f), cornerRadius = 12.dp * scale, left = field, arrangement = Arrangement.Start,
        contentPadding = PaddingValues(horizontal = 32.dp * scale), activate = run) { tint ->
        Icon(Lucide.Search, null, Modifier.size(24.dp * scale), tint)
        Spacer(Modifier.width(18.dp * scale))
        Text(term, Modifier.readsInFull(focused), color = tint, fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
