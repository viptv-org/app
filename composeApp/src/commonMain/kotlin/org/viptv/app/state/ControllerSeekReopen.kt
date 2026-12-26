package org.viptv.app.state

import kotlinx.coroutines.*
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.player.durationOr
import org.viptv.engine.wire.SourceCandidate

private const val reopenBeforeEndMillis = 1_000L

private val capacityCodes = setOf("gateway_capacity", "playback_capacity", "viewer_capacity")

internal val Exception.capacityFull: Boolean get() = this is RemoteFailure && code in capacityCodes

internal fun ApplicationController.seekByReopening(source: SourceCandidate, profile: String): (Long) -> Unit = { target ->
    if (mutable.value.playingSource?.id == source.id && mutable.value.selectedProfile == profile) {
        cancelSeekReopen()
        seekReopenSettle = scope.launch {
            delay(seekReopenSettleMillis)
            seekReopenSettle = null
            if (mutable.value.playingSource?.id != source.id || mutable.value.selectedProfile != profile) return@launch
            val listed = mutable.value.playback?.durationMillis
            val length = lastProgress.let { if (it == null) listed else it.durationOr(listed) }?.takeIf { it > 0 }
            val position = length?.let { target.coerceIn(0, (it - reopenBeforeEndMillis).coerceAtLeast(0)) } ?: target
            saveProgress(false)
            openSource(source, forceGateway = true, positionMillis = position, pausedAfterOpen = mutable.value.paused, retryFullCapacity = true)
            seekReopenOpen = job
        }
    }
}

internal fun ApplicationController.cancelSeekReopen() {
    seekReopenSettle?.cancel(); seekReopenSettle = null
    seekReopenOpen?.let { open -> if (open === job) open.cancel() }
    seekReopenOpen = null
}

internal suspend fun ApplicationController.retryingFullCapacity(open: suspend () -> Unit) {
    for (wait in seekCapacityRetryDelays) {
        try { return open() }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) { if (!error.capacityFull) throw error }
        delay(wait)
    }
    open()
}
