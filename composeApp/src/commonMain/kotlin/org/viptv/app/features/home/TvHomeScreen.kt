@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package org.viptv.app.features.home

import org.viptv.app.components.withFrameTimeoutOrNull
import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import org.viptv.app.components.LocalListRemoval
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.landOnItem
import org.viptv.app.state.continueTarget
import org.viptv.app.features.continuewatching.ContinueWatchingRemoval
import org.viptv.app.state.owner
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import org.viptv.app.components.TopNavigation
import org.viptv.app.components.ListPageState
import org.viptv.app.components.motionSpec
import org.viptv.app.components.frameDelay
import org.viptv.app.components.LocalTvCorner
import org.viptv.app.components.LocalTvTabFocus
import org.viptv.app.components.TvPageEntry
import org.viptv.app.components.PageRestoreState
import org.viptv.app.components.requestPlacedFocus
import org.viptv.app.connection.Profile
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.state.RowSeeAll
import org.viptv.app.state.Screen
import org.viptv.engine.wire.*

@Composable
internal fun TvHomeScreen(home: HomeSnapshot?, open: (Card) -> Unit, play: (Card) -> Unit, retry: () -> Unit,
    navigate: (Screen) -> Unit, profile: Profile?, summaryCards: Map<String, Card> = emptyMap(), slides: List<Card> = emptyList(), save: (Card) -> Unit = {}, saved: (Card) -> Boolean = { false }, backChanged: ((() -> Unit)?) -> Unit = {}, busy: Boolean = home == null, error: String? = null,
    moreRow: ((String) -> Unit)? = null, rowBusy: Set<String> = emptySet(), rowErrors: Map<String, String> = emptyMap(),
    enrichSummary: (Card) -> Unit = {}, heroCovered: Boolean = false, heroShown: MutableState<String?>? = null,
    seeAllFor: (HomeRow) -> RowSeeAll? = { null }, openSeeAll: (RowSeeAll) -> Unit = {},
    removeContinueWatching: ((Card) -> Unit)? = null) {
    val removal = remember(removeContinueWatching) { ContinueWatchingRemoval(removeContinueWatching) }
    var browsing by rememberSaveable(home?.scope?.profile_id) { mutableStateOf(false) }
    val lastNavigation = remember { mutableStateOf<TimeMark?>(null) }
    val rapidNavigation = remember { mutableStateOf(false) }
    val quietForMillis = { lastNavigation.value?.elapsedNow()?.inWholeMilliseconds }
    var activeRow by rememberSaveable(home?.scope?.profile_id) { mutableIntStateOf(-1) }
    var activeRowId by rememberSaveable(home?.scope?.profile_id) { mutableStateOf<String?>(null) }
    var focusedRowId by rememberSaveable(home?.scope?.profile_id) { mutableStateOf<String?>(null) }
    var focusedKey by rememberSaveable(home?.scope?.profile_id) { mutableStateOf<String?>(null) }
    val focused = remember(home?.scope?.profile_id) {
        mutableStateOf(home?.rows?.find { browsing && it.id == focusedRowId }?.cards?.find { cardLookupKey(it) == focusedKey })
    }
    var heroFocusEpoch by remember(home?.scope?.profile_id) { mutableIntStateOf(0) }
    val firstCard = remember { FocusRequester() }; val playFocus = remember { FocusRequester() }
    val heroRestore = remember { PageRestoreState() }
    val corner = LocalTvCorner.current
    val tabs = LocalTvTabFocus.current
    val restoreBrowsing = remember(home?.scope?.profile_id) { browsing }
    var measuredShelfHeight by remember(home?.scope?.profile_id) { mutableIntStateOf(0) }
    var firstShelfHeight by remember(home?.scope?.profile_id, home?.rows?.firstOrNull()?.id) { mutableIntStateOf(0) }
    val navigationFocus = remember { FocusRequester() }
    var navigationFocusEpoch by remember(home?.scope?.profile_id) { mutableIntStateOf(0) }
    var initialShelfFocusClaimed by remember(home?.scope?.profile_id) { mutableStateOf(false) }
    var navigationAttached by remember { mutableStateOf(false) }
    val input = LocalInputModeManager.current
    val rows = rememberPageListState()
    val shelfStates = remember(home?.scope?.profile_id) { mutableMapOf<String, LazyListState>() }
    val sectionScroll = org.viptv.app.components.rememberTvSectionScroll(rows)
    val visibleRows = remember(home?.rows) {
        home?.rows.orEmpty().filter { it.state == RowState.PENDING || (it.state == RowState.READY && it.cards.isNotEmpty()) }
    }
    val rowIds = remember(visibleRows) { visibleRows.map { it.id } }
    val rowEntries = remember(rowIds) { List(rowIds.size) { FocusRequester() } }
    val restoreShelf = remember(home?.scope?.profile_id) { restoreBrowsing && visibleRows.isNotEmpty() }
    // Row fades read browsing/activeRow here: inside the LazyColumn item scope they recompose every visible shelf per focus move.
    val rowAlphas = remember(visibleRows) { mutableMapOf<String, androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D>>() }
    val rowFade = motionSpec<Float>(tween(200))
    val mutations = LocalPendingMutation.current
    val leaving = removal.leaving.card?.let(::continueTarget)
    val leavingNow = leaving?.let(mutations::isPending) == true
    val stayed = leaving?.let(mutations::failure)
    var leftAt by remember { mutableStateOf<TimeMark?>(null) }
    var landOn by remember { mutableStateOf<String?>(null) }
    // A title that cannot leave comes back, and the remote with it unless the viewer moved on.
    LaunchedEffect(leaving, leavingNow, stayed) {
        if (leavingNow) { leftAt = lastNavigation.value; landOn = null }
        val index = visibleRows.indexOfFirst { it.id == CONTINUE_ROW }
        if (stayed == null || index < 0 || leftAt != lastNavigation.value) return@LaunchedEffect
        rows.landOnItem(index)
        landOn = removal.leaving.card?.let(::cardLookupKey)
    }
    // Changing rows should only retarget the moving layers. The screen itself
    // does not need to subscribe to the active index.
    LaunchedEffect(rowAlphas, rowFade) {
        snapshotFlow { if (browsing) activeRow else -1 }.collectLatest { selected ->
            kotlinx.coroutines.coroutineScope {
                visibleRows.forEachIndexed { index, row ->
                    val alpha = rowAlphas[row.id] ?: return@forEachIndexed
                    val target = if (index < selected) 0f else 1f
                    if (alpha.value != target) launch { alpha.animateTo(target, rowFade) }
                }
            }
        }
    }
    val featured = slides.ifEmpty { home?.featured.orEmpty().ifEmpty { listOfNotNull(home?.hero) } }
    val firstReadyRow = visibleRows.indexOfFirst { it.state == RowState.READY && it.cards.isNotEmpty() }
    var firstReadyAttached by remember(home?.scope?.profile_id, visibleRows.getOrNull(firstReadyRow)?.id) { mutableStateOf(false) }
    suspend fun focusWhenPlaced(requester: FocusRequester, ready: () -> Boolean): Boolean = withFrameTimeoutOrNull(1500) {
        snapshotFlow { ready() }.first { it }
        input.requestInputMode(InputMode.Keyboard)
        while (!runCatching { requester.requestFocus() }.getOrDefault(false)) withFrameNanos { }
        true
    } ?: false
    LaunchedEffect(restoreShelf) {
        if (restoreShelf) {
            val target = activeRowId?.let { id -> visibleRows.indexOfFirst { it.id == id } }
                ?.takeIf { it >= 0 } ?: activeRow.coerceIn(visibleRows.indices)
            activeRow = target
            activeRowId = visibleRows[target].id
            rows.requestScrollToItem(target)
            focusWhenPlaced(rowEntries[target]) { rows.layoutInfo.visibleItemsInfo.any { it.index == target } }
        }
    }
    fun enterRow(index: Int) {
        browsing = true
        activeRow = index
        activeRowId = visibleRows.getOrNull(index)?.id
        sectionScroll.focus(index)
    }
    LaunchedEffect(home?.scope?.profile_id, visibleRows.getOrNull(firstReadyRow)?.id, featured.isEmpty()) {
        if (!restoreShelf && !initialShelfFocusClaimed && featured.isEmpty() && home?.complete == true && firstReadyRow >= 0) {
            rows.requestScrollToItem(firstReadyRow)
            initialShelfFocusClaimed = focusWhenPlaced(firstCard) { firstReadyAttached }
        }
    }
    LaunchedEffect(featured.isNotEmpty()) {
        if (featured.isNotEmpty() && initialShelfFocusClaimed && browsing && lastNavigation.value == null) {
            browsing = false; focused.value = null; activeRow = -1; activeRowId = null; heroFocusEpoch++
        }
    }
    LaunchedEffect(home == null && error == null) {
        if (home == null && error == null) { withFrameNanos { }; navigationFocusEpoch++ }
    }
    LaunchedEffect(navigationFocusEpoch) {
        if (navigationFocusEpoch != 0) {
            focusWhenPlaced(navigationFocus) { navigationAttached }
        }
    }
    TvPageEntry {
        !browsing && heroRestore.focus.requestPlacedFocus() ||
            rowEntries.getOrNull(if (browsing) activeRow else firstReadyRow)?.requestPlacedFocus() == true
    }
    fun returnHero(up: Boolean = false) {
        browsing = false; focused.value = null; activeRow = -1; activeRowId = null; heroFocusEpoch++
        if (featured.isNotEmpty()) playFocus.requestFocus() else if (!up || corner?.enter() != true) navigationFocusEpoch++
        sectionScroll.focus(0, force = true)
    }
    LaunchedEffect(rowIds) {
        if (!browsing) return@LaunchedEffect
        val selected = activeRowId ?: return@LaunchedEffect
        val index = visibleRows.indexOfFirst { it.id == selected }
        if (index >= 0) { activeRow = index; return@LaunchedEffect }
        focused.value = null
        if (visibleRows.isEmpty()) {
            browsing = false; activeRow = -1; activeRowId = null
            if (featured.isNotEmpty()) heroFocusEpoch++
        } else {
            val fallback = activeRow.coerceIn(visibleRows.indices)
            activeRow = fallback
            activeRowId = visibleRows[fallback].id
            rows.requestScrollToItem(fallback)
            // The replacement shelf needs a layout pass before its entry accepts focus.
            withFrameNanos { }
            focusWhenPlaced(rowEntries[fallback]) { rows.layoutInfo.visibleItemsInfo.any { it.index == fallback } }
        }
    }
    TvShelfBack({ browsing }, backChanged) { returnHero() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = maxWidth / 1920.dp
        val viewport = maxWidth
        val easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
        val density = androidx.compose.ui.platform.LocalDensity.current
        val shelfHeading = with(density) { (36 * scale).sp.toDp() }.coerceAtLeast(40.dp * scale)
        val shelfHeader = shelfHeading + 12.dp * scale
        val shelfSlot = maxOf(shelfHeader + (255.2f * 1.5f + 76).dp * scale, with(density) { measuredShelfHeight.toDp() })
        val listTop = (maxHeight - 54.dp * scale - shelfSlot).coerceAtLeast(0.dp)
        val firstShelf = visibleRows.firstOrNull()
        val firstArtHeight = if (firstShelf?.id == "continue") 422.4f * 9f / 16f else 255.2f * 1.5f
        val firstHeight = if (firstShelfHeight > 0) with(density) { firstShelfHeight.toDp() }
            else shelfHeader + (firstArtHeight + if (firstShelf?.state == RowState.READY) 76f else 0f).dp * scale
        val shelfRoom = maxHeight - shelfHeading - 16.dp * scale
        // Shelves are bottom-aligned in a slot tall enough for a portrait row.
        val firstInset = (shelfSlot - firstHeight).coerceAtLeast(0.dp)
        val peekTop = minOf(824.dp * scale, shelfRoom) - firstInset
        val summaryLimit = { if (!browsing || activeRow == 0) listTop + firstInset else listTop }
        val shelfProgress = animateFloatAsState(if (browsing) 1f else 0f, motionSpec(tween(450, easing = easing)), label = "Billboard to rows")
        var heroTimerEnabled by remember(home?.scope?.owner()) { mutableStateOf(true) }
        LaunchedEffect(browsing) {
            if (browsing) heroTimerEnabled = false
            else if (!heroTimerEnabled) { frameDelay(450); heroTimerEnabled = true }
        }
        val carousel = rememberHeroCarousel(featured, !browsing && heroTimerEnabled, home?.scope?.owner(), parkAfterPass = true, covered = heroCovered, kept = heroShown)
        val portraitSelection = { activeRow >= 0 && visibleRows.getOrNull(activeRow)?.id != "continue" }
        // The exact request the browse plane's SoftArtwork makes, so the settle swap finds it warm.
        val softPlane = remember(viewport, scale, density) {
            val wPx = with(density) { viewport.toPx().toInt() }
            val hPx = with(density) { (620.dp * scale).toPx().toInt() }
            val sigma = with(density) { (70.dp * scale).toPx() / 4f }.toInt().coerceIn(1, 200)
            val build = { c: Card -> c.poster?.let { org.viptv.app.images.blurredArtwork(it, wPx, hPx, blur = sigma) ?: org.viptv.app.images.runtimeBlurSource(it) } }
            build
        }
        val arrival = rememberTvContentArrival(home != null)
        val pageState = homePageState(home, busy, error)
        if (pageState != ListPageState.Content) {
            if (pageState == ListPageState.Loading) TvHomeLoading(scale)
            else HomeStatus(home, error, busy, retry, navigate, Modifier, television = true, scale = scale)
        } else {
            Box(Modifier.fillMaxSize().then(arrival).onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key.isDirectional()) {
                    rapidNavigation.value = lastNavigation.value?.elapsedNow()?.inWholeMilliseconds?.let { it < 400 } == true
                    lastNavigation.value = TimeSource.Monotonic.markNow()
                    // A neighbouring shelf already has a placed entry and a
                    // saved column. Fall back to focus search for unloaded rows.
                    if (browsing && activeRow >= 0) {
                        val row = when (event.key) {
                            Key.DirectionUp -> activeRow - 1
                            Key.DirectionDown -> activeRow + 1
                            else -> return@onPreviewKeyEvent false
                        }
                        if (rows.layoutInfo.visibleItemsInfo.any { it.index == row } &&
                            visibleRows.getOrNull(row)?.state == RowState.READY &&
                            rowEntries.getOrNull(row)?.requestPlacedFocus() == true) return@onPreviewKeyEvent true
                    }
                }
                false
            }) {
                TvShelfBillboard(
                    focused, browsing, portraitSelection, carousel, scale, summaryLimit, softPlane, summaryCards, enrichSummary,
                    quietForMillis, rapidNavigation, restoreBrowsing,
                    first = visibleRows.getOrNull(firstReadyRow),
                    moving = { rows.isScrollInProgress || shelfStates.values.any { it.isScrollInProgress } },
                )
                carousel.card?.let { hero ->
                    TvHomeVisibility(!browsing, scale, -12, 220, retain = true, focusEnabled = { !browsing }, fadeParts = true) { fade ->
                        TvHero(hero, { if (!browsing) open(it) }, { if (!browsing) play(it) }, playFocus,
                            if (visibleRows.firstOrNull()?.cards?.isNotEmpty() == true) rowEntries.firstOrNull() else null,
                            carousel = carousel, focusEpoch = { heroFocusEpoch }, requestFocus = { !browsing && error == null },
                            save = { if (!browsing) save(it) }, isSaved = saved, restore = heroRestore,
                            room = shelfRoom - 24.dp * scale, fade = fade)
                    }
                }

                // One pixel inside the neighbouring shelf makes it available to
                // focus search. Keep the real viewport clipped to exactly one row.
                val gap = 40.dp * scale
                var warm by remember(home?.scope?.owner()) { mutableStateOf(false) }
                val ready = carousel.artworkSettled || carousel.card == null || browsing
                if (!warm && ready && visibleRows.size > 1) LaunchedEffect(rows) {
                    // Let the first artwork reach the display before composing the next shelf.
                    withFrameNanos { }
                    withFrameNanos { }
                    snapshotFlow { rows.isScrollInProgress }.first { !it }
                    warm = true
                }
                val padding = if (warm) gap + 1.dp else 0.dp
                LazyColumn(Modifier.fillMaxWidth().offset(y = listTop).height(shelfSlot).graphicsLayer {
                    clip = true
                    translationY = (peekTop - listTop).toPx() * (1f - shelfProgress.value)
                }.layout { measurable, constraints ->
                    val inset = padding.roundToPx()
                    val placeable = measurable.measure(constraints.offset(vertical = inset * 2))
                    layout(placeable.width, placeable.height - inset * 2) { placeable.place(0, -inset) }
                }, state = rows, sections = sectionScroll, contentPadding = PaddingValues(vertical = padding),
                    verticalArrangement = Arrangement.spacedBy(gap)) {
                    itemsIndexed(visibleRows, key = { _, row -> row.id }, contentType = { _, _ -> "row" }) { index, row ->
                        val shelfState = rememberPageListState()
                        DisposableEffect(row.id, shelfState) {
                            shelfStates[row.id] = shelfState
                            onDispose { shelfStates.remove(row.id) }
                        }
                        val alpha = rowAlphas.getOrPut(row.id) {
                            val hidden = Snapshot.withoutReadObservation { browsing && index < activeRow }
                            androidx.compose.animation.core.Animatable(if (hidden) 0f else 1f)
                        }
                        Box(Modifier.fillMaxWidth().height(shelfSlot).onFocusChanged { if (it.hasFocus) enterRow(index) }.focusGroup(), contentAlignment = androidx.compose.ui.Alignment.BottomStart) {
                            CompositionLocalProvider(LocalListRemoval provides
                                if (row.id == CONTINUE_ROW) removal.offer else LocalListRemoval.current) {
                                TvHomeShelf(row, scale, if (index == firstReadyRow) firstCard else null, showFocus = true,
                                    up = if (index == 0) ({ returnHero(up = true) }) else null,
                                    focus = { focused.value = it; focusedRowId = row.id; focusedKey = cardLookupKey(it); enterRow(index) }, open, more = moreRow, appending = row.id in rowBusy, appendError = rowErrors[row.id],
                                    firstPlaced = { firstReadyAttached = true },
                                    resume = rowEntries[index],
                                    rowAlpha = alpha,
                                    onHeightChange = { if (it > measuredShelfHeight) measuredShelfHeight = it; if (index == 0) firstShelfHeight = it },
                                    play = play, state = shelfState,
                                    seeAllFor = seeAllFor, openSeeAll = openSeeAll, logoAlpha = { shelfProgress.value },
                                    leaving = removal.leaving.takeIf { row.id == CONTINUE_ROW }, landOn = landOn.takeIf { row.id == CONTINUE_ROW },
                                    modifier = Modifier.wrapContentHeight(androidx.compose.ui.Alignment.Bottom, unbounded = true))
                            }
                        }
                    }
                }

            }
        }
        if (busy && home != null) androidx.compose.material3.LinearProgressIndicator(
            Modifier.fillMaxWidth().padding(horizontal = 96.dp * scale).padding(top = 146.dp * scale), color = org.viptv.app.theme.Palette.accent)
        removal.confirmation(television = true, scale = scale)
        TvHomeVisibility(!browsing, scale, 0, 200, retain = true) {
            DisposableEffect(Unit) { onDispose { navigationAttached = false } }
            Box(Modifier.focusRequester(navigationFocus).onGloballyPositioned { navigationAttached = true }
                .onPreviewKeyEvent { event ->
                    event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown &&
                        tabs?.tabFocused == true && carousel.card != null && (corner?.enter() == true || tabs.enterPage())
                }) {
                TopNavigation(Screen.Home, true, navigate, profile)
            }
        }
    }
}

