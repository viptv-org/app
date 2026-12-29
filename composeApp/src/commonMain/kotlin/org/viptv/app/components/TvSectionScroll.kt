package org.viptv.app.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// Aligns whole sections without letting a descendant card's bounds hide the section heading.
internal class TvSectionScroll(private val state: LazyListState, private val scope: CoroutineScope, private val reduceMotion: () -> Boolean) {
    private var motion: Job? = null
    private var target: Int? = null

    fun focus(index: Int, force: Boolean = false, after: (() -> Unit)? = null) {
        if (!force && target == index) return
        target = index
        motion?.cancel()
        // Leaving the first shelf often asks the list to go back to its
        // current position. Avoid starting an extra lazy-layout pass.
        if (after == null && !state.isScrollInProgress && state.layoutInfo.totalItemsCount > 0 &&
            state.firstVisibleItemIndex == index && state.firstVisibleItemScrollOffset == 0) {
            motion = null
            return
        }
        motion = scope.launch {
            align(index)
            after?.invoke()
        }
    }

    suspend fun realign() {
        motion?.join()
        target?.let { align(it) }
    }

    private suspend fun align(index: Int) {
        // The native list resolves the item against current layout and owns frame scheduling.
        when {
            index in 0 until state.layoutInfo.totalItemsCount ->
                if (reduceMotion()) state.scrollToItem(index) else state.animateScrollToItem(index)
            state.layoutInfo.totalItemsCount == 0 -> state.landOnItem(index)
        }
    }

    fun cancel() { motion?.cancel(); target = null }
}

@Composable
internal fun rememberTvSectionScroll(state: LazyListState): TvSectionScroll {
    val scope = rememberCoroutineScope()
    val reduceMotion = rememberUpdatedState(LocalReducedMotion.current)
    val controller = remember(state, scope) { TvSectionScroll(state, scope) { reduceMotion.value } }
    DisposableEffect(controller) { onDispose { controller.cancel() } }
    return controller
}
