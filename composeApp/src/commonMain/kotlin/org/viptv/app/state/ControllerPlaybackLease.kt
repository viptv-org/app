package org.viptv.app.state

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import org.viptv.app.connection.*
import org.viptv.app.player.PlaybackInput
import org.viptv.engine.wire.SourceCandidate

internal fun interface PlaybackLeaseOpener {
    suspend fun open(remote: RemoteConnection, source: SourceCandidate, profile: String, forceGateway: Boolean,
        positionMillis: Long?, stage: (String) -> Unit): RemotePlaybackLease

    suspend fun reopenNative(remote: RemoteConnection, source: SourceCandidate, profile: String, positionMillis: Long?,
        stage: (String) -> Unit): RemotePlaybackLease = throw NativeTorrentFailure(detail = "reopen:unsupported")
}

internal class ServerPlaybackLeases(private val capability: suspend () -> DeviceCapability) : PlaybackLeaseOpener {
    override suspend fun open(remote: RemoteConnection, source: SourceCandidate, profile: String, forceGateway: Boolean,
        positionMillis: Long?, stage: (String) -> Unit) =
        remote.openPlayback(source, profile, forceGateway = forceGateway, positionMillis = positionMillis, capability = capability, stage = stage)

    override suspend fun reopenNative(remote: RemoteConnection, source: SourceCandidate, profile: String, positionMillis: Long?,
        stage: (String) -> Unit) =
        remote.openPlayback(source, profile, positionMillis = positionMillis, capability = capability, nativeOnly = true, stage = stage)
}

private const val RENEW_RETRY_MILLIS = 40_000L
private const val REACQUIRE_RETRY_MILLIS = 60_000L
private const val FIRST_RETRY_MILLIS = 1_000L
private const val MAX_RETRY_MILLIS = 15_000L

internal fun ApplicationController.playbackInFront(front: Boolean) {
    inFront.value = front
    if (front) leaseWake.value++
}

// A sleeping device stops monotonic clocks, so elapsed time cannot tell whether the lease lapsed: keep the player paused until it is renewed or re-acquired.
internal fun ApplicationController.resumeAfterLease(input: PlaybackInput) {
    resumeAfterRenewal = input
    leaseWake.value++
}

internal fun ApplicationController.keepPlaybackLease(lease: RemotePlaybackLease, source: SourceCandidate, forceGateway: Boolean, input: PlaybackInput) {
    if (playbackPlatform == ClientPlatform.Web && lease.canConvertVideo && mutable.value.sourceTitle?.isLiveCard() == false)
        input.retryWithVideoConversion = { recoverBrowserVideo(lease, source, input) }
    playbackRenewal = scope.launch {
        val interval = lease.renewSeconds.coerceIn(1, 30) * 1000
        while (true) {
            val wake = leaseWake.value
            withTimeoutOrNull(interval) { leaseWake.first { it != wake } }
            awaitLeaseNeeded()
            if (remotePlayback !== lease) return@launch
            val failure = retryTransient(RENEW_RETRY_MILLIS) { lease.renew() }
            if (failure != null) {
                if (awaitsViewer(input) && failure.transientFailure()) continue
                reacquirePlayback(lease, source, forceGateway, input, failure)
                return@launch
            }
            if (resumeAfterRenewal === input) {
                resumeAfterRenewal = null
                if (mutable.value.playback === input) updateState { next -> next.copy(paused = false) }
            }
        }
    }
}

private suspend fun ApplicationController.awaitLeaseNeeded() {
    combine(inFront, mutable) { front, state -> front || !state.paused }.first { it }
}

private fun ApplicationController.awaitsViewer(input: PlaybackInput): Boolean = !input.live && declaredFailure?.input === input

