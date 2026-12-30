package org.viptv.app.features.home

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import org.viptv.app.components.LeavingCard
import org.viptv.app.connection.cardLookupKey
import org.viptv.engine.wire.Card

// Local catalogs can publish their rows before the hero. At the top of Home,
// keep the start of the page in view instead of anchoring the first poster
// row and pushing the new hero off screen. Never interrupt a drag or return.
@Composable
internal fun KeepStartOnHeroArrival(state: LazyListState, hasHero: Boolean) {
    val previous = remember(state) { mutableStateOf(hasHero) }
    SideEffect {
        if (!previous.value && hasHero && !state.isScrollInProgress &&
            state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0) {
            state.requestScrollToItem(0)
        }
        previous.value = hasHero
    }
}

// A row at its start follows the card now first; a row the viewer is in keeps the card it shows at the leading edge.
@Composable
internal fun FollowNewFirstCard(state: LazyListState, cards: List<Card>, keepPlace: Boolean) {
    val first = cards.firstOrNull()?.let(::cardLookupKey)
    val previous = remember(state) { arrayOfNulls<Any>(1) }
    val before = previous[0]
    SideEffect { previous[0] = first }
    if (before == first) return
    Snapshot.withoutReadObservation {
        if (state.isScrollInProgress) return@withoutReadObservation
        if (state.firstVisibleItemIndex != 0 || state.firstVisibleItemScrollOffset != 0) return@withoutReadObservation
        if (!keepPlace) { state.requestScrollToItem(0); return@withoutReadObservation }
        val shown = cards.indexOfFirst { cardLookupKey(it) == before }
        if (shown > 0) state.requestScrollToItem(shown)
    }
}

@Composable
internal fun ShowReturnedCard(state: LazyListState, cards: List<Card>, leaving: LeavingCard) {
    val key = leaving.card?.let(::cardLookupKey)
    val index = if (key == null) -1 else cards.indexOfFirst { cardLookupKey(it) == key }
    val previous = remember(state, key) { intArrayOf(index) }
    val before = previous[0]
    SideEffect { previous[0] = index }
    if (index < 0 || before >= 0) return
    Snapshot.withoutReadObservation { if (index <= state.firstVisibleItemIndex) state.requestScrollToItem(index) }
}
