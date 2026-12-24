package org.viptv.app.state

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun ApplicationController.backendOutcome(reachable: Boolean) {
    if (reachable) {
        val hadOutage = mutable.value.backendUnreachableSince != null
        downloadEngine?.serverReachable(true)
        backend.answered()
        updateConnectivity { if (hadOutage) it.copy(backendUnreachableSince = null, backendRetrySeconds = 0) else it }
        if (hadOutage && downloadEngine != null) scope.launch { syncOfflineProgress() }
        return
    }
    downloadEngine?.serverReachable(false)
    val started = backend.unreachable()
    updateConnectivity {
        it.copy(backendUnreachableSince = if (started) clockMillis() else it.backendUnreachableSince,
            backendRetrySeconds = backend.retrySeconds)
    }
    if (started) probeBackend()
}

internal fun ApplicationController.probeBackend() {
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