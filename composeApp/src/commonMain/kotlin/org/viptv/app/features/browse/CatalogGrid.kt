package org.viptv.app.features.browse

import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.viptv.app.components.*
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.features.home.LocalCardActions
import org.viptv.app.state.Screen
import org.viptv.engine.wire.Card

private const val COLLECTION = "catalog-collection"
internal const val CatalogCarouselSlideMillis = 8000L
private const val CATALOG_CAROUSEL_MAX_ITEMS = 5

@Composable
internal fun rememberCatalogGrid(screen: Screen?, cards: List<Card>, grid: LazyGridState, restore: PageRestoreState,
    width: Dp = 0.dp, before: Int = 0): CatalogGrid {
    val actions = LocalCardActions.current
    val television = LocalTvFocusAnchoring.current
    val wide = LocalPointerHover.current && width >= 960.dp
    val layout = if ((!television && !wide) || actions == null) null else when (screen) {
        Screen.Movies -> CatalogCarouselLayout.DoubleFeature
        Screen.Series -> CatalogCarouselLayout.Lineup
        Screen.Library -> CatalogCarouselLayout.Filmstrip
        else -> null
    }
    val scope = rememberCoroutineScope()
    val gridFocus = if (television) remember(grid, scope) { TvGridFocus(grid, scope) } else null
    val selected = rememberPageRestore(COLLECTION)
    val keys = remember(cards) { cards.map(::cardLookupKey) }
    return remember(layout, keys, grid, restore, selected, before, gridFocus) {
        CatalogGrid(layout, keys, grid, restore, selected, before, gridFocus, scope)
    }
}

internal class CatalogGrid(
    private val availableLayout: CatalogCarouselLayout?,
    val keys: List<String>,
    private val grid: LazyGridState,
    private val restore: PageRestoreState,
    private val selected: PageRestoreState,
    private val before: Int,
    val gridFocus: TvGridFocus?,
    private val scope: CoroutineScope,
) {
    private val television get() = gridFocus != null
    val hasCollectionSlot = availableLayout != null
    private val layout = availableLayout.takeIf { keys.isNotEmpty() }
    val extra = if (layout == null) 0 else 1
    val cardIndices = extra until extra + keys.size
    private val collectionFocus = FocusRequester()
    private val firstCard = FocusRequester()
    private val onCollection by derivedStateOf {
        layout != null && (restore.lastKey == COLLECTION || television && restore.lastKey == null)
    }
    private val anchor by derivedStateOf {
        when {
            onCollection -> null
            television -> restore.landing(keys.size, keys::get)
            else -> restore.anchor(keys.size, keys::get)
        }
    }
    private val atTop by derivedStateOf { grid.firstVisibleItemIndex == 0 }

    fun landing(): Int? = if (onCollection) before else anchor?.plus(before + extra)

    // The TV grid already tracks the requesters of all mounted cards. Resolve
    // the saved key only when restoring, without moving an extra focus modifier
    // between two grid items on every D-pad event.
    fun requestFocus(): Boolean {
        if (onCollection || gridFocus == null) return restore.focus.requestPlacedFocus()
        return gridFocus.requestAt(anchor ?: return false)
    }

    suspend fun claimFocus() {
        repeat(30) {
            if (requestFocus()) return
            withFrameNanos { }
        }
    }

    fun entry(gridEntry: FocusRequester) = if (layout != null && atTop) collectionFocus else gridEntry

    private fun move(index: Int, target: FocusRequester) {
        if (target.requestPlacedFocus()) return
        scope.launch {
            grid.scrollToItem(index)
            target.claim()
        }
    }

    fun returnToCollection(index: Int, columns: Int): (() -> Unit)? =
        if (layout == null || index >= columns) null else ({ move(before, collectionFocus) })

    @Composable
    fun card(index: Int): Modifier {
        val target = !television && remember(this, index) { derivedStateOf { anchor == index } }.value
        val entry = if (layout != null && index == 0) Modifier.focusRequester(firstCard) else Modifier
        return entry.pageAnchor(restore, keys[index], index, target)
    }

    fun header(scope: LazyGridScope, cards: List<Card>, open: (Card) -> Unit,
        above: FocusRequester? = null, modifier: Modifier = Modifier, heading: String? = null) {
        if (layout == null) return
        scope.item(key = COLLECTION, span = { GridItemSpan(maxLineSpan) }, contentType = COLLECTION) {
            val actions = LocalCardActions.current ?: return@item
            val featured = remember(cards) { cards.take(CATALOG_CAROUSEL_MAX_ITEMS) }
            val featuredKeys = remember(keys) { keys.take(CATALOG_CAROUSEL_MAX_ITEMS) }
            val index = selected.landing(featuredKeys.size, featuredKeys::get) ?: return@item
            val card = featured[index]
            val removal = LocalListRemoval.current?.takeIf { it.replacesSave }
            val anchored = if (onCollection) Modifier.focusRequester(restore.focus) else Modifier
            val visible by remember(this@CatalogGrid) { derivedStateOf { grid.firstVisibleItemIndex == before || grid.shows(before) } }
            if (visible) LaunchedEffect(featuredKeys[index]) {
                delay(180)
                actions.enrichSummary?.invoke(card)
            }
            if (visible && featured.size > 1) LaunchedEffect(featuredKeys, index, visible) {
                restingFrameDelay(CatalogCarouselSlideMillis)
                val next = (index + 1) % featured.size
                selected.mark(featuredKeys[next], next)
            }
            val details = actions.summary?.invoke(card)
            fun mark() = restore.mark(COLLECTION, 0)
            // The TV cache window premeasures this item on the way back up.
            // Replacing its spacer on the first visible pixel would build the
            // whole carousel in the middle of the scroll. Enrich only on screen.
            CatalogCarousel(layout, featured, index,
                select = { selected.mark(featuredKeys[it], it); mark() },
                play = { mark(); actions.play(it) }, save = removal?.request ?: actions.toggleSave,
                details = { mark(); open(it) }, isSaved = { removal != null || actions.isSaved(it) },
                modifier = modifier.scrollsAsOne().then(anchored),
                heading = heading ?: "Featured", entry = collectionFocus, above = above,
                toGrid = if (television) ({ move(before + 1, firstCard) }) else null,
                onFocusChanged = { if (it) mark() }, selectedDetails = details, loadArtwork = television || visible,
                below = firstCard)
        }
    }
}
