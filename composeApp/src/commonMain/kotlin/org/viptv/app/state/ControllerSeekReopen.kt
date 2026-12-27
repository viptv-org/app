package org.viptv.app.state

import kotlinx.coroutines.*
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.RemotePlaybackLease
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlaybackTrackRestore
import org.viptv.app.player.believedMillis
import org.viptv.app.player.durationOr
import org.viptv.engine.wire.SourceCandidate

private const val reopenBeforeEndMillis = 1_000L

private val capacityCodes = setOf("gateway_capacity", "playback_capacity", "viewer_capacity")

internal val Exception.capacityFull: Boolean get() = this is RemoteFailure && code in capacityCodes

internal class ManagedSeekReopen(var origin: RemotePlaybackLease?)

internal fun ApplicationController.seekByReopening(source: SourceCandidate, profile: String): (Long) -> Unit {
    var restore: PlaybackTrackRestore? = null
    var origin: RemotePlaybackLease? = null
    return seek@{ target ->
        val state = mutable.value
        if (state.playingSource?.id != source.id || state.selectedProfile != profile) return@seek
        state.playback?.let { input ->
            restore = input.subtitleChoicesForSeek()
            origin = remotePlayback?.takeIf { it.input.id == input.id }
        }
        cancelSeekReopen()
        seekReopenSettle = scope.launch {
            delay(seekReopenSettleMillis)
            seekReopenSettle = null
            val current = mutable.value
            if (current.playingSource?.id != source.id || current.selectedProfile != profile) return@launch
            val listed = current.playback?.believedMillis
            val length = lastProgress.let { if (it == null) listed else it.durationOr(listed, current.playback) }?.takeIf { it > 0 }
            val place = lastProgress?.positionMillis ?: 0
            val position = length?.let { target.coerceIn(0, if (place > it) place else (it - reopenBeforeEndMillis).coerceAtLeast(0)) } ?: target
            val choices = current.playback?.let { it.subtitleChoicesForSeek() } ?: restore.takeIf { current.playback == null }
            val activeOrigin = if (current.playback == null) origin else remotePlayback?.takeIf { it.input.id == current.playback.id }
            saveProgress(false)
            openSource(source, forceGateway = true, positionMillis = position, pausedAfterOpen = current.paused,
                retryFullCapacity = true, trackRestore = choices, seekOrigin = activeOrigin)
            seekReopenOpen = job
        }
    }
}

private fun PlaybackInput.subtitleChoicesForSeek(): PlaybackTrackRestore? =
    trackChoicesForReopen().takeIf { it.provider != null || it.embedded != null || it.subtitle?.fromProvider == true }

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
