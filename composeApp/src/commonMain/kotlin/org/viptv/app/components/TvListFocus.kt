package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val RECOVERY_FRAMES = 30

internal class TvListFocus(private val scope: CoroutineScope, private val whenEmptied: () -> FocusRequester?) {
    internal class Item {
        val focus = FocusRequester()
        var index = 0
        var focused = false
    }

    private val items = mutableSetOf<Item>()
    private var held: Item? = null
    private var recovery: Job? = null

    fun added(item: Item) { items += item }

    fun removed(item: Item) {
        items -= item
        if (held !== item) return
        held = null
        recovery?.cancel()
        recovery = scope.launch {
            // During a page change the remaining neighbours are detaching too.
            // Let disposal finish before looking for a replacement in a live list.
            repeat(RECOVERY_FRAMES) {
                withFrameNanos { }
                if (neighbour(item.index)?.requestPlacedFocus() == true) return@launch
            }
        }
    }

    // A removed item reports the loss of focus before it leaves the list, so the loss only counts a frame later.
    fun focusChanged(item: Item, focused: Boolean) {
        item.focused = focused
        if (focused) {
            held = item
            recovery?.cancel()
        } else if (held === item) scope.launch {
            withFrameNanos { }
            if (held === item && !item.focused) held = null
        }
    }

    private fun neighbour(index: Int): FocusRequester? {
        val next = items.filter { it.index >= index }.minByOrNull { it.index }
        if (next != null) return next.focus
        return items.maxByOrNull { it.index }?.focus ?: whenEmptied()
    }
}

internal val LocalTvListFocus = compositionLocalOf<TvListFocus?> { null }

@Composable
internal fun rememberTvListFocus(whenEmptied: FocusRequester? = null): TvListFocus? {
    if (!LocalTvFocusAnchoring.current) return null
    val scope = rememberCoroutineScope()
    val fallback = rememberUpdatedState(whenEmptied)
    return remember(scope) { TvListFocus(scope) { fallback.value } }
}

@Composable
internal fun Modifier.tvListItem(index: Int): Modifier {
    val list = LocalTvListFocus.current ?: return this
    val item = remember { TvListFocus.Item() }
    SideEffect { item.index = index }
    DisposableEffect(list, item) {
        list.added(item)
        onDispose { list.removed(item) }
    }
    return focusRequester(item.focus).onFocusChanged { list.focusChanged(item, it.hasFocus) }
}
