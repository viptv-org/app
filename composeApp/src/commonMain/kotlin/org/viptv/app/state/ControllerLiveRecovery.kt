package org.viptv.app.state

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.viptv.app.connection.NATIVE_TORRENT_FAILURE
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.engine.wire.SourceCandidate

internal val liveRecoveryDelaysMillis = listOf(3_000L, 5_000L, 8_000L, 15_000L, 30_000L)
internal const val LIVE_RECOVERY_HEALTHY_MILLIS = 30_000L

internal data class LiveRecovery(val sourceId: String, val attempts: Int, val healthySinceMillis: Long? = null)

internal fun ApplicationController.recoverLive(origin: PlaybackFailureOrigin, input: PlaybackInput?,
    operation: String? = null, status: Int? = null, detail: String? = null): Boolean {
    val state = mutable.value
    val source = state.playingSource ?: return false
    val recovering = liveRecovery?.takeIf { it.sourceId == source.id }
    val isLiveChannel = livePlaybackChannel != null && (input == null || input.live)
    val liveDirect = liveGatewayFallbackDue(source, input)
    if (liveDirect || nativeTorrentFallbackDue(input, operation)) {
        if (liveDirect) liveGatewayFallback.add(source.id)
        startDeadlineJob?.cancel(); startDeadlineJob = null
        cancelPlaybackStall()
        val record = playbackFailureRecord(origin, input, operation, status)
        reportPlaybackFailure(if (detail != null) record.copy(detail = detail) else record)
        openSource(source, forceGateway = true, pausedAfterOpen = state.paused, choice = SourceChoice.None)
        return true
    }
    // Automatic multi-source failover for multi-stream live channels: if the current stream fails
    // before presenting a first frame (or fails to open), immediately roll to the next untried backup stream.
    if (isLiveChannel && liveAutoFailover && !firstFrameSeen && state.sources.size > 1) {
        liveFailoverTried.add(source.id)
        val backup = state.sources.firstOrNull { it.id !in liveFailoverTried }
        if (backup != null) {
            startDeadlineJob?.cancel(); startDeadlineJob = null
            cancelPlaybackStall()
            reportPlaybackFailure(playbackFailureRecord(origin, input, operation, status))
            openSource(backup, forceGateway = false, pausedAfterOpen = state.paused, choice = SourceChoice.None)
            return true
        }
    }
    if (input == null && recovering == null) return false
    if (input != null && (!input.live || state.playback !== input)) return false
    if (recovering != null && liveRecoveryJob?.isActive == true) return true
    val attempts = recovering?.attempts ?: 0
    if (attempts >= liveRecoveryDelaysMillis.size) {
        liveRecovery = null
        if (isLiveChannel && state.sources.size > 1) {
            liveFailoverTried.add(source.id)
            val backup = state.sources.firstOrNull { it.id !in liveFailoverTried }
            if (backup != null) {
                startDeadlineJob?.cancel(); startDeadlineJob = null
                cancelPlaybackStall()
                reportPlaybackFailure(playbackFailureRecord(origin, input, operation, status))
                openSource(backup, forceGateway = false, pausedAfterOpen = state.paused, choice = SourceChoice.None)
                return true
            }
        }
        return false
    }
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
        openSource(source, forceGateway = source.id in liveGatewayFallback, pausedAfterOpen = now.paused)
    }
    return true
}

internal fun ApplicationController.nativeTorrentFallbackDue(input: PlaybackInput?, operation: String?): Boolean {
    if (firstFrameSeen) return false
    return input?.localTorrent ?: (operation == NATIVE_TORRENT_FAILURE)
}

internal fun ApplicationController.liveGatewayFallbackDue(source: SourceCandidate, input: PlaybackInput?): Boolean {
    if (livePlaybackChannel == null || input?.live == false || firstFrameSeen || source.id in liveGatewayFallback) return false
    val lease = remotePlayback ?: return connection?.directAdmissions?.get(source.id) == true
    return !lease.gateway && !lease.input.localTorrent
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
