package org.viptv.app.state

import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.features.downloads.OFFLINE_ACTION_REASON
import org.viptv.engine.wire.Card

internal fun ApplicationController.playerServerUnreachable(state: ApplicationState = mutable.value): Boolean =
    if (local != null && connection == null) !catalogOnline()
    else serverOffline(state) || (!state.localMode && (state.backendUnreachableSince != null || state.offline))

internal fun ApplicationController.deviceOffline(): Boolean =
    if (local != null && connection == null) !catalogOnline()
    else downloadEngine?.let { it.network.value == DownloadNetwork.None && !it.serverAnswered.value } == true

internal fun ApplicationController.workingPlaybackProtected(state: ApplicationState = mutable.value): Boolean =
    state.playback != null && state.playbackFailure == null && refusedPlayback() == null

internal fun ApplicationController.rejectOfflinePlayerAction(): Boolean {
    val state = mutable.value
    val protected = workingPlaybackProtected(state)
    val unreachable = playerServerUnreachable(state)
    if (!deviceOffline() && !(unreachable && protected)) return false
    showNotice(OFFLINE_ACTION_REASON)
    if (unreachable && protected) retryConnection()
    return true
}

internal fun ApplicationController.nextEpisodePlayable(card: Card?): Boolean {
    if (card == null) return false
    if (completedDownloadFor(card) != null) return true
    if (deviceOffline()) return false
    return !playerServerUnreachable() || !workingPlaybackProtected()
}
