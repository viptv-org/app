@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package org.viptv.app.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.relocation.bringIntoView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

internal val LocalTvFocusAnchoring = staticCompositionLocalOf { false }

internal val LocalTvScale = staticCompositionLocalOf { 1f }

internal class LeadingFocusScroll(private val inset: Float, private val fromEnd: Boolean = false) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        if (fromEnd) offset + size - (containerSize - inset) else offset - inset

    fun logicalScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        calculateScrollDistance(offset, size, containerSize) * if (fromEnd) -1f else 1f
}

// A section list has one explicit owner; nested collections install their own native policy.
private object SectionFocusScroll : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = 0f
}

@Composable
internal fun TvFocusEnvironment(television: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalTvFocusAnchoring provides television, content = content)
}

@Composable
internal fun TvFocusScroll(
    horizontal: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    reverseLayout: Boolean = false,
    sectionControlled: Boolean = false,
    content: @Composable () -> Unit,
) {
    if (!LocalTvFocusAnchoring.current) { content(); return }
    val direction = LocalLayoutDirection.current
    val fromEnd = reverseLayout xor (horizontal && direction == LayoutDirection.Rtl)
    val inset = with(LocalDensity.current) {
        (if (horizontal) {
            if (fromEnd) contentPadding.calculateRightPadding(direction) else contentPadding.calculateLeftPadding(direction)
        } else if (fromEnd) contentPadding.calculateBottomPadding() else contentPadding.calculateTopPadding()).toPx()
    }
    val spec = remember(inset, fromEnd, sectionControlled) {
        if (sectionControlled) SectionFocusScroll else LeadingFocusScroll(inset, fromEnd)
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

@Composable
internal fun TvScrollColumn(scale: Float, modifier: Modifier = Modifier, verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit) {
    val room = PaddingValues(vertical = tvRingReach(scale))
    val scroll = rememberScrollState()
    TvFocusScroll(contentPadding = room) {
        Column(modifier.tvRingRoom(tvRingReach(scale), horizontal = false).verticalScroll(scroll).then(FocusStaysInViewElement(scroll)).padding(room),
            verticalArrangement, content = content)
    }
}

private class RingRoomScroll(private val spec: BringIntoViewSpec, private val room: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        spec.calculateScrollDistance(offset - room, size + 2 * room, containerSize)
}

// A scroll container clips at its edges: the focused control stops this far inside them, so its ring stays whole.
@Composable
internal fun TvRingRoomScroll(room: Dp, content: @Composable () -> Unit) {
    val spec = LocalBringIntoViewSpec.current
    val pixels = with(LocalDensity.current) { room.toPx() }
    CompositionLocalProvider(LocalBringIntoViewSpec provides remember(spec, pixels) { RingRoomScroll(spec, pixels) }, content = content)
}

// The scroll area forgets a focused control it could not bring all the way to the top, so one at the end is cut off when the area shrinks.
private data class FocusStaysInViewElement(val scroll: ScrollState) : ModifierNodeElement<FocusStaysInViewNode>() {
    override fun create() = FocusStaysInViewNode(scroll)
    override fun update(node: FocusStaysInViewNode) = node.follow(scroll)
    override fun InspectorInfo.inspectableProperties() { name = "focusStaysInView" }
}

private class FocusStaysInViewNode(private var scroll: ScrollState) : Modifier.Node(), BringIntoViewModifierNode, FocusEventModifierNode {
    private var wanted: (() -> Rect?)? = null
    private var following: Job? = null

    override fun onAttach() = follow(scroll)

    fun follow(next: ScrollState) {
        scroll = next
        following?.cancel()
        following = coroutineScope.launch {
            snapshotFlow { next.viewportSize }.distinctUntilChanged().collectLatest { wanted?.let { bringIntoView(it) } }
        }
    }

    override fun onFocusEvent(focusState: FocusState) { if (!focusState.hasFocus) wanted = null }

    override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) {
        val bounds = {
            if (!isAttached || !childCoordinates.isAttached) null
            else boundsProvider()?.translate(requireLayoutCoordinates().localPositionOf(childCoordinates, Offset.Zero))
        }
        wanted = bounds
        bringIntoView(bounds)
    }
}

// A list that scrolls to something inside the block scrolls to the block's own top, so a field keeps its label.
internal fun Modifier.scrollsAsOne(): Modifier = this then ScrollsAsOneElement

private object ScrollsAsOneElement : ModifierNodeElement<ScrollsAsOneNode>() {
    override fun create() = ScrollsAsOneNode()
    override fun update(node: ScrollsAsOneNode) = Unit
    override fun InspectorInfo.inspectableProperties() { name = "scrollsAsOne" }
    override fun equals(other: Any?) = other === this
    override fun hashCode() = 1
}

private class ScrollsAsOneNode : Modifier.Node(), BringIntoViewModifierNode {
    override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) = bringIntoView()
}
