package org.viptv.app.features.browse

import org.viptv.app.components.rememberPageGridState
import org.viptv.app.components.FocusLazyVerticalGrid as LazyVerticalGrid
import org.viptv.app.connection.cardLookupKey
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.ceil
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.components.ListPageState
import org.viptv.app.components.PosterSkeleton
import org.viptv.app.components.listItemEntrance
import org.viptv.app.components.listPageState
import org.viptv.app.components.rememberListEntrance
import org.viptv.app.features.home.MediaCard
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.DiscoveryControls
import org.viptv.app.connection.catalogSource
import org.viptv.app.connection.catalogTitle
import org.viptv.app.connection.selections
import org.viptv.app.connection.selectedCatalog
import org.viptv.app.state.Screen
import org.viptv.app.components.AutomaticPage
import org.viptv.app.components.ListEndFooter
import org.viptv.app.components.LIST_TITLES
import org.viptv.app.components.PageRestore
import org.viptv.app.components.pageAnchor
import org.viptv.app.components.rememberPageRestore
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.pageStateLayout
import org.viptv.app.components.pageGutter
import org.viptv.app.components.SearchableSelect
import org.viptv.app.components.SelectOption
import org.viptv.app.components.Motion
import org.viptv.app.components.LocalPhoneScroll
import org.viptv.app.components.LocalBottomClearance
import org.viptv.app.components.LocalBottomInset
import org.viptv.app.components.ScrollAwayHeader
import org.viptv.app.components.bodyMessage
import org.viptv.app.components.PhoneBrowseTitleGap
import org.viptv.app.components.motionSpec
import org.viptv.app.components.hoverFill
import org.viptv.app.components.pressScale
import org.viptv.app.components.AddonFailureNotice
import org.viptv.app.components.FilterBarSkeleton
import org.viptv.engine.wire.AddonFailure

