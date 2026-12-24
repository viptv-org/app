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
import androidx.compose.foundation.lazy.LazyRow as FoundationLazyRow
import androidx.compose.foundation.lazy.LazyColumn as FoundationLazyColumn
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid as FoundationLazyVerticalGrid
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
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
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

private fun Modifier.pageEdgeFades(top: Boolean, bottom: Boolean, bar: Dp): Modifier = when {
    top && bottom -> scrollEdgeFade(ScrollEdge.Top)
        .then(scrollEdgeFade(ScrollEdge.Bottom, height = bar + ScrollEdgeFadeHeight))
    top -> scrollEdgeFade(ScrollEdge.Top)
    bottom -> scrollEdgeFade(ScrollEdge.Bottom, height = bar + ScrollEdgeFadeHeight)
    else -> this
}

// Derived so scrolling recomposes the page only when an edge starts or stops fading.
@Composable
private fun Modifier.pageEdgeFades(state: ScrollableState, top: Boolean, bottom: Boolean): Modifier {
    val backward = remember(state) { derivedStateOf { state.canScrollBackward } }.value
    val forward = remember(state) { derivedStateOf { state.canScrollForward } }.value
    return pageEdgeFades(top && backward, bottom && forward, BottomBarHeight + LocalBottomInset.current)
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

internal class SizedContentType(val size: IntSize, val type: Any?) {
    override fun equals(other: Any?): Boolean = other is SizedContentType && size == other.size && type == other.type
    override fun hashCode(): Int = 31 * size.hashCode() + (type?.hashCode() ?: 0)
    override fun toString(): String = "$type at $size"
}

internal fun Any?.originalContentType(): Any? = (this as? SizedContentType)?.type ?: this

private fun Any?.sizedBy(size: IntSize): Any = SizedContentType(size, this)

private class SizedLazyListScope(private val delegate: LazyListScope, private val size: IntSize) : LazyListScope {
    override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        delegate.item(key, contentType.sizedBy(size), content)
    }

    override fun items(count: Int, key: ((index: Int) -> Any)?, contentType: (index: Int) -> Any?, itemContent: @Composable LazyItemScope.(index: Int) -> Unit) {
        delegate.items(count, key, { contentType(it).sizedBy(size) }, itemContent)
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
    val outer = if (LocalTvFocusAnchoring.current) modifier.fillMaxWidth() else modifier
    TvFocusScroll(horizontal = true, contentPadding = paddedContent, reverseLayout = reverseLayout) {
        val ring = if (LocalTvFocusAnchoring.current) Modifier.tvRingRoom(room, vertical = false) else Modifier
        val anchored = ring.tvCollectionUpdates(state, horizontal = true) {
            state.layoutInfo.let { it.totalItemsCount to it.visibleItemsInfo.map { item -> item.index to item.key } }
        }
        val pointer = if (LocalPointerHover.current && userScrollEnabled) Modifier.pointerRowScroll(state, reverseLayout, wheelScrollsRow) else Modifier
        CompositionLocalProvider(LocalTvListFocus provides rememberTvListFocus()) {
            BoxWithConstraints(outer, propagateMinConstraints = true) {
                val size = IntSize(constraints.maxWidth, constraints.maxHeight)
                FoundationLazyRow(anchored.then(pointer), state, paddedContent, reverseLayout, horizontalArrangement,
                    verticalAlignment, flingBehavior, userScrollEnabled) {
                    val scope = SizedLazyListScope(this, size)
                    content(scope)
                }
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
    sectionControlled: Boolean = false,
    topEdgeFade: Boolean = LocalBarsFadeContent.current,
    whenEmptied: FocusRequester? = null,
    content: LazyListScope.() -> Unit,
) {
    val paddedContent = contentPadding.withPageBottomClearance()
    val phoneScroll = pagePhoneScroll()
    observePhoneScroll(phoneScroll, state)
    TvFocusScroll(contentPadding = paddedContent, reverseLayout = reverseLayout, sectionControlled = sectionControlled) {
        val anchored = Modifier.phoneScrollDirection(phoneScroll).tvCollectionUpdates(state, horizontal = false) {
            state.layoutInfo.let { it.totalItemsCount to it.visibleItemsInfo.map { item -> item.index to item.key } }
        }.pageEdgeFades(state, topEdgeFade, false)
        CompositionLocalProvider(LocalVerticalPage provides true, LocalTvListFocus provides rememberTvListFocus(whenEmptied)) {
            BoxWithConstraints(modifier, propagateMinConstraints = true) {
                val size = IntSize(constraints.maxWidth, constraints.maxHeight)
                FoundationLazyColumn(anchored, state, paddedContent, reverseLayout, verticalArrangement,
                    horizontalAlignment, flingBehavior, userScrollEnabled) {
                    val scope = SizedLazyListScope(this, size)
                    content(scope)
                }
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
    tvScale: Float = LocalTvScale.current,
    content: LazyGridScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focus = if (LocalTvFocusAnchoring.current) remember(state, scope) { TvGridFocus(state, scope) } else null
    val entered = if (entry == null) Modifier
        else Modifier.focusRequester(entry).focusProperties { onEnter = { if (requestedFocusDirection != FocusDirection.Enter) focus?.enter() } }.focusGroup()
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
            BoxWithConstraints(modifier, propagateMinConstraints = true) {
                val size = IntSize(constraints.maxWidth, constraints.maxHeight)
                key(size) {
                    FoundationLazyVerticalGrid(columns, anchored,
                        state, paddedContent, reverseLayout, verticalArrangement, horizontalArrangement, flingBehavior, userScrollEnabled, content = content)
                }
            }
        }
    }
}
