package org.viptv.app.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridPrefetchStrategy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import org.viptv.app.images.nestedLazyPrefetch

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberPageListState(initialFirstVisibleItemIndex: Int = 0, initialFirstVisibleItemScrollOffset: Int = 0): LazyListState =
    if (nestedLazyPrefetch) rememberLazyListState(initialFirstVisibleItemIndex, initialFirstVisibleItemScrollOffset)
    else rememberLazyListState(initialFirstVisibleItemIndex, initialFirstVisibleItemScrollOffset,
        remember { LazyListPrefetchStrategy(nestedPrefetchItemCount = 0) })

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberPageGridState(initialFirstVisibleItemIndex: Int = 0, initialFirstVisibleItemScrollOffset: Int = 0): LazyGridState =
    if (nestedLazyPrefetch) rememberLazyGridState(initialFirstVisibleItemIndex, initialFirstVisibleItemScrollOffset)
    else rememberLazyGridState(initialFirstVisibleItemIndex, initialFirstVisibleItemScrollOffset,
        remember { LazyGridPrefetchStrategy(nestedPrefetchItemCount = 0) })
