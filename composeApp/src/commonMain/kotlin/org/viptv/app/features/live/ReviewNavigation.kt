package org.viptv.app.features.live

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.viptv.app.components.*
import org.viptv.app.state.LineupReview
import org.viptv.app.state.ReviewAction
import org.viptv.app.state.ReviewProblem
import org.viptv.app.state.ReviewWrite

internal sealed interface ReviewStop {
    data object Close : ReviewStop
    data object Undo : ReviewStop
    data object Retry : ReviewStop
    data object Filter : ReviewStop
    data class Source(val index: Int) : ReviewStop
    data object Add : ReviewStop
}

internal class ReviewOrder(review: LineupReview, val count: Int, hasFilter: Boolean, val compact: Boolean) {
    val filter = hasFilter && review.request == null
    private val before = buildList {
        add(ReviewStop.Close)
        if (review.canUndo || review.saving == ReviewWrite.Undo) add(ReviewStop.Undo)
        if (review.problem == ReviewProblem.Read || review.problem?.refresh == true) add(ReviewStop.Retry)
        if (filter) add(ReviewStop.Filter)
    }
    private val add = review.choices.isNotEmpty()
    val canJumpToAdd = add && review.request == null
    private val size = before.size + count + if (add) 1 else 0

    private fun index(stop: ReviewStop) = when (stop) {
        ReviewStop.Add -> if (add) size - 1 else -1
        is ReviewStop.Source -> if (stop.index < count) before.size + stop.index else -1
        else -> before.indexOf(stop)
    }

    operator fun contains(stop: ReviewStop) = index(stop) >= 0

    fun step(stop: ReviewStop, delta: Int, wrap: Boolean): ReviewStop {
        val next = index(stop) + delta
        val target = if (wrap) next.mod(size) else next.coerceIn(0, size - 1)
        return when {
            target < before.size -> before[target]
            target < before.size + count -> ReviewStop.Source(target - before.size)
            else -> ReviewStop.Add
        }
    }

    fun listIndex(stop: ReviewStop): Int? = when (stop) {
        ReviewStop.Close -> if (compact) 0 else null
        ReviewStop.Add -> if (compact) count + 1 else null
        is ReviewStop.Source -> stop.index + 1
        else -> 0
    }
}

internal class ReviewNavigation(private val scope: CoroutineScope, private val list: LazyListState) {
    private class Target {
        val requester = FocusRequester()
        var action: ReviewAction? = null
    }

    private class Press(val key: Key, val start: Long?, val target: Target?, val action: ReviewAction?)

    private val attached = mutableMapOf<ReviewStop, Target>()
    private var current: ReviewStop = ReviewStop.Close
    private var requested: ReviewStop? = null
    private var movement: Job? = null
    private var lastRow: ReviewStop.Source? = null
    private var held by mutableStateOf<Press?>(null)

    @Composable
    fun control(stop: ReviewStop, action: ReviewAction?): Modifier {
        val target = remember(this, stop) { Target() }
        SideEffect { target.action = action }
        DisposableEffect(this, target) {
            attached[stop] = target
            onDispose { if (attached[stop] === target) attached.remove(stop) }
        }
        return Modifier.focusRequester(target.requester).onFocusChanged {
            if (it.isFocused) {
                if (stop != current) cancelPress()
                current = stop
                if (stop is ReviewStop.Source) lastRow = stop
            }
        }.graphicsLayer { alpha = if (held?.target === target && held?.action != null) .72f else 1f }
    }

    fun restore(order: ReviewOrder) {
        if (current !in order || current == ReviewStop.Close && requested == null) move(ReviewStop.Close, order)
        if (lastRow?.let { it !in order } == true) lastRow = null
    }

    private fun move(stop: ReviewStop, order: ReviewOrder) {
        movement?.cancel()
        requested = stop
        if (attached[stop]?.requester?.requestPlacedFocus() == true) {
            requested = null
            return
        }
        movement = scope.launch {
            order.listIndex(stop)?.let { list.scrollToItem(it) }
            repeat(8) {
                withFrameNanos { }
                if (attached[stop]?.requester?.requestPlacedFocus() == true) {
                    requested = null
                    return@launch
                }
            }
            requested = null
            attached[ReviewStop.Close]?.requester?.requestPlacedFocus()
        }
    }

    private fun cancelPress() {
        held?.let { held = Press(it.key, it.start, null, null) }
    }

    fun key(event: KeyEvent, order: ReviewOrder, send: (ReviewAction) -> Unit): Boolean {
        val key = event.key
        if (key in TvOkKeys || key == Key.Spacebar) {
            when (event.type) {
                KeyEventType.KeyDown -> {
                    val start = event.tvPressStart()
                    val target = attached[current]
                    if (!event.isCancelledOrRepeatedTvPress() && (held == null || start != null && start != held?.start))
                        held = Press(key, start, target, target?.action?.takeIf { requested == null })
                }
                KeyEventType.KeyUp -> held?.takeIf { it.key == key }?.let { press ->
                    held = null
                    val action = press.action
                    if (action != null && !event.isCancelledOrRepeatedTvPress() && press.target === attached[current] &&
                        press.target?.action == action) send(action)
                }
            }
            return true
        }
        if (event.type != KeyEventType.KeyDown) return true
        val from = requested ?: current
        val destination = when (key) {
            Key.Tab -> order.step(from, if (event.isShiftPressed) -1 else 1, true)
            Key.DirectionUp -> order.step(from, -1, false)
            Key.DirectionDown -> order.step(from, 1, false)
            Key.DirectionRight -> if (from is ReviewStop.Source && order.canJumpToAdd) ReviewStop.Add else null
            Key.DirectionLeft -> when (from) {
                ReviewStop.Add -> lastRow
                is ReviewStop.Source -> if (order.filter) ReviewStop.Filter else ReviewStop.Close
                else -> null
            }
            else -> null
        }
        if (destination != null && destination != from) {
            cancelPress()
            move(destination, order)
        }
        return true
    }
}
