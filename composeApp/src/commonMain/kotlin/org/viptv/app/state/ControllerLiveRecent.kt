package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.liveChannels
import org.viptv.engine.wire.LiveChannel
import org.viptv.engine.wire.LiveQuery

internal fun ApplicationState.liveChannel(id: String): LiveChannel? =
    livePage?.channels?.firstOrNull { it.id == id } ?: liveRecent.firstOrNull { it.id == id }

fun ApplicationController.loadLiveRecent() {
    val state = mutable.value
    if (state.screen !in LiveGuideScreens) return
    val profile = state.selectedProfile ?: return
    val source = state.liveQuery.connection_id
    val missing = sourceMemory.recentChannels(profile).filter { state.liveChannel(it) == null }.toSet()
    val searched = liveRecentSearched
    if (missing.isEmpty() || searched != null && searched.first == source && searched.second.containsAll(missing)) return
    if (liveRecentJob?.isActive == true && liveRecentWanted == source to missing) return
    liveRecentJob?.cancel()
    liveRecentWanted = source to missing
    val context = liveContext()
    val operation = generation
    val pageAfterLoaded = state.liveQuery.group_id == null && state.liveQuery.search == null
    val first = if (pageAfterLoaded) state.livePage?.next_cursor?.toLongOrNull() else 0L
    liveRecentJob = scope.launch {
        fun owns() = ownsLive(context, visible = false) && generation == operation && mutable.value.liveQuery.connection_id == source
        awaitPolicyWrites()
        val wanted = missing.toMutableSet()
        var offset = first
        while (wanted.isNotEmpty()) {
            val at = offset ?: break
            val query = LiveQuery(connection_id = source, offset = at)
            val page = try { context.device?.liveChannels(context.profile, query) ?: requireNotNull(context.remote).liveChannels(context.profile, query) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    if (failure is RemoteFailure && failure.sessionExpired && context.device == null && owns()) expireSession(context.remote, null)
                    return@launch
                }
            if (!owns()) return@launch
            val found = page.channels.filter { it.id in wanted && (source == null || it.connection_id == source) }
            wanted -= found.map { it.id }.toSet()
            if (found.isNotEmpty()) updateState { next -> next.copy(liveRecent = (found + next.liveRecent).distinctBy { it.id }) }
            offset = page.next_cursor?.toLongOrNull()?.takeIf { it > at }
        }
        liveRecentSearched = source to missing
    }
}

internal fun ApplicationController.resetLiveRecent() {
    liveRecentJob?.cancel(); liveRecentJob = null; liveRecentSearched = null; liveRecentWanted = null
}
