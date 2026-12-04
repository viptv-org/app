package org.viptv.app.state

import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.app.features.player.endCreditsStart
import org.viptv.app.player.PlaybackInput
import org.viptv.engine.wire.Card
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.seconds

internal fun ApplicationController.releaseRemotePlayback(): Job? {
    endDownloadPlayback(mutable.value.playback)
    cancelNextEpisode()
    cancelPlaybackSeason()
    cancelPlaybackStall()
    sourceChoice = SourceChoice.None
    backgroundPlayback = null
    resumeAfterRenewal = null
    val trackingStop = if (firstFrameSeen) tracking?.transition(PlaybackEvent.Stop, lastProgress, ended = completionSeen) else null
    tracking = null
    val acknowledgment = frameAcknowledgment
    acknowledgment?.cancel(); frameAcknowledgment = null
    subtitleDiscovery?.cancel(); subtitleDiscovery = null
    playbackRenewal?.cancel(); playbackRenewal = null
    val lease = remotePlayback ?: return null
    remotePlayback = null
    return scope.launch(start = CoroutineStart.UNDISPATCHED) { withContext(NonCancellable) { withTimeoutOrNull(5_000) { try { trackingStop?.join(); acknowledgment?.join(); lease.close() } catch (_: Exception) { } } } }
}

internal fun ApplicationController.releasePlaybackSession(): Job? {
    presentedPlayback = null
    val releasingPrepared = cancelNextEpisodePreparation()
    val releasingPlayback = releaseRemotePlayback()
    return when {
        releasingPrepared == null -> releasingPlayback
        releasingPlayback == null -> releasingPrepared
        else -> scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) { releasingPrepared.join(); releasingPlayback.join() }
        }
    }
}

// Detach the outgoing playback without releasing it server-side: promotion's replaces does that in one step with the start.
internal fun ApplicationController.detachRemotePlaybackForPromotion(): Pair<RemotePlaybackLease?, Job?> {
    cancelNextEpisode()
    cancelPlaybackSeason()
    sourceChoice = SourceChoice.None
    backgroundPlayback = null
    resumeAfterRenewal = null
    val trackingStop = if (firstFrameSeen) tracking?.transition(PlaybackEvent.Stop, lastProgress, ended = completionSeen) else null
    tracking = null
    val acknowledgment = frameAcknowledgment
    acknowledgment?.cancel(); frameAcknowledgment = null
    subtitleDiscovery?.cancel(); subtitleDiscovery = null
    playbackRenewal?.cancel(); playbackRenewal = null
    val lease = remotePlayback ?: return null to null
    remotePlayback = null
    return lease to scope.launch(start = CoroutineStart.UNDISPATCHED) { withContext(NonCancellable) { withTimeoutOrNull(5_000) { try { trackingStop?.join(); acknowledgment?.join() } catch (_: Exception) { } } } }
}

internal suspend fun ApplicationController.closePlaybackQuietly(lease: RemotePlaybackLease?) {
    if (lease == null) return
    withContext(NonCancellable) { withTimeoutOrNull(5_000) { try { lease.close() } catch (_: Exception) { } } }
}

internal suspend fun ApplicationController.closeForExit(timeoutMillis: Long, onExit: () -> Unit) {
    withTimeoutOrNull(timeoutMillis) {
        saveLeavingProgress()?.join()
        releasePlaybackSession()?.join()
    }
    onExit()
}

internal const val LEAVE_WATCHED_FRACTION = 0.9

internal fun ApplicationController.saveLeavingProgress(acceptedNext: Boolean = false): Job? {
    if (completionSeen) return progressJob
    val watched = acceptedNext || leavingInEndCredits()
    if (watched && mutable.value.playback?.live == false) completionSeen = true
    return saveProgress(watched, final = true)
}

internal fun ApplicationController.leavingInEndCredits(): Boolean {
    val snapshot = lastProgress ?: return false
    val duration = snapshot.durationMillis?.takeIf { it > 0 } ?: return false
    val creditsStart = mutable.value.currentPlayback().segments.endCreditsStart(credits = true, durationMillis = duration)
    return snapshot.positionMillis >= (creditsStart ?: (duration * LEAVE_WATCHED_FRACTION).toLong())
}

internal data class ProgressWrite(val sequence: Long, val input: PlaybackInput, val card: Card, val positionMillis: Long, val durationMillis: Long?,
    val completed: Boolean, val remote: RemoteConnection?, val store: LocalConnection?, val atMillis: Long)

internal fun ApplicationController.progressEventAtMillis(): Long = progressObservedAtMillis.takeIf { it > 0 } ?: clockMillis()

