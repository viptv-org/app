@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package org.viptv.app.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusTargetModifierNode
import androidx.compose.ui.focus.Focusability
import androidx.compose.ui.focus.getFocusedRect
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.*
import kotlin.math.abs

private class CollectionBounds {
    var node: CollectionFocusNode? = null
    var viewport by mutableStateOf(IntSize.Zero)
}
private data class CollectionFocusElement(val bounds: CollectionBounds) : ModifierNodeElement<CollectionFocusNode>() {
    override fun create() = CollectionFocusNode(bounds)
    override fun update(node: CollectionFocusNode) = node.reportTo(bounds)
    override fun InspectorInfo.inspectableProperties() { name = "tvCollectionUpdates" }
}
private class CollectionFocusNode(private var bounds: CollectionBounds) : DelegatingNode(), LayoutAwareModifierNode {
    val focus = delegate(FocusTargetModifierNode(focusability = Focusability.Never))
    private var viewport = IntSize.Zero

    fun reportTo(next: CollectionBounds) {
        if (bounds.node === this) bounds.node = null
        bounds = next
        next.node = this
        next.viewport = viewport
    }

    override fun onAttach() { bounds.node = this }
    override fun onDetach() { if (bounds.node === this) bounds.node = null }
    override fun onRemeasured(size: IntSize) {
        viewport = size
        bounds.viewport = size
    }
}

@Composable
internal fun Modifier.tvCollectionUpdates(
    state: ScrollableState,
    horizontal: Boolean,
    sections: TvSectionScroll? = null,
    revision: () -> Pair<Int, List<Pair<Int, Any>>> = { 0 to emptyList() },
): Modifier {
    if (!LocalTvFocusAnchoring.current) return this
    val anchor = LocalBringIntoViewSpec.current as? LeadingFocusScroll
    if (anchor == null && sections == null) return this
    val bounds = remember(state) { CollectionBounds() }
    val reduceMotion = rememberUpdatedState(LocalReducedMotion.current)
    LaunchedEffect(state, anchor, sections) {
        var previous: Pair<Int, List<Pair<Int, Any>>>? = null
        var length = 0
        var resized = false
        snapshotFlow { Triple(revision(), bounds.viewport.let { if (horizontal) it.width else it.height }, state.isScrollInProgress) }
            .filter { !it.third }.map { it.first to it.second }.distinctUntilChanged()
            .collectLatest { (current, viewport) ->
                val old = previous
                if (length != 0 && viewport != length) resized = true
                previous = current
                length = viewport
                if (old == null) return@collectLatest
                val oldKeys = old.second.toMap()
                // A new visible window is ordinary scrolling, not a content revision.
                val revised = anchor != null && (old.first != current.first || current.second.any { (index, key) ->
                    index in oldKeys && oldKeys[index] != key
                })
                if (!resized && !revised) return@collectLatest
                withFrameNanos { }
                if (state.isScrollInProgress) return@collectLatest
                val node = bounds.node?.takeIf { it.isAttached } ?: return@collectLatest
                fun focused() = node.focus.getFocusedRect()?.let { if (horizontal) it.left to it.width else it.top to it.height }
                try {
                    if (resized && focused() != null) sections?.realign()
                    resized = false
                    val (start, size) = focused() ?: return@collectLatest
                    val container = node.requireLayoutCoordinates().size.let { if (horizontal) it.width else it.height }.toFloat()
                    val delta = anchor?.logicalScrollDistance(start, size, container)
                        ?: minOf(start, start + size - container).coerceAtLeast(0f)
                    if (abs(delta) <= .5f || delta > 0 && !state.canScrollForward || delta < 0 && !state.canScrollBackward) return@collectLatest
                    if (reduceMotion.value) state.scrollBy(delta) else state.animateScrollBy(delta)
                } catch (_: CancellationException) {
                    // A new native focus or gesture mutation wins; keep observing later data changes.
                    currentCoroutineContext().ensureActive()
                }
            }
    }
    return then(CollectionFocusElement(bounds))
}

@Composable
internal fun Modifier.tvVerticalScroll(state: ScrollState = rememberScrollState()): Modifier =
    tvCollectionUpdates(state, horizontal = false).verticalScroll(state)
