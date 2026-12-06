package org.viptv.app.state

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact

internal val liveRecoveryDelaysMillis = listOf(3_000L, 5_000L, 8_000L, 15_000L, 30_000L)
internal const val LIVE_RECOVERY_HEALTHY_MILLIS = 30_000L

internal data class LiveRecovery(val sourceId: String, val attempts: Int, val healthySinceMillis: Long? = null)

internal fun ApplicationController.recoverLive(origin: PlaybackFailureOrigin, input: PlaybackInput?,
    operation: String? = null, status: Int? = null): Boolean {
    val state = mutable.value
    val source = state.playingSource ?: return false
    val recovering = liveRecovery?.takeIf { it.sourceId == source.id }
    if (input == null && recovering == null) return false
    if (input != null && (!input.live || state.playback !== input)) return false
    if (recovering != null && liveRecoveryJob?.isActive == true) return true
    val attempts = recovering?.attempts ?: 0
    if (attempts >= liveRecoveryDelaysMillis.size) { liveRecovery = null; return false }
    startDeadlineJob?.cancel(); startDeadlineJob = null
    cancelPlaybackStall()
    reportPlaybackFailure(playbackFailureRecord(origin, input, operation, status))
    liveRecovery = LiveRecovery(source.id, attempts + 1)
    liveRecoveryJob?.cancel()
    liveRecoveryJob = scope.launch {
        delay(liveRecoveryDelaysMillis[attempts])
        liveRecoveryJob = null
        val now = mutable.value
        if (now.playingSource?.id != source.id || now.playbackFailure != null) return@launch
        openSource(source, forceGateway = false, pausedAfterOpen = now.paused)
    }
    return true
}

internal fun ApplicationController.noteLiveRecoveryHealth(fact: PlayerFact) {
    val recovering = liveRecovery ?: return
    if (fact !is PlayerFact.Progress || liveRecoveryJob != null || !firstFrameSeen || mutable.value.playingSource?.id != recovering.sourceId) return
    val since = recovering.healthySinceMillis ?: return run { liveRecovery = recovering.copy(healthySinceMillis = clockMillis()) }
    if (clockMillis() - since >= LIVE_RECOVERY_HEALTHY_MILLIS) liveRecovery = null
}

internal fun ApplicationController.cancelLiveRecovery() {
    liveRecoveryJob?.cancel(); liveRecoveryJob = null
    liveRecovery = null
}
