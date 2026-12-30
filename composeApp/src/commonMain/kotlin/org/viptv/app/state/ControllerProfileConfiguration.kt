package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.viptv.app.connection.RemoteFailure

internal suspend fun ApplicationController.profileConfigurationChanged(owner: AddonOperationOwner? = null) {
    mutable.value.selectedProfile?.let { startBrowsingConfiguration(it) }
    loadSourceIntegrations(owner)
    requestQuiet(QuietWork.Refresh)
    reloadLiveIfVisible()
}

internal suspend fun ApplicationController.reloadLiveIfVisible() {
    if (mutable.value.screen != Screen.Live) return
    val page = shownPage()
    try { loadLive(mutable.value.liveQuery.copy(offset = 0)) }
    catch (_: CancellationException) { currentCoroutineContext().ensureActive() }
    catch (error: Exception) {
        if (error is RemoteFailure && error.sessionExpired) throw error
        if (shownPage() == page) updateState { it.copy(error = failureMessage(error)) }
    }
}