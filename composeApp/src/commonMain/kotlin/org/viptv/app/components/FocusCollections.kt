package org.viptv.app.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.LazyRow as FoundationLazyRow
import androidx.compose.foundation.lazy.LazyColumn as FoundationLazyColumn
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid as FoundationLazyVerticalGrid
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
private fun Modifier.pageEdgeFades(state: ScrollableState, top: Boolean, bottom: Boolean): Modifier {
    val bar = BottomBarHeight + LocalBottomInset.current
    return when {
        top && bottom -> scrollEdgeFade(ScrollEdge.Top) { state.canScrollBackward }
            .then(scrollEdgeFade(ScrollEdge.Bottom, height = bar + ScrollEdgeFadeHeight) { state.canScrollForward })
        top -> scrollEdgeFade(ScrollEdge.Top) { state.canScrollBackward }
        bottom -> scrollEdgeFade(ScrollEdge.Bottom, height = bar + ScrollEdgeFadeHeight) { state.canScrollForward }
        else -> this
    }
}

@Composable
internal fun pagePhoneScroll(): PhoneScroll? = LocalPhoneScroll.current?.takeUnless { LocalVerticalPage.current }

@Composable
internal fun observePhoneScroll(phoneScroll: PhoneScroll?, vararg scrollers: ScrollableState) {
    phoneScroll ?: return
    LaunchedEffect(phoneScroll, *scrollers) {
        snapshotFlow { scrollers.any { it.canScrollBackward } to phoneScroll.barHidden }.collect { (backward, _) -> phoneScroll.onScrolled(backward) }
    }
}

@Composable
internal fun Modifier.phoneScrollDirection(phoneScroll: PhoneScroll?): Modifier {
    phoneScroll ?: return this
    val connection = remember(phoneScroll) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (consumed.y != 0f) phoneScroll.onScrollDelta(consumed.y)
                return Offset.Zero
            }
        }
    }
    return nestedScroll(connection)
}

// Only the page's own scroller clears the bar; a scroller nested inside one keeps its edges.
@Composable
private fun PaddingValues.withPageBottomClearance(): PaddingValues {
    val clearance = if (LocalVerticalPage.current) 0.dp else LocalBottomClearance.current
    return grownBy(bottom = clearance)
}

@Composable
private fun PaddingValues.grownBy(horizontal: Dp = 0.dp, top: Dp = 0.dp, bottom: Dp = 0.dp): PaddingValues {
    if (horizontal == 0.dp && top == 0.dp && bottom == 0.dp) return this
    val direction = LocalLayoutDirection.current
    return PaddingValues(
        start = calculateStartPadding(direction) + horizontal,
        top = calculateTopPadding() + top,
        end = calculateEndPadding(direction) + horizontal,
        bottom = calculateBottomPadding() + bottom,
    )
}

// Zero away from the TV: only its focus treatment reaches past a card.
@Composable
private fun ringRoom(tvScale: Float): Dp = if (LocalTvFocusAnchoring.current) tvRingReach(tvScale) else 0.dp

internal val LocalWindowWidth = compositionLocalOf { 0 }

internal class SizedContentType(val width: Int, val type: Any?) {
    override fun equals(other: Any?): Boolean = other is SizedContentType && width == other.width && type == other.type
    override fun hashCode(): Int = 31 * width + (type?.hashCode() ?: 0)
    override fun toString(): String = "$type at width $width"
}

private fun Any?.sizedBy(width: Int): Any = SizedContentType(width, this)

private class SizedLazyListScope(private val delegate: LazyListScope, private val width: Int) : LazyListScope {
    override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        delegate.item(key, contentType.sizedBy(width), content)
    }

    override fun items(count: Int, key: ((index: Int) -> Any)?, contentType: (index: Int) -> Any?, itemContent: @Composable LazyItemScope.(index: Int) -> Unit) {
        delegate.items(count, key, { contentType(it).sizedBy(width) }, itemContent)
    }

    override fun stickyHeader(key: Any?, contentType: Any?, content: @Composable LazyItemScope.(index: Int) -> Unit) {
        delegate.stickyHeader(key, contentType.sizedBy(width), content)
    }
}