internal val PROGRESS_SAVE_INTERVAL = 15.seconds

internal data class SentProgress(val profileId: String?, val title: String, val positionMillis: Long)

private fun sentProgress(input: PlaybackInput, card: Card?, positionMillis: Long): SentProgress? =
    card?.let { SentProgress(input.profileId, cardLookupKey(it), positionMillis) }

internal fun ApplicationController.saveProgress(completed: Boolean, final: Boolean = false): Job? {
    val input=mutable.value.playback ?: return null
    if (input.live) return null
    val observed = lastProgress ?: return null
    val unchanged = sentProgress(input, mutable.value.sourceTitle, observed.positionMillis)
    if (!completed && unchanged != null && unchanged == progressWritten) return null
    if (input.downloadId() != null && !downloadsOnline()) return saveDownloadProgress(input, completed)?.also { progressWritten = unchanged }
    val sourceTitle=mutable.value.sourceTitle ?: return null
    val parent = mutable.value.detail?.item?.takeIf {
        it.identity.id == sourceTitle.parent_identity?.id && it.identity.kind == sourceTitle.parent_identity?.kind && it.metadata_origin == sourceTitle.metadata_origin
    }
    val title = if (parent != null) sourceTitle.copy(title = parent.title) else sourceTitle
    val snapshot=lastProgress ?: return null
    val store=local
    val remote=connection
    if(store==null && remote==null)return null
    val position=if(completed && snapshot.durationMillis!=null) snapshot.durationMillis else snapshot.positionMillis
    if(position<=0)return null
    val write=ProgressWrite(++progressSequence, input, title, position, snapshot.durationMillis, completed, remote, store, progressEventAtMillis())
    noteStreamedProgress(input, sourceTitle, position, snapshot.durationMillis, completed)
    progressSavedAt=freshness.time.markNow()
    return scope.launch(start = if (final) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT) {
        withContext(if (final) NonCancellable else currentCoroutineContext()) { settleProgress(write) }
    }.also { progressJob=it }
}

private suspend fun ApplicationController.settleProgress(write: ProgressWrite) {
    val failure = writeProgress(write)
    if (failure != null && failure.transientFailure()) {
        if ((pendingProgress?.sequence ?: 0) <= write.sequence) pendingProgress = write
        retryProgress()
    } else clearPendingProgress(write.sequence)
}

private suspend fun ApplicationController.writeProgress(write: ProgressWrite): Exception? {
    if (connection !== write.remote || local !== write.store) return null
    return try {
        withTimeout(5_000) { progressGate.withLock {
            val store = write.store
            if (store != null) store.recordProgress(write.input, write.card, write.positionMillis, write.durationMillis)
            else requireNotNull(write.remote).recordProgress(write.input, write.card, write.positionMillis, write.durationMillis, ended = write.completed, eventAtMillis = write.atMillis)
            write.input.profileId?.let { profile -> downloadEngine?.supersedeProgress(profile, write.card.identity, write.atMillis) }
        } }
        progressWritten = sentProgress(write.input, write.card, write.positionMillis)
        null
    }
    catch (error: CancellationException) { if (error is TimeoutCancellationException) error else throw error }
    catch (error: Exception) { error }
}

private fun ApplicationController.latestPosition(write: ProgressWrite): ProgressWrite {
    if (mutable.value.playback !== write.input) return write
    val snapshot = lastProgress ?: return write
    val position = if (write.completed && snapshot.durationMillis != null) snapshot.durationMillis else snapshot.positionMillis
    return if (position <= 0) write else write.copy(positionMillis = position, durationMillis = snapshot.durationMillis ?: write.durationMillis, atMillis = progressEventAtMillis())
}

private fun ApplicationController.clearPendingProgress(through: Long) {
    if ((pendingProgress?.sequence ?: 0) <= through) pendingProgress = null
}

private fun ApplicationController.retryProgress() {
    if (progressRetryJob?.isActive == true) return
    progressRetryJob = scope.launch {
        var attempts = 0
        var sequence = pendingProgress?.sequence ?: return@launch
        while (true) {
            delay(progressRetryDelays[attempts])
            val write = pendingProgress ?: return@launch
            if (write.sequence != sequence) { sequence = write.sequence; attempts = 0 } else attempts++
            val failure = writeProgress(latestPosition(write))
            if (failure != null && failure.transientFailure() && attempts < progressRetryDelays.size) continue
            clearPendingProgress(write.sequence)
            val next = pendingProgress ?: return@launch
            sequence = next.sequence
            attempts = 0
        }
    }.also { job -> job.invokeOnCompletion { cause -> if (cause == null && pendingProgress != null) retryProgress() } }
}