@Composable
fun BrowseScreen(screen: Screen, home: HomeSnapshot?, television: Boolean, open: (Card) -> Unit, loadedCards: List<Card>? = null, controls: org.viptv.app.connection.DiscoveryControls? = null,
    query: org.viptv.app.connection.BrowseQuery = org.viptv.app.connection.BrowseQuery("movie"), busy: Boolean = false, error: String? = null,
    filterChanged: (String, String) -> Unit = { _, _ -> }, more: (() -> Unit)? = null,
    multipleChanged: (String, List<String>) -> Unit = { _, _ -> }, browser: Boolean = false,
    applyQuery: (BrowseQuery) -> Unit = {}, retry: () -> Unit = {}, pageError: String? = null,
    failures: List<AddonFailure> = emptyList(), manageAddons: () -> Unit = {}) {
    var sort by remember(screen) { mutableStateOf("Popular") }
    val cards = remember(home, loadedCards, screen, sort) {
        val loaded = loadedCards ?: home?.rows.orEmpty().flatMap { it.cards }
            .distinctBy(::cardLookupKey)
            .filter { when (screen) {
                Screen.Movies -> it.identity.kind == "movie"
                Screen.Series -> it.identity.kind == "series"
                Screen.Anime -> it.category == "anime" || it.identity.kind == "anime"
                else -> true
            } }
        when (sort) { "A–Z" -> loaded.sortedBy { it.title.lowercase() }; "Z–A" -> loaded.sortedByDescending { it.title.lowercase() }; else -> loaded }
    }
    if (television) {
        TvBrowseScreen(cards, busy || (loadedCards == null && home == null), open, controls = controls, query = query,
            filterChanged = filterChanged, multipleChanged = multipleChanged, applyQuery = applyQuery,
            more = more, error = error, retry = retry, pageError = pageError,
            failures = failures, manageAddons = manageAddons, showType = screen == Screen.Discover, screen = screen)
        return
    }
    val grid = rememberPageGridState()
    val entrance = rememberListEntrance(cards.isNotEmpty())
    val restore = rememberPageRestore("browse")
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val collection = rememberCatalogGrid(screen, cards, grid, restore, maxWidth)
        PageRestore(grid, restore, target = collection::landing)
        AutomaticPage(cards.size, busy, more) { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) - collection.extra }
        val width = maxWidth
        val compact = width < 640.dp
        val gutter = pageGutter(television = false, tablet = false, browser = false, maxWidth = width)
        // Resolve the artwork size once per grid. A BoxWithConstraints inside
        // every poster would create another subcomposition on each scroll.
        val columns = if (compact) GridCells.Fixed(3) else GridCells.Adaptive(172.dp)
        val gap = if (compact) 10.dp else 14.dp
        val density = LocalDensity.current
        val cardWidth = remember(columns, density, constraints.maxWidth, gutter, gap) {
            val available = (constraints.maxWidth - 2 * with(density) { gutter.roundToPx() }).coerceAtLeast(0)
            val widths = with(columns) { density.calculateCrossAxisCellSizes(available, with(density) { gap.roundToPx() }) }
            ceil((widths.maxOrNull() ?: 0) / density.density).toInt().coerceAtLeast(1)
        }
        val catalogOpen = remember { mutableStateOf(false) }
        val facets = remember(controls, query, screen) { browseFacets(controls, query, screen == Screen.Discover) }
        val applied = remember(facets, query) { appliedChips(facets, query) }
        val noun = browseNoun(screen)
        val catalog = controls?.selectedCatalog(query)
        val peers = controls?.catalogs.orEmpty()
        val label = catalog?.catalogTitle(peers)
        val source = catalog?.catalogSource(peers)
        val loading = busy || (loadedCards == null && home == null)
        val pageState = listPageState(cards.size, busy, error)
        val serverSort = controls?.selectedCatalog(query)?.controls?.any { it.id == "sort" } == true ||
            controls?.controls?.any { it.id == "sort" } == true
        val message = pageState == ListPageState.Failed || pageState == ListPageState.Empty
        val otherCatalog = controls?.catalogs.orEmpty().count { it.type.equals(query.type, ignoreCase = true) } > 1
        val chooseCatalog = if (otherCatalog) ({ catalogOpen.value = true }) else null
        val bars = LocalBottomClearance.current
        val inset = LocalBottomInset.current
        ScrollAwayHeader(scrolls = message, header = { Column(Modifier.padding(start = gutter, end = gutter, top = if (compact) PhoneBrowseTitleGap else 24.dp)) {
            if (compact) BrowseTitleCollapsing(screen.name, collapses = !message)
            else Text(screen.name, Modifier.padding(bottom = 12.dp), fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (loading && controls == null) FilterBarSkeleton(gutter)
                else if (controls != null || screen != Screen.Discover) BrowseFilterBar(controls, query, screen == Screen.Discover, filterChanged, multipleChanged, applyQuery,
                    catalogOpen, gutter = gutter) {
                    if (screen != Screen.Discover && !serverSort) item(key = "local:sort") {
                        SearchableSelect("Sort", LocalSorts, listOf(sort), { sort = it.firstOrNull() ?: sort }, anyLabel = null)
                    }
                }
                if (error != null && cards.isNotEmpty()) Text(error, color = Palette.danger, fontSize = 12.sp, lineHeight = 16.sp)
                if (failures.isNotEmpty() && cards.isNotEmpty()) AddonFailureNotice(failures, manageAddons)
                Spacer(Modifier)
            }
        } }) {
            Box(Modifier.padding(horizontal = gutter), propagateMinConstraints = true) {
                val footerLoading = cards.isNotEmpty() && busy
                val footerEnded = cards.isNotEmpty() && !busy && pageError == null && more == null
                val footerFailed = cards.isNotEmpty() && !busy && pageError != null
                val catalogState = if (pageState == ListPageState.Failed) catalogFailureState(label, error, chooseCatalog != null)
                    else catalogEmptyState(label, source, noun, applied, chooseCatalog != null)
                if (message) CatalogPageState(catalogState, { action ->
                    when (action.kind) {
                        CatalogActionKind.Retry -> retry()
                        CatalogActionKind.ChooseCatalog -> chooseCatalog?.invoke()
                        CatalogActionKind.ClearAll -> applyQuery(clearedFilters(query, catalog))
                        CatalogActionKind.Remove -> action.chip?.let { chip ->
                            if (chip.multiple) multipleChanged(chip.id, query.selections(chip.id) - chip.value)
                            else filterChanged(chip.id, "")
                        }
                    }
                }, Modifier.bodyMessage(bars, PaddingValues(bottom = inset)), layout = pageStateLayout(television = false, compact = compact))
                else if (pageState == ListPageState.Loading) PosterSkeleton(phone = compact,
                    gap = if (compact) 10.dp else 14.dp, verticalGap = if (compact) 14.dp else 20.dp, rows = 3, tile = 172.dp)
                else LazyVerticalGrid(columns, posterGrid = true,
                    state = grid, horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 20.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)) {
                    collection.header(this, cards, open, heading = label)
                    itemsIndexed(cards, key = { index, _ -> collection.keys[index] }) { index, card ->
                        val key = collection.keys[index]
                        MediaCard(card, width = cardWidth, portrait = true, showLabels = true,
                            open = { restore.mark(key, index); open(it) },
                            modifier = collection.card(index).fillMaxWidth().listItemEntrance(index, entrance),
                            showFocusOutline = !compact || !browser)
                    }
                    if (footerFailed) item(span = { GridItemSpan(maxLineSpan) }, key = "footer") {
                        ListEndFooter(failed = true, retry = more ?: retry, noun = LIST_TITLES,
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp), television = false, scale = 1f)
                    } else if (footerLoading) item(span = { GridItemSpan(maxLineSpan) }, key = "footer") {
                        ListEndFooter(loading = true, noun = LIST_TITLES, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), television = false, scale = 1f)
                    } else if (footerEnded) item(span = { GridItemSpan(maxLineSpan) }, key = "footer") {
                        ListEndFooter(ended = true, noun = LIST_TITLES, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), television = false, scale = 1f)
                    }
                }
            }
        }
    }
}

private val LocalSorts = listOf("Popular", "A–Z", "Z–A").map { SelectOption(it, it) }

@Composable
private fun BrowseTitleCollapsing(title: String, collapses: Boolean) {
    val collapsed = collapses && LocalPhoneScroll.current?.scrolled == true
    AnimatedVisibility(
        visible = !collapsed,
        enter = expandVertically(animationSpec = motionSpec(tween(Motion.arrive, easing = Motion.standard))) +
            fadeIn(animationSpec = motionSpec(tween(Motion.arrive, easing = Motion.standard))),
        exit = shrinkVertically(animationSpec = motionSpec(tween(Motion.leave, easing = Motion.exit))) +
            fadeOut(animationSpec = motionSpec(tween(Motion.leave, easing = Motion.exit))),
    ) {
        Text(title, Modifier.padding(bottom = 12.dp), fontSize = 28.sp, fontWeight = FontWeight.Bold)
    }
}
