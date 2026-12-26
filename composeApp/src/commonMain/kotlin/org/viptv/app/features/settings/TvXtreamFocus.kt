package org.viptv.app.features.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import org.viptv.app.components.PendingMutationUi
import org.viptv.app.connection.XtreamConnection
import org.viptv.app.state.xtreamActionTarget

internal enum class TvXtreamAction { Sync, Default, Check, Remove, Edit }

internal sealed interface TvXtreamFocusKey {
    data class Row(val id: Long) : TvXtreamFocusKey
    data class Action(val id: Long, val action: TvXtreamAction) : TvXtreamFocusKey
    data object Add : TvXtreamFocusKey
}

internal data class TvXtreamRemoval(val id: Long, val neighbor: TvXtreamFocusKey, val placed: Boolean = false)

@Stable
internal class TvXtreamFocusState {
    private val requesters = mutableMapOf<TvXtreamFocusKey, FocusRequester>()
    private val lastActions = mutableMapOf<Long, TvXtreamAction>()
    var focused: TvXtreamFocusKey? by mutableStateOf(null)
        private set
    var returnTarget: TvXtreamFocusKey? by mutableStateOf(null)
        private set
    var removal: TvXtreamRemoval? by mutableStateOf(null)
        private set

    fun bind(key: TvXtreamFocusKey, requester: FocusRequester) { requesters[key] = requester }
    fun track(key: TvXtreamFocusKey, hasFocus: Boolean) {
        if (hasFocus) focused = key else if (focused == key) focused = null
    }
    fun noteAction(id: Long, action: TvXtreamAction) { lastActions[id] = action }
    fun actionFor(id: Long): TvXtreamAction? = lastActions[id]
    fun returnTo(target: TvXtreamFocusKey) { removal = null; returnTarget = target }
    fun remove(id: Long, connections: List<XtreamConnection>?) {
        returnTarget = null
        removal = TvXtreamRemoval(id, neighbor(id, connections))
    }
    fun retryRow(id: Long) { removal = null; returnTarget = TvXtreamFocusKey.Row(id) }
    fun retryAction(id: Long, action: TvXtreamAction) { removal = null; returnTarget = TvXtreamFocusKey.Action(id, action) }
    fun retryFromList(id: Long, connections: List<XtreamConnection>?, mutations: PendingMutationUi) {
        if (actionFor(id) == TvXtreamAction.Remove) remove(id, connections) else retryRow(id)
        mutations.retry(xtreamActionTarget(id))
    }
    internal fun request(key: TvXtreamFocusKey): Boolean =
        requesters[key]?.let { runCatching { it.requestFocus() }.getOrDefault(false) } == true
    internal fun markPlaced(removal: TvXtreamRemoval) { this.removal = removal.copy(placed = true) }
    internal fun clearRemoval() { removal = null }
    internal fun clearReturn() { returnTarget = null }

    private fun neighbor(id: Long, connections: List<XtreamConnection>?): TvXtreamFocusKey {
        val list = connections.orEmpty()
        val index = list.indexOfFirst { it.id == id }
        if (index < 0) return TvXtreamFocusKey.Add
        list.getOrNull(index + 1)?.let { return TvXtreamFocusKey.Row(it.id) }
        if (index > 0) return TvXtreamFocusKey.Row(list[index - 1].id)
        return TvXtreamFocusKey.Add
    }
}

@Composable
internal fun rememberTvXtreamFocus(): TvXtreamFocusState = remember { TvXtreamFocusState() }

@Composable
internal fun TvXtreamFocusEffect(focus: TvXtreamFocusState, connections: List<XtreamConnection>?, detailOpen: Boolean,
    mutations: PendingMutationUi) {
    val returnTarget = focus.returnTarget
    val removal = focus.removal
    val pendingMutations = mutations.pending
    LaunchedEffect(returnTarget, removal, detailOpen, connections, pendingMutations) {
        if (returnTarget != null) {
            focus.requestWithin(returnTarget)
            focus.clearReturn()
            return@LaunchedEffect
        }
        val target = removal ?: return@LaunchedEffect
        if (detailOpen) return@LaunchedEffect
        val action = xtreamActionTarget(target.id)
        val pending = pendingMutations.isPending(action)
        if (!target.placed) {
            if (focus.requestWithin(target.neighbor)) focus.markPlaced(target)
            else if (!pending) focus.clearRemoval()
            return@LaunchedEffect
        }
        if (pending) return@LaunchedEffect
        if (pendingMutations.failure(action) != null) {
            if (focus.focused == target.neighbor) focus.requestWithin(TvXtreamFocusKey.Row(target.id))
            focus.clearRemoval()
        } else focus.clearRemoval()
    }
}

private suspend fun TvXtreamFocusState.requestWithin(key: TvXtreamFocusKey, frames: Int = 12): Boolean {
    repeat(frames) {
        if (request(key)) {
            withFrameNanos { }
            return true
        }
        withFrameNanos { }
    }
    return false
}
