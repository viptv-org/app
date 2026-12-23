package org.viptv.app.state

import org.viptv.app.features.downloads.OFFLINE_ACTION_REASON
import org.viptv.engine.wire.Card

internal fun ApplicationController.playerServerUnreachable(state: ApplicationState = mutable.value): Boolean =
    serverOffline(state) || (!state.localMode && (state.backendUnreachableSince != null || state.offline))

internal fun ApplicationController.rejectOfflinePlayerAction(): Boolean {
    if (!playerServerUnreachable()) return false
    showNotice(OFFLINE_ACTION_REASON)
    return true
}

internal fun ApplicationController.nextEpisodePlayable(card: Card?): Boolean =
    card != null && (!playerServerUnreachable() || completedDownloadFor(card) != null)
