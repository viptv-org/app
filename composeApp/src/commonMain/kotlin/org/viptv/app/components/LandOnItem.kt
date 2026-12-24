package org.viptv.app.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot

internal fun LazyListState.shows(index: Int): Boolean = layoutInfo.visibleItemsInfo.any { it.index == index }

internal fun LazyGridState.shows(index: Int): Boolean = layoutInfo.visibleItemsInfo.any { it.index == index }

internal fun LazyListState.landOnItem(index: Int) {
    Snapshot.withoutReadObservation { if (!shows(index)) requestScrollToItem(index) }
}

internal fun LazyGridState.landOnItem(index: Int) {
    Snapshot.withoutReadObservation { if (!shows(index)) requestScrollToItem(index) }
}

@Composable
internal fun LandOnItem(list: LazyListState, index: Int?) {
    val placed = remember(list) { BooleanArray(1) }
    if (index == null || placed[0]) return
    placed[0] = true
    list.landOnItem(index)
}