private suspend fun retryTransient(budgetMillis: Long, block: suspend () -> Unit): Exception? {
    var wait = FIRST_RETRY_MILLIS
    var spent = 0L
    while (true) {
        val failure = try { block(); return null }
            catch (error: CancellationException) { if (error is TimeoutCancellationException) error else throw error }
            catch (error: Exception) { error }
        if (!failure.transientFailure() || spent + wait > budgetMillis) return failure
        delay(wait); spent += wait; wait = (wait * 2).coerceAtMost(MAX_RETRY_MILLIS)
    }
}

private suspend fun ApplicationController.reacquirePlayback(lease: RemotePlaybackLease, source: SourceCandidate, forceGateway: Boolean, input: PlaybackInput, lost: Exception) {
    while (true) {
        awaitLeaseNeeded()
        job?.join()
        if (remotePlayback !== lease || mutable.value.playback !== input) return
        if (!awaitsViewer(input)) break
        mutable.first { !awaitsViewer(input) }
    }
    val native = nativeTorrentRetry(input)
    val desktopLocal = desktopLocalPlayback(source)
    val position = if (input.live) null else placeToReopen() ?: input.titlePositionMillis
    val paused = mutable.value.paused && resumeAfterRenewal !== input
    resumeAfterRenewal = null
    if (!completionSeen) saveProgress(false)
    val resolveAgain = !input.live && (lost as? RemoteFailure)?.let { it.status == 404 && it.code == "playback_not_found" } == true
    presentedPlayback = null
    if (native != null) { nativeTorrentLost(source, native, paused, lost); return }
    val managed = if (lease.convertsVideo) videoConversion(lease) else null
    val tracks = if (managed != null) input.trackChoicesForRetry() else input.providerTrackToReopen()
    // Opening releases the old lease, which cancels this renewal.
    run {
        val failure = retryTransient(REACQUIRE_RETRY_MILLIS) {
            val candidate = if (input.live) freshLiveCandidate(source) ?: source else source
            openSourceNow(candidate, forceGateway, position, pausedAfterOpen = paused, resolveAgain = resolveAgain,
                trackRestore = tracks, managedReopen = managed, viewing = input.viewing)
        } ?: return@run
        currentCoroutineContext().ensureActive()
        if (failure is RemoteFailure && failure.status == 401) throw failure
        if (managed?.pendingEpisode != null && episodeRollback === managed.pendingEpisode && rollbackEpisodeSwitch(null)) return@run
        releaseRemotePlayback()
        if (desktopLocal) {
            failOpen(mutable.value.playingSource ?: source, failure, position, paused)
            return@run
        }
        val gone = failure is RemoteFailure && failure.status in listOf(404, 410)
        updateState { next -> next.copy(playback = null, screen = Screen.Sources, error =
            if (gone) "The server playback session ended and this source is no longer available. Choose the source again."
            else "The server playback session ended and could not be reopened. Check the connection and choose the source again.") }
    }
}

private fun ApplicationController.nativeTorrentLost(source: SourceCandidate, retry: NativeTorrentRetry, paused: Boolean, lost: Exception) = run {
    if (lost is RemoteFailure && lost.status == 401) throw lost
    releaseRemotePlayback()
    clearBestMatchSession()
    updateState { it.copy(playback = null, playbackSegments = PlaybackSegments(), presentation = null) }
    failOpen(mutable.value.playingSource ?: source, lost, retry.positionMillis, paused, nativeRetry = retry)
}

private suspend fun ApplicationController.freshLiveCandidate(source: SourceCandidate): SourceCandidate? {
    val profile = mutable.value.selectedProfile ?: return null
    val channel = livePlaybackChannel ?: return null
    val remote = connection ?: return null
    val fresh = liveSourcesOf(remote, null, profile, channel)
    if (desktopLocalPlayback(source)) return fresh.matchingSourceKey(source)
    return fresh.firstOrNull { it.id == source.id }
        ?: fresh.firstOrNull { it.provider_id == source.provider_id }
        ?: fresh.firstOrNull()
}
