package org.viptv.app.state

import kotlinx.coroutines.*
import org.viptv.app.components.WATCHED_BADGE
import org.viptv.app.components.caption
import org.viptv.app.components.isWatched
import org.viptv.app.connection.*
import org.viptv.app.downloads.OfflineProgress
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
    return playbackProgressState(snapshot.positionMillis, duration, creditsStartMillis = creditsStart) is PlaybackProgressState.Finished
}

internal data class ProgressWrite(val sequence: Long, val input: PlaybackInput, val card: Card, val positionMillis: Long, val durationMillis: Long?,
    val completed: Boolean, val remote: RemoteConnection?, val store: LocalConnection?, val atMillis: Long, val observedMillis: Long)

internal fun ApplicationController.progressEventAtMillis(): Long = progressObservedAtMillis.takeIf { it > 0 } ?: clockMillis()

internal val PROGRESS_SAVE_INTERVAL = 15.seconds

internal data class SentProgress(val profileId: String?, val title: String, val positionMillis: Long, val finished: Boolean)

private fun sentProgress(input: PlaybackInput, card: Card?, positionMillis: Long, finished: Boolean): SentProgress? =
    card?.let { SentProgress(input.profileId, cardLookupKey(it), positionMillis, finished) }

internal fun ApplicationController.saveProgress(completed: Boolean, final: Boolean = false): Job? {
    val input=mutable.value.playback ?: return null
    if (input.live || input.playsAnotherTitle(mutable.value.sourceTitle)) return null
    val observed = lastProgress ?: return null
    val finished = completed || leavingInEndCredits()
    val duration = observed.durationMillis?.takeIf { it > 0 } ?: input.durationMillis?.takeIf { it > 0 }
    val unchanged = sentProgress(input, mutable.value.sourceTitle, observed.positionMillis, finished)
    if (!completed && unchanged != null && unchanged == progressWritten) return null
    if (input.downloadId() != null && !downloadsOnline()) {
        val position = if (completed && duration != null) duration else observed.positionMillis
        mutable.value.sourceTitle?.let { if (position > 0) reflectSavedProgress(it, position, duration, completed) }
        return saveDownloadProgress(input, finished)?.also { progressWritten = unchanged }
    }
    val sourceTitle=mutable.value.sourceTitle ?: return null
    val parent = mutable.value.detail?.item?.takeIf {
        it.identity.id == sourceTitle.parent_identity?.id && it.identity.kind == sourceTitle.parent_identity?.kind && it.metadata_origin == sourceTitle.metadata_origin
    }
    val title = if (parent != null) sourceTitle.copy(title = parent.title) else sourceTitle
    val snapshot=lastProgress ?: return null
    val store=local
    val remote=connection
    if(store==null && remote==null)return null
    val position=if(finished && snapshot.durationMillis!=null) snapshot.durationMillis else snapshot.positionMillis
    if(position<=0)return null
    val write=ProgressWrite(++progressSequence, input, title, position, snapshot.durationMillis, finished, remote, store, progressEventAtMillis(), snapshot.positionMillis)
    if (store == null) keepFinishUntilSent(write)
    noteStreamedProgress(input, sourceTitle, position, snapshot.durationMillis, finished)
    reflectSavedProgress(sourceTitle, if (completed) position else observed.positionMillis, duration, completed)
    progressSavedAt=freshness.time.markNow()
    return scope.launch(start = if (final) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT) {
        withContext(if (final) NonCancellable else currentCoroutineContext()) { settleProgress(write) }
    }.also { progressJob=it }
}

private fun ApplicationController.keepFinishUntilSent(write: ProgressWrite) {
    val profile = write.input.profileId ?: return
    if (!write.completed && unsentFinishes(profile).none { it.card.identity == write.card.identity }) return
    downloadEngine?.queueProgress(OfflineProgress(profile, write.card, write.positionMillis, write.durationMillis, ended = write.completed, atMillis = write.atMillis))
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
    val sending = sentProgress(write.input, write.card, write.observedMillis, write.completed)
    return try {
        withTimeout(5_000) { progressGate.withLock {
            val store = write.store
            if (write.completed && progressWritten == sending) Unit
            else if (store != null) store.recordProgress(write.input, write.card, write.positionMillis, write.durationMillis)
            else requireNotNull(write.remote).recordProgress(write.input, write.card, write.positionMillis, write.durationMillis, ended = write.completed, eventAtMillis = write.atMillis)
            progressWritten = sending
            write.input.profileId?.let { profile -> downloadEngine?.supersedeProgress(profile, write.card.identity, write.atMillis) }
        } }
        null
    }
    catch (error: CancellationException) { if (error is TimeoutCancellationException) error else throw error }
    catch (error: Exception) { error }
}

private fun ApplicationController.reflectSavedProgress(card: Card, positionMillis: Long, durationMillis: Long?, completed: Boolean) {
    val state = playbackProgressState(positionMillis, durationMillis, ended = completed)
    val finished = state is PlaybackProgressState.Finished
    val progress = (state as? PlaybackProgressState.Resume)?.progress
    if (!finished && progress == null && durationMillis?.takeIf { it > 0 } == null) return
    updateState { current -> current.withReflectedProgress(card, progress, finished = finished) }
}