// D-pad changes belong to this panel. Reading the current card in the Home
// layout would rebuild the hero, navigation and shelves on every focus step.
@Composable
private fun TvShelfBillboard(
    focused: State<Card?>, browsing: Boolean, portrait: () -> Boolean, carousel: HeroCarousel,
    scale: Float, shelfTop: () -> Dp, softPlane: (Card) -> String?, summaries: Map<String, Card>,
    enrich: (Card) -> Unit, quietForMillis: () -> Long?, rapid: State<Boolean>,
    restored: Boolean, first: HomeRow?, moving: () -> Boolean,
) {
    val artworkScale = (LocalDensity.current.density * scale).coerceAtLeast(1f)
    val selection = rememberTvBillboardSelection(focused, { browsing }, portrait, quietForMillis,
        softArtwork = softPlane, motionBusy = moving, resolve = { summaries[it.identity.id] ?: it }, enrich = enrich,
        settleMillis = { if (rapid.value) 350L else 120L }, startSettled = restored, pixelScale = artworkScale,
        preview = if (!browsing && carousel.artworkSettled) first?.cards?.firstOrNull() else null,
        previewPortrait = first?.id != CONTINUE_ROW)
    val card = selection?.card ?: carousel.card
    TvHomeBackdrop(card, browsing, portrait = selection?.portrait ?: false, hero = carousel.card, heroReady = carousel.artworkReady, prepared = selection)
    if (card != null) TvHomeVisibility(browsing && selection != null, scale, 0, 220, retain = selection != null,
        prepareBehindHero = selection?.artwork != null) {
        TvBrowseSummarySwap(card, scale, maxBottom = shelfTop() - 24.dp * scale)
    }
}

private fun Key.isDirectional(): Boolean =
    this == Key.DirectionLeft || this == Key.DirectionRight || this == Key.DirectionUp || this == Key.DirectionDown

@Composable
private fun TvShelfBack(browsing: () -> Boolean, backChanged: ((() -> Unit)?) -> Unit, up: () -> Unit) {
    val onBack by rememberUpdatedState(up)
    if (browsing()) DisposableEffect(backChanged) {
        backChanged { onBack() }
        onDispose { backChanged(null) }
    }
}
