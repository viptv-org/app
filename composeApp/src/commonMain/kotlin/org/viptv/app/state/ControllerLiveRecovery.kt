package org.viptv.app.state

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.viptv.app.connection.ClientPlatform
import org.viptv.app.connection.GATEWAY_REQUIRED
import org.viptv.app.connection.PlaybackRoute
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.isFinalRefusal
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.player.LastLivePicture
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.SOURCE_CUT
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
    operation: String? = null, status: Int? = null, detail: String? = null, forceGateway: Boolean = false, requestedMillis: Long? = null): Boolean {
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
    val leftover = input?.failureDetail?.code == LIVE_LEFTOVER
    val away = isLive && viewerIsAway(input)
    val web = playbackPlatform == ClientPlatform.Web
    if (!away && !leftover && web && directLiveStartup(source, input)) {
        liveGatewayFallback.add(source.id)
        startDeadlineJob?.cancel(); startDeadlineJob = null
        cancelPlaybackStall()
        val record = playbackFailureRecord(origin, input, operation, status)
        reportPlaybackFailure(if (detail != null) record.copy(detail = detail) else record)
        gatewayFallbackCause = GatewayFallbackCause(source.id, origin.failure)
        openSource(source, forceGateway = true, positionMillis = requestedMillis ?: input?.chosenPositionMillis, pausedAfterOpen = state.paused,
            choice = SourceChoice.None)
        return true
    }
    val backups = !desktopLocal && isLiveChannel && state.sources.size > 1 &&
        backupMayFollow(origin, operation, openedAgain = recovering != null || !firstFrameSeen && source.id in liveGatewayFallback)
    if (!away && backups && liveAutoFailover && !firstFrameSeen) {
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
    val playedOn = liveStream?.takeIf { it.sourceId == source.id }?.playedOn == true && input?.failureDetail?.code == SOURCE_CUT
    val attempts = recovering?.attempts?.takeUnless { playedOn } ?: 0
    if (!away && attempts >= liveRecoveryDelaysMillis.size) {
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
    val useGateway = web && (forceGateway || source.id in liveGatewayFallback || recovering?.forceGateway == true)
    startDeadlineJob?.cancel(); startDeadlineJob = null
    cancelPlaybackStall()
    reportPlaybackFailure(playbackFailureRecord(origin, input, operation, status))
    liveRecovery = LiveRecovery(source.id, if (playedOn) 0 else minOf(attempts + 1, liveRecoveryDelaysMillis.size), failedInput = input ?: recovering?.failedInput, forceGateway = useGateway)
    val screen = if (state.inPlayerSettings()) Screen.Settings else Screen.Player
    updateState { next ->
        next.copy(screen = screen, liveReconnecting = !away || next.liveReconnecting, playbackFailure = null, openFailure = null,
            playback = next.playback.takeUnless { leftover })
    }
    val waiting = mutable.value.playback
    liveRecoveryJob?.cancel()
    liveRecoveryJob = scope.launch {
        if (!away && !playedOn) delay(liveRecoveryDelaysMillis[attempts])
        if (waiting != null && mutable.value.paused) updateState { it.copy(liveReconnecting = false) }
        awaitViewer(waiting)
        liveRecoveryJob = null
        val now = mutable.value
        if (now.playback !== waiting) return@launch cancelLiveRecovery()
        if (now.playingSource?.id != source.id || now.playbackFailure != null || liveRecovery?.sourceId != source.id) return@launch
        if (!now.liveReconnecting) updateState { it.copy(liveReconnecting = true) }
        openSource(source, forceGateway = useGateway)
    }
    return true
}

internal class GatewayFallbackCause(val sourceId: String, val failure: PlaybackFailure)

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

internal fun ApplicationController.directLiveStartup(source: SourceCandidate, input: PlaybackInput?): Boolean {
    if (livePlaybackChannel == null || input?.live == false || firstFrameSeen || source.id in liveGatewayFallback) return false
    val lease = remotePlayback ?: return connection?.playbackRoute(source.id)?.let { it != PlaybackRoute.Gateway } == true
    return !lease.gateway && !lease.input.localTorrent
}

internal fun ApplicationController.noteLiveRecoveryHealth(fact: PlayerFact) {
    val current = mutable.value.playback?.takeIf { it.live } ?: return
    if (liveRecoveryJob != null || !firstFrameSeen || current === liveRecovery?.failedInput) return
    if (fact is PlayerFact.Presentation && mutable.value.liveReconnecting) updateState { it.copy(liveReconnecting = false) }
    val steady = liveSteady?.takeIf { it.input === current } ?: SteadyPlay(current).also { liveSteady = it }
    if (!steady.observe(fact, clockMillis())) return
    liveRecovery = null
    liveFailoverTried.clear()
}

internal fun ApplicationController.lastLivePictureOf(source: String): LastLivePicture =
    if (liveRecovery?.sourceId == source) lastLivePicture else LastLivePicture().also { lastLivePicture = it }

internal fun ApplicationController.cancelLiveRecovery() {
    liveRecoveryJob?.cancel(); liveRecoveryJob = null
    liveRecovery = null
    liveStream = null
    if (mutable.value.liveReconnecting) updateState { it.copy(liveReconnecting = false) }
}