private fun sameContinuingCard(existing: Card, played: Card): Boolean =
    if (played.identity.episode == null && played.identity.kind != "series")
        continuesMovieCard(played, existing)
    else sameLookupIdentity(existing.identity, played.identity)

private fun Card.withReflectedWatchState(progress: Double?, finished: Boolean): Card {
    val updatedBadges = when {
        finished && !isWatched() -> badges + WATCHED_BADGE
        !finished && progress != null && isWatched() -> badges.filterNot { it.equals(WATCHED_BADGE, ignoreCase = true) }
        else -> badges
    }
    val updatedProgress = if (finished) null else progress
    return if (this.progress == updatedProgress && badges == updatedBadges) this
    else copy(progress = updatedProgress, badges = updatedBadges)
}

internal fun Card.continuedBy(next: Card): Card = copy(
    identity = next.identity,
    provider_id = next.provider_id,
    parent_identity = next.parent_identity ?: parent_identity,
    subtitle = next.identity.episode?.caption(),
    progress = next.resumableFraction(),
    badges = next.badges.filterNot { it.equals(WATCHED_BADGE, ignoreCase = true) },
    metadata_origin = next.metadata_origin ?: metadata_origin,
    direct_play = next.direct_play,
)

private fun Card.withReflectedContinueState(progress: Double?, finished: Boolean, nextEpisode: Card?): Card {
    if (!finished) return withReflectedWatchState(progress, finished = false)
    if (identity.episode != null && nextEpisode != null) return continuedBy(nextEpisode)
    val updated = withReflectedWatchState(progress = null, finished = true)
    return if (identity.episode != null && updated.subtitle != null) updated.copy(subtitle = null) else updated
}

internal fun ApplicationState.withReflectedProgress(card: Card, progress: Double?, finished: Boolean = false): ApplicationState {
    val updatedDetail = detail?.takeIf { it.ownsCard(card) }?.let { loaded ->
        val coordinates = card.identity.episode
        when {
            coordinates == null && card.identity.kind != "series" ->
                if (continuesMovieCard(card, loaded.item)) {
                    val nextItem = loaded.item.withReflectedWatchState(progress, finished)
                    if (nextItem == loaded.item) loaded else loaded.copy(item = nextItem)
                } else loaded
            coordinates != null -> {
                val episodes = loaded.episodes.map { existing ->
                    val same = sameLookupIdentity(existing.identity, card.identity) ||
                        existing.identity.episode?.let { it.seasonNumber() == coordinates.seasonNumber() && it.episode == coordinates.episode } == true
                    if (same) existing.withReflectedWatchState(progress, finished) else existing
                }
                if (episodes == loaded.episodes) loaded else loaded.copy(episodes = episodes)
            }
            else -> loaded
        }
    } ?: detail
    val following = if (finished && card.identity.episode != null) {
        val listed = updatedDetail?.takeIf { it.ownsCard(card) }
            ?.let { resolveContinuationAfterFinished(releasedRegularEpisodes(it.episodes), card) }
        when (listed) {
            is TitleContinuation.NextEpisode -> listed.card
            is TitleContinuation.Resume -> listed.card
            else -> nextEpisode?.takeIf { validNextEpisode(card, it) && !it.isFinished() }
        }
    } else null
    val updatedHome = home?.let { snapshot ->
        val rows = snapshot.rows.map { row ->
            if (row.id != org.viptv.app.features.home.CONTINUE_ROW) row
            else {
                val cards = row.cards.map { existing ->
                    if (sameContinuingCard(existing, card)) existing.withReflectedContinueState(progress, finished, following) else existing
                }
                if (cards == row.cards) row else row.copy(cards = cards)
            }
        }
        if (rows == snapshot.rows) snapshot else snapshot.copy(rows = rows)
    }
    val updatedContinue = continueWatching?.takeIf { it.profile == selectedProfile }?.let { list ->
        val cards = list.cards.map { existing ->
            if (sameContinuingCard(existing, card)) existing.withReflectedContinueState(progress, finished, following) else existing
        }
        if (cards == list.cards) list else list.copy(cards = cards)
    } ?: continueWatching
    if (updatedDetail === detail && updatedHome === home && updatedContinue === continueWatching) return this
    return copy(detail = updatedDetail, home = updatedHome, continueWatching = updatedContinue)
}

private fun ApplicationController.latestPosition(write: ProgressWrite): ProgressWrite {
    if (mutable.value.playback !== write.input) return write
    val snapshot = lastProgress ?: return write
    val position = if (write.completed && snapshot.durationMillis != null) snapshot.durationMillis else snapshot.positionMillis
    return if (position <= 0) write else write.copy(positionMillis = position, durationMillis = snapshot.durationMillis ?: write.durationMillis, atMillis = progressEventAtMillis(), observedMillis = snapshot.positionMillis)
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
