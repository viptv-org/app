package org.viptv.app.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester

internal class TvChipRowFocus(val state: LazyListState) {
    private val requesters = mutableMapOf<Any, FocusRequester>()

    fun chip(key: Any): FocusRequester = requesters.getOrPut(key) { FocusRequester() }

    // From a row as wide as the page the focus search takes the chip above the row's middle.
    fun aboveName(): FocusRequester = state.layoutInfo.visibleItemsInfo.firstOrNull { it.offset >= 0 }?.let { chip(it.key) } ?: FocusRequester.Default
}

@Composable
internal fun rememberTvChipRowFocus(): TvChipRowFocus {
    val state = rememberPageListState()
    return remember(state) { TvChipRowFocus(state) }
}
