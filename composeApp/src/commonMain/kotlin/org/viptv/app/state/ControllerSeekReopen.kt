package org.viptv.app.state

import kotlinx.coroutines.*
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.RemotePlaybackLease
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlaybackTrackRestore
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.Viewing
import org.viptv.app.player.durationOr
import org.viptv.engine.wire.SourceCandidate

private const val reopenBeforeEndMillis = 1_000L

private val capacityCodes = setOf("gateway_capacity", "playback_capacity", "viewer_capacity")

internal val Exception.capacityFull: Boolean get() = this is RemoteFailure && code in capacityCodes

internal class ManagedSeekReopen(var origin: RemotePlaybackLease?)

internal fun ApplicationController.seekByReopening(source: SourceCandidate, profile: String, viewing: Viewing): (Long) -> Unit {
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
            val last = lastReopenMillis(current.playback)
            // The gateway refuses every place past the length it lists, so from there playback just goes on.
            if (last != null && target > last && (lastProgress?.positionMillis ?: 0) >= last) return@launch
            val position = target.coerceIn(0, last ?: Long.MAX_VALUE)
            val choices = current.playback?.let { it.subtitleChoicesForSeek() } ?: restore.takeIf { current.playback == null }
            val activeOrigin = if (current.playback == null) origin else remotePlayback?.takeIf { it.input.id == current.playback.id }
            saveProgress(false)
            openSource(source, forceGateway = true, positionMillis = position, pausedAfterOpen = current.paused,
                retryFullCapacity = true, trackRestore = choices, seekOrigin = activeOrigin, viewing = current.playback?.viewing ?: viewing)
            seekReopenOpen = job
        }
    }
}

private fun ApplicationController.lastReopenMillis(input: PlaybackInput?): Long? =
    (input?.durationMillis?.takeIf { it > 0 } ?: lastProgress?.durationOr(null, input))?.let { (it - reopenBeforeEndMillis).coerceAtLeast(0) }

// The gateway drops the parts it has served, so its playlist no longer starts where the film was opened.
internal fun ApplicationController.gatewayFilmReopen(input: PlaybackInput, paused: Boolean? = null): (() -> Unit)? {
    val source = mutable.value.playingSource?.takeIf { input.remoteSeek != null && !input.live } ?: return null
    val place = (placeToReopen() ?: input.titlePositionMillis).coerceIn(0, lastReopenMillis(input) ?: Long.MAX_VALUE)
    val choices = input.subtitleChoicesForSeek()
    val origin = remotePlayback?.takeIf { it.input.id == input.id }
    return {
        input.revokeTiming()
        castBypass = true
        openSource(source, forceGateway = true, positionMillis = place, pausedAfterOpen = paused ?: mutable.value.paused,
            retryFullCapacity = true, trackRestore = choices, seekOrigin = origin, viewing = input.viewing)
    }
}

private fun ApplicationController.liveReopen(paused: Boolean): (() -> Unit)? = mutable.value.playingSource?.let { source ->
    { openSource(source, forceGateway = source.id in liveGatewayFallback, pausedAfterOpen = paused) }
}

internal fun ApplicationController.restartInNewSession(input: PlaybackInput, paused: Boolean) {
    val state = mutable.value
    if (state.playback !== input || state.playbackFailure != null || input.live && liveRecoveryJob?.isActive == true) return
    seekReopenSettle?.let { skip ->
        scope.launch { skip.join(); restartInNewSession(input, paused) }
        return
    }
    if (opening?.replaces === input && job?.isActive == true) return
    val stays = paused && pausedByViewer()
    val reopen = (if (input.live) liveReopen(stays) else gatewayFilmReopen(input, stays)) ?: return observePlayback(PlayerFact.Stuck)
    saveProgress(false)
    reopen()
    seekReopenOpen = job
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