@Composable
internal fun FocusLazyRow(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberPageListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    reverseLayout: Boolean = false,
    horizontalArrangement: Arrangement.Horizontal = if (reverseLayout) Arrangement.End else Arrangement.Start,
    verticalAlignment: Alignment.Vertical = Alignment.Top,
    flingBehavior: FlingBehavior = ScrollableDefaults.flingBehavior(),
    userScrollEnabled: Boolean = true,
    wheelScrollsRow: Boolean = !LocalVerticalPage.current,
    tvScale: Float = LocalTvScale.current,
    content: LazyListScope.() -> Unit,
) {
    val room = ringRoom(tvScale)
    val paddedContent = contentPadding.grownBy(horizontal = room)
    val width = LocalWindowWidth.current
    TvFocusScroll(horizontal = true, contentPadding = paddedContent, reverseLayout = reverseLayout) {
        val roomy = if (LocalTvFocusAnchoring.current) modifier.fillMaxWidth().tvRingRoom(room, vertical = false) else modifier
        val anchored = roomy.tvCollectionUpdates(state, horizontal = true) {
            state.layoutInfo.let { it.totalItemsCount to it.visibleItemsInfo.map { item -> item.index to item.key } }
        }
        val pointer = if (LocalPointerHover.current && userScrollEnabled) Modifier.pointerRowScroll(state, reverseLayout, wheelScrollsRow) else Modifier
        CompositionLocalProvider(LocalTvListFocus provides rememberTvListFocus()) {
            FoundationLazyRow(anchored.then(pointer), state, paddedContent, reverseLayout, horizontalArrangement,
                verticalAlignment, flingBehavior, userScrollEnabled) {
                val scope = SizedLazyListScope(this, width)
                content(scope)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private class RoomyFocusScroll(private val spec: BringIntoViewSpec, private val room: Float) : BringIntoViewSpec by spec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        spec.calculateScrollDistance(offset - room, size, containerSize - 2 * room)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FocusScrollRow(
    state: ScrollState,
    modifier: Modifier = Modifier,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    tvScale: Float = LocalTvScale.current,
    content: @Composable RowScope.() -> Unit,
) {
    val room = ringRoom(tvScale)
    val spec = LocalBringIntoViewSpec.current
    val roomPx = with(LocalDensity.current) { room.toPx() }
    CompositionLocalProvider(LocalBringIntoViewSpec provides remember(spec, roomPx) { RoomyFocusScroll(spec, roomPx) }) {
        Row(modifier.tvRingRoom(room, vertical = false).horizontalScroll(state).padding(horizontal = room),
            horizontalArrangement, content = content)
    }
}

@Composable
internal fun FocusLazyColumn(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberPageListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    reverseLayout: Boolean = false,
    verticalArrangement: Arrangement.Vertical = if (reverseLayout) Arrangement.Bottom else Arrangement.Top,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    flingBehavior: FlingBehavior = ScrollableDefaults.flingBehavior(),
    userScrollEnabled: Boolean = true,
    sections: TvSectionScroll? = null,
    topEdgeFade: Boolean = LocalBarsFadeContent.current,
    whenEmptied: FocusRequester? = null,
    tvScale: Float = LocalTvScale.current,
    content: LazyListScope.() -> Unit,
) {
    val room = if (sections != null) 0.dp else ringRoom(tvScale)
    val paddedContent = contentPadding.withPageBottomClearance().grownBy(top = room, bottom = room)
    val phoneScroll = pagePhoneScroll()
    observePhoneScroll(phoneScroll, state)
    val width = LocalWindowWidth.current
    TvFocusScroll(contentPadding = paddedContent, reverseLayout = reverseLayout, sectionControlled = sections != null) {
        val anchored = modifier.tvRingRoom(room, horizontal = false).phoneScrollDirection(phoneScroll).tvCollectionUpdates(state, horizontal = false, sections) {
            state.layoutInfo.let { it.totalItemsCount to it.visibleItemsInfo.map { item -> item.index to item.key } }
        }.pageEdgeFades(state, topEdgeFade, false)
        CompositionLocalProvider(LocalVerticalPage provides true, LocalTvListFocus provides rememberTvListFocus(whenEmptied)) {
            FoundationLazyColumn(anchored, state, paddedContent, reverseLayout, verticalArrangement,
                horizontalAlignment, flingBehavior, userScrollEnabled) {
                val scope = SizedLazyListScope(this, width)
                content(scope)
            }
        }
    }
}

@Composable
internal fun FocusLazyVerticalGrid(
    columns: GridCells,
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberPageGridState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    reverseLayout: Boolean = false,
    verticalArrangement: Arrangement.Vertical = if (reverseLayout) Arrangement.Bottom else Arrangement.Top,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    flingBehavior: FlingBehavior = ScrollableDefaults.flingBehavior(),
    userScrollEnabled: Boolean = true,
    topEdgeFade: Boolean = LocalBarsFadeContent.current,
    entry: FocusRequester? = null,
    cardIndices: IntRange? = null,
    gridFocus: TvGridFocus? = null,
    posterGrid: Boolean = false,
    tvScale: Float = LocalTvScale.current,
    content: LazyGridScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focus = gridFocus ?: if (LocalTvFocusAnchoring.current) remember(state, scope) { TvGridFocus(state, scope) } else null
    if (focus != null) androidx.compose.runtime.SideEffect { focus.cardIndices = cardIndices }
    val entered = if (entry == null) modifier
        else modifier.focusRequester(entry).focusProperties { onEnter = { if (requestedFocusDirection != FocusDirection.Enter) focus?.enter() } }.focusGroup()
    val room = ringRoom(tvScale)
    val paddedContent = contentPadding.withPageBottomClearance().grownBy(top = room, bottom = room)
    val phoneScroll = pagePhoneScroll()
    observePhoneScroll(phoneScroll, state)
    DisposableEffect(focus) { onDispose { focus?.cancel() } }
    TvFocusScroll(contentPadding = paddedContent, reverseLayout = reverseLayout) {
        CompositionLocalProvider(LocalTvGridFocus provides focus, LocalTvListFocus provides rememberTvListFocus(), LocalVerticalPage provides true) {
            val anchored = entered.tvRingRoom(room, horizontal = false).phoneScrollDirection(phoneScroll).tvCollectionUpdates(state, horizontal = false) {
                state.layoutInfo.let { it.totalItemsCount to it.visibleItemsInfo.map { item -> item.index to item.key } }
            }.pageEdgeFades(state, topEdgeFade, false)
            // A fixed distance keeps about one poster row ready for a quick reversal.
            val window = when {
                posterGrid && LocalCardOverflow.current -> remember { LazyLayoutCacheWindow(220.dp, 180.dp) }
                // The first movement must not be responsible for composing
                // a whole line of seven cards on the display thread.
                gridFocus != null && cardIndices != null -> remember(tvScale) {
                    LazyLayoutCacheWindow(540.dp * tvScale, 460.dp * tvScale)
                }
                else -> LazyGridDefaults.cacheWindow(state)
            }
            FoundationLazyVerticalGrid(columns, anchored,
                state, paddedContent, reverseLayout, verticalArrangement, horizontalArrangement, flingBehavior, userScrollEnabled,
                cacheWindow = window, content = content)
        }
    }
}
