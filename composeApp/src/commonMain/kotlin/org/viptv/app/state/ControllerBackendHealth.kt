package org.viptv.app.state

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun ApplicationController.backendOutcome(reachable: Boolean) {
    if (reachable) {
        val wasOffline = serverOffline() || mutable.value.backendUnreachableSince != null
        downloadEngine?.serverReachable(true)
        backend.answered()
        if (mutable.value.backendUnreachableSince != null) {
            updateState { it.copy(backendUnreachableSince = null, backendRetrySeconds = 0) }
            if (downloadEngine != null) scope.launch { syncOfflineProgress() }
        }
        if (wasOffline && !serverOffline()) resumePlayingDetail()
        return
    }
    downloadEngine?.serverReachable(false)
    val started = backend.unreachable()
    updateState {
        it.copy(backendUnreachableSince = if (started) clockMillis() else it.backendUnreachableSince,
            backendRetrySeconds = backend.retrySeconds)
    }
    if (started) probeBackend()
}

private fun ApplicationController.probeBackend() {
    if (downloadEngine == null) return
    val remote = connection ?: return
    if (healthProbe?.isActive == true) return
    healthProbe = scope.launch {
        while (connection === remote && mutable.value.backendUnreachableSince != null) {
            delay(backend.retrySeconds * 1_000L)
            if (connection !== remote || mutable.value.backendUnreachableSince == null) return@launch
            remote.probeHealth(healthProbeTimeoutMillis)
        }
    }
}

internal val ApplicationState.backendBannerShown: Boolean
    get() = backendUnreachableSince != null && !localMode