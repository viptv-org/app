package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.viptv.app.downloads.DownloadNetwork

enum class OfflineCause { NoNetwork, ServerUnreachable }

internal const val OFFLINE_NO_NETWORK = "You're offline. Downloads still play."
internal const val OFFLINE_NO_SERVER = "Can't reach your server. Downloads still play."
internal const val OFFLINE_PAGE_NO_NETWORK = "You're offline"
internal const val OFFLINE_PAGE_NO_SERVER = "Can't reach your server"
internal const val OFFLINE_PAGE_MESSAGE = "This page needs your server. Your downloads still play."
internal const val OFFLINE_RETRY = "Retry"
internal const val OFFLINE_CHECKING = "Checking…"

fun offlineMessage(cause: OfflineCause): String = when (cause) {
    OfflineCause.NoNetwork -> OFFLINE_NO_NETWORK
    OfflineCause.ServerUnreachable -> OFFLINE_NO_SERVER
}

fun offlinePageTitle(cause: OfflineCause): String = when (cause) {
    OfflineCause.NoNetwork -> OFFLINE_PAGE_NO_NETWORK
    OfflineCause.ServerUnreachable -> OFFLINE_PAGE_NO_SERVER
}

fun offlinePageScreen(screen: Screen): Boolean = screen != Screen.Downloads && screen != Screen.Settings

val ApplicationState.offlinePage: Boolean get() = offlineSession && offlinePageScreen(screen)

internal fun ApplicationController.offlineCause(): OfflineCause =
    if (downloadEngine?.network?.value == DownloadNetwork.None) OfflineCause.NoNetwork else OfflineCause.ServerUnreachable

internal fun ApplicationController.withConnectivity(state: ApplicationState): ApplicationState =
    state.copy(offline = serverOffline(state), offlineCause = offlineCause())

internal fun ApplicationController.connectivityChanged(state: ApplicationState): Boolean =
    state.offline != serverOffline(state) || state.offlineCause != offlineCause()

fun ApplicationController.retryConnection() {
    if (mutable.value.offlineRetrying || !mutable.value.offline) return
    updateState { it.copy(offlineRetrying = true) }
    scope.launch {
        try {
            val remote = connection
            if (remote != null) remote.probeHealth(healthProbeTimeoutMillis)
            else if (offlineStart) {
                val probe = savedRemote()
                val answered = try { probe?.probeHealth(healthProbeTimeoutMillis) == true } finally { probe?.close() }
                if (answered) {
                    reconnectWake.trySend(Unit)
                    withTimeoutOrNull(healthProbeTimeoutMillis) { mutable.first { !it.offlineSession } }
                }
            }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { }
        finally { updateState { it.copy(offlineRetrying = false) } }
    }
}
