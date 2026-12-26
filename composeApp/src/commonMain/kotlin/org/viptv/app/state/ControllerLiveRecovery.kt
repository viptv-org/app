package org.viptv.app.state

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.viptv.app.connection.NATIVE_TORRENT_FAILURE
import org.viptv.app.connection.PlaybackRoute
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.isFinalRefusal
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.SourceCandidate

internal val liveRecoveryDelaysMillis = listOf(3_000L, 5_000L, 8_000L, 15_000L, 30_000L)
internal val LiveCardKinds = setOf("channel", "tv", "live")

internal fun Card.isLiveCard(): Boolean = identity.kind in LiveCardKinds

internal data class LiveRecovery(
    val sourceId: String,
    val attempts: Int,
    val failedInput: PlaybackInput? = null,
    val forceGateway: Boolean = false,
)

private fun unrecoverableAuthOrMissing(origin: PlaybackFailureOrigin, status: Int?): Boolean =
    origin == PlaybackFailureOrigin.OpenFailed && status in setOf(401, 403, 404, 410)

private fun permanentOpenFailure(origin: PlaybackFailureOrigin, status: Int?): Boolean =
    origin == PlaybackFailureOrigin.OpenFailed && status != null && isFinalRefusal(status)

private fun backupMayFollow(origin: PlaybackFailureOrigin, operation: String?, openedAgain: Boolean): Boolean =
    origin != PlaybackFailureOrigin.DeviceStall || openedAgain && operation !in playerHangOperations

internal fun ApplicationController.recoverLive(origin: PlaybackFailureOrigin, input: PlaybackInput?,
    operation: String? = null, status: Int? = null, detail: String? = null, forceGateway: Boolean = false): Boolean {
    val state = mutable.value
    val source = state.playingSource ?: return false
    val desktopLocal = desktopLocalPlayback(source)
    val recovering = liveRecovery?.takeIf { it.sourceId == source.id }
    val isLiveChannel = livePlaybackChannel != null && (input == null || input.live)
    val isLive = isLiveChannel || input?.live == true || recovering != null ||
        (input == null && state.sourceTitle?.isLiveCard() == true)
    if (unrecoverableAuthOrMissing(origin, status) ||
        desktopLocal && (origin == PlaybackFailureOrigin.Undecodable || permanentOpenFailure(origin, status))) {
        cancelLiveRecovery()
        return false
    }
    val backups = !desktopLocal && isLiveChannel && state.sources.size > 1 &&
        backupMayFollow(origin, operation, openedAgain = recovering != null || !firstFrameSeen && source.id in liveGatewayFallback)
    val backupNext = backups && origin == PlaybackFailureOrigin.DeviceStall && liveAutoFailover &&
        state.sources.any { it.id != source.id && it.id !in liveFailoverTried }
    val liveDirect = !desktopLocal && !backupNext && directLiveStartup(source, input)
    if (!desktopLocal && (liveDirect || nativeTorrentFallbackDue(input, operation))) {
        if (liveDirect) liveGatewayFallback.add(source.id)
        startDeadlineJob?.cancel(); startDeadlineJob = null
        cancelPlaybackStall()
        val record = playbackFailureRecord(origin, input, operation, status)
        reportPlaybackFailure(if (detail != null) record.copy(detail = detail) else record)
        gatewayFallbackCause = GatewayFallbackCause(source.id, origin.failure)
        openSource(source, forceGateway = true, pausedAfterOpen = state.paused, choice = SourceChoice.None)
        return true
    }
    if (backups && liveAutoFailover && !firstFrameSeen) {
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
    if (!isLive) return false
    if (permanentOpenFailure(origin, status)) {
        cancelLiveRecovery()
        return false
    }
    if (input != null && (!input.live || state.playback !== input)) return false
    if (recovering != null && liveRecoveryJob?.isActive == true) return true
    val attempts = recovering?.attempts ?: 0
    if (attempts >= liveRecoveryDelaysMillis.size) {
        cancelLiveRecovery()
        if (backups) {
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
    val useGateway = !desktopLocal && (forceGateway || source.id in liveGatewayFallback || recovering?.forceGateway == true)
    startDeadlineJob?.cancel(); startDeadlineJob = null
    cancelPlaybackStall()
    reportPlaybackFailure(playbackFailureRecord(origin, input, operation, status))
    liveRecovery = LiveRecovery(source.id, attempts + 1, failedInput = input ?: recovering?.failedInput, forceGateway = useGateway)
    val screen = if (state.inPlayerSettings()) Screen.Settings else Screen.Player
    updateState { next ->
        next.copy(screen = screen, liveReconnecting = true, playbackFailure = null, openFailure = null)
    }
    liveRecoveryJob?.cancel()
    liveRecoveryJob = scope.launch {
        delay(liveRecoveryDelaysMillis[attempts])
        liveRecoveryJob = null
        val now = mutable.value
        if (now.playingSource?.id != source.id || now.playbackFailure != null || liveRecovery?.sourceId != source.id) return@launch
        openSource(source, forceGateway = useGateway, pausedAfterOpen = now.paused)
    }
    return true
}

internal class GatewayFallbackCause(val sourceId: String, val failure: PlaybackFailure)

internal const val GATEWAY_REQUIRED = "gateway_required"

internal fun ApplicationController.failBehindMissingGateway(source: SourceCandidate, error: Exception): Boolean {
    val cause = gatewayFallbackCause?.takeIf { it.sourceId == source.id } ?: return false
    if ((error as? RemoteFailure)?.code != GATEWAY_REQUIRED) return false
    if (mutable.value.bestMatch?.playingId == source.id && !firstFrameSeen) return false
    gatewayFallbackCause = null
    liveGatewayFallback.remove(source.id)
    cancelLiveRecovery()
    sourceChoice = SourceChoice.None
    updateState { it.copy(playbackFailure = cause.failure, openFailure = null, openingSource = null, pendingAction = null,
        failedOpens = (it.failedOpens + source.id).distinct()) }
    return true
}

internal fun ApplicationController.nativeTorrentFallbackDue(input: PlaybackInput?, operation: String?): Boolean {
    if (firstFrameSeen) return false
    return input?.localTorrent ?: (operation == NATIVE_TORRENT_FAILURE)
}

internal fun ApplicationController.directLiveStartup(source: SourceCandidate, input: PlaybackInput?): Boolean {
    if (livePlaybackChannel == null || input?.live == false || firstFrameSeen || source.id in liveGatewayFallback) return false
    val lease = remotePlayback ?: return connection?.playbackRoute(source.id)?.let { it != PlaybackRoute.Gateway } == true
    return !lease.gateway && !lease.input.localTorrent
}

internal fun ApplicationController.noteLiveRecoveryHealth(fact: PlayerFact) {
    val recovering = liveRecovery ?: return
    val current = mutable.value.playback ?: return
    if (fact !is PlayerFact.Presentation || liveRecoveryJob != null || !firstFrameSeen ||
        current === recovering.failedInput || mutable.value.playingSource?.id != recovering.sourceId) return
    liveRecovery = null
    if (mutable.value.liveReconnecting) updateState { it.copy(liveReconnecting = false) }
}

internal fun ApplicationController.cancelLiveRecovery() {
    liveRecoveryJob?.cancel(); liveRecoveryJob = null
    liveRecovery = null
    if (mutable.value.liveReconnecting) updateState { it.copy(liveReconnecting = false) }
}
