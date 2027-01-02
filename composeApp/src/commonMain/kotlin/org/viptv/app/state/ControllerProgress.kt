package org.viptv.app.state

import kotlinx.coroutines.*
import org.viptv.app.components.WATCHED_BADGE
import org.viptv.app.components.episodeCaption
import org.viptv.app.components.isWatched
import org.viptv.app.connection.*
import org.viptv.app.downloads.OfflineProgress
import org.viptv.app.features.player.endCreditsStart
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.durationOr
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.HistoryEntry
import org.viptv.engine.wire.RowState
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.seconds

internal fun ApplicationController.releaseRemotePlayback(keepEpisodeLease: RemotePlaybackLease? = null, carryEpisodeSwitch: Boolean = false,
    retainTimingFor: PlaybackInput? = null): Job? {
    val closingParked = if (carryEpisodeSwitch) null else abandonEpisodeSwitch(keepEpisodeLease)
    if (!carryEpisodeSwitch) mutable.value.playback?.takeUnless { it === retainTimingFor }?.revokeTiming()
    endDownloadPlayback(mutable.value.playback)
    cancelNextEpisode()
    cancelPlaybackSeason()
    cancelPlaybackStall()
    sourceChoice = SourceChoice.None
    backgroundPlayback = null
    resumeAfterRenewal = null
    settingsPause = null
    val trackingStop = if (firstFrameSeen) tracking?.transition(PlaybackEvent.Stop, trackedProgress(), ended = completionSeen && !missedPlace()) else null
    tracking = null
    val acknowledgment = frameAcknowledgment
    acknowledgment?.cancel(); frameAcknowledgment = null
    subtitleDiscovery?.cancel(); subtitleDiscovery = null
    playbackRenewal?.cancel(); playbackRenewal = null
    val lease = remotePlayback
    remotePlayback = null
    val closingCurrent = lease?.takeUnless { it === keepEpisodeLease }
    if (closingCurrent == null && trackingStop == null) return closingParked
    return scope.launch(start = CoroutineStart.UNDISPATCHED) {
        withContext(NonCancellable) {
            withTimeoutOrNull(5_000) { try { trackingStop?.join(); acknowledgment?.join(); closingCurrent?.close() } catch (_: Exception) { } }
            closingParked?.join()
        }
    }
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
    settingsPause = null
    val trackingStop = if (firstFrameSeen) tracking?.transition(PlaybackEvent.Stop, trackedProgress(), ended = completionSeen && !missedPlace()) else null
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

internal suspend fun List<ApplicationController>.closeForExit(timeoutMillis: Long, onExit: () -> Unit) {
    coroutineScope { forEach { launch { it.closeForExit(timeoutMillis) {} } } }
    onExit()
}

internal fun ApplicationController.saveLeavingProgress(acceptedNext: Boolean = false): Job? {
    if (completionSeen) return progressJob
    val watched = acceptedNext || leavingInEndCredits()
    if (watched && mutable.value.playback?.live == false) completionSeen = true
    if (acceptedNext) mutable.value.playback?.place?.sought(0, chosen = true)
    return saveProgress(watched, final = true)
}

internal fun ApplicationController.leavingInEndCredits(): Boolean {
    val snapshot = savableProgress() ?: return false
    val duration = snapshot.durationMillis?.takeIf { it > 0 } ?: return false
    val creditsStart = mutable.value.currentPlayback().segments.endCreditsStart(credits = true, durationMillis = duration)
    return playbackProgressState(snapshot.positionMillis, duration, creditsStartMillis = creditsStart) is PlaybackProgressState.Finished
}

internal fun ApplicationController.savableProgress(): PlayerFact.Progress? {
    val progress = lastProgress ?: return null
    val input = mutable.value.playback ?: return progress
    return if (input.live) progress else input.place.toSave(progress)
}

internal fun ApplicationController.trackedProgress(): PlayerFact.Progress? {
    val progress = lastProgress ?: return null
    val input = mutable.value.playback ?: return progress
    return if (input.live) progress else input.place.toTrack(progress)
}

internal fun ApplicationController.placeToReopen(): Long? {
    val progress = lastProgress ?: return null
    val input = mutable.value.playback ?: return progress.positionMillis
    return if (input.live) progress.positionMillis else input.place.toReopen(progress)
}

internal fun ApplicationController.missedPlace(): Boolean {
    val progress = lastProgress ?: return false
    return mutable.value.playback?.let { !it.live && it.place.missed(progress) } == true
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
    if (input.live || input.playsAnotherTitle(mutable.value.sourceTitle)) return null
    val observed = savableProgress() ?: return null
    val finished = completed || leavingInEndCredits()
    val duration = observed.durationOr(input.durationMillis, input)?.takeIf { it > 0 }
    if (finished) input.length.finished(duration, before = mutable.value.sourceTitle?.isFinished() == true)
    val unchanged = sentProgress(input, mutable.value.sourceTitle, if (finished && duration != null) duration else observed.positionMillis)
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
    val store=local
    val remote=connection
    if(store==null && remote==null)return null
    val position=if(finished && observed.durationMillis!=null) observed.durationMillis else observed.positionMillis
    if(position<=0)return null
    val write=ProgressWrite(++progressSequence, input, title, position, observed.durationMillis, finished, remote, store, progressEventAtMillis())
    if (store == null) queueUntilSent(write)
    noteStreamedProgress(input, sourceTitle, position, observed.durationMillis, finished)
    reflectSavedProgress(sourceTitle, if (completed) position else observed.positionMillis, duration, completed)
    progressSavedAt=freshness.time.markNow()
    return scope.launch(start = if (final) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT) {
        withContext(if (final) NonCancellable else currentCoroutineContext()) { settleProgress(write) }
    }.also { progressJob=it }
}

private fun ApplicationController.queueUntilSent(write: ProgressWrite, failed: Boolean = false) {
    val engine = downloadEngine ?: return
    val profile = write.input.profileId ?: return
    if (!failed && !write.completed && engine.pendingProgress(profile, write.card.identity).isEmpty()) return
    engine.queueProgress(OfflineProgress(profile, write.card, write.positionMillis, write.durationMillis, ended = write.completed, atMillis = write.atMillis,
        report = write.input.finishReport))
}

private suspend fun ApplicationController.settleProgress(write: ProgressWrite) {
    val failure = writeProgress(write)
    if (failure != null && failure.transientFailure()) {
        if (write.store == null) queueUntilSent(write, failed = true)
        if ((pendingProgress?.sequence ?: 0) <= write.sequence) pendingProgress = write
        retryProgress()
    } else clearPendingProgress(write.sequence)
}

private suspend fun ApplicationController.writeProgress(write: ProgressWrite, needed: () -> Boolean = { true }): Exception? {
    if (connection !== write.remote || local !== write.store) return null
    return try {
        withTimeout(5_000) { progressGate.withLock {
            if (!needed()) return@withLock
            write.input.finishReport.send(write.completed) {
                val store = write.store
                if (store != null) store.recordProgress(write.input, write.card, write.positionMillis, write.durationMillis ?: write.positionMillis.takeIf { write.completed })
                else {
                    val remote = requireNotNull(write.remote)
                    val takenBack = !write.completed && write.input.length.finishedTooEarly && takeBackFinish(write, remote)
                    if (!write.completed) sendProgressQueuedBefore(write, remote)
                    remote.recordProgress(write.input, write.card, write.positionMillis, write.durationMillis, ended = write.completed,
                        eventAtMillis = if (takenBack) SERVER_TIME else write.atMillis)
                }
            }
            progressWritten = sentProgress(write.input, write.card, write.positionMillis)
            clearPendingProgress(write.sequence)
            write.input.profileId?.let { profile -> downloadEngine?.supersedeProgress(profile, write.card.identity, write.atMillis, write.completed) }
        } }
        null
    }
    catch (error: CancellationException) { if (error is TimeoutCancellationException) error else throw error }
    catch (error: Exception) { error }
}

// The server drops a save that is older than a correction, and this device's clock may be behind the server's.
private const val SERVER_TIME = 0L

private suspend fun ApplicationController.takeBackFinish(write: ProgressWrite, remote: RemoteConnection): Boolean {
    val profile = write.input.profileId ?: return false
    remote.correctProgress(profile, HistoryDisplay(HistoryEntry(write.card, 0L), ""), HistoryCorrection.Unwatched)
    write.input.length.finishTakenBack()
    showUnfinished(profile, write.card, write.positionMillis)
    return true
}

internal fun ApplicationController.showUnfinished(profile: String, card: Card, positionMillis: Long) {
    downloadEngine?.markUnfinished(profile, card, positionMillis)
    updateState { it.withoutWatched(card) }
    browsedBeside?.updateState { it.withoutWatched(card) }
}

internal fun ApplicationController.reflectSavedProgress(card: Card, positionMillis: Long, durationMillis: Long?, completed: Boolean) {
    val state = playbackProgressState(positionMillis, durationMillis, ended = completed)
    val finished = state is PlaybackProgressState.Finished
    val progress = (state as? PlaybackProgressState.Resume)?.progress
    if (!finished && progress == null && durationMillis?.takeIf { it > 0 } == null) return
    val rewatched = reachedRewatchThreshold(positionMillis, durationMillis)
    val reflected = { current: ApplicationState -> current.withReflectedProgress(card, progress, finished = finished, rewatched = rewatched) }
    updateState(reflected)
    browsedBeside?.updateState(reflected)
}

internal fun sameContinuingCard(existing: Card, played: Card): Boolean =
    if (played.identity.episode == null && played.identity.kind != "series")
        continuesMovieCard(played, existing)
    else sameLookupIdentity(existing.identity, played.identity)

private fun Card.withReflectedWatchState(progress: Double?, finished: Boolean, rewatched: Boolean): Card {
    if (!finished && !rewatched && isFinished()) return this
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
    subtitle = next.episodeCaption(title),
    progress = next.resumeProgress(),
    badges = next.badges.filterNot { it.equals(WATCHED_BADGE, ignoreCase = true) },
    metadata_origin = next.metadata_origin ?: metadata_origin,
    direct_play = next.direct_play,
)

private fun Card.withReflectedContinueState(progress: Double?, finished: Boolean, rewatched: Boolean, nextEpisode: Card?): Card {
    if (!finished) return withReflectedWatchState(progress, finished = false, rewatched)
    if (identity.episode != null && nextEpisode != null) return continuedBy(nextEpisode)
    val updated = withReflectedWatchState(progress = null, finished = true, rewatched)
    return if (identity.episode != null && updated.subtitle != null) updated.copy(subtitle = null) else updated
}

private fun List<Card>.withReflectedContinue(played: Card, title: Card?, progress: Double?, finished: Boolean, rewatched: Boolean, nextEpisode: Card?): List<Card> {
    if (finished || !rewatched || progress == null) return map { existing ->
        if (sameContinuingCard(existing, played)) existing.withReflectedContinueState(progress, finished, rewatched, nextEpisode) else existing
    }
    fun Card.isPlayed() = sameContinuingCard(this, played) || sameSeriesCard(this, played)
    val shown = firstOrNull { sameContinuingCard(it, played) }
    val leading = shown?.withReflectedWatchState(progress, finished = false, rewatched = true)
        ?: (firstOrNull { sameSeriesCard(it, played) } ?: title)?.resumedAt(played, progress)
        ?: return this
    return listOf(leading) + filterNot { it.isPlayed() }
}

internal fun sameSeriesCard(existing: Card, played: Card): Boolean {
    if (existing.identity.episode == null || played.identity.episode == null) return false
    if (existing.metadata_origin != null && played.metadata_origin != null && existing.metadata_origin != played.metadata_origin) return false
    return sameLookupIdentity(existing.parent_identity ?: return false, played.parent_identity ?: return false)
}

private fun Card.resumedAt(played: Card, progress: Double): Card {
    val resuming = played.copy(progress = progress, badges = played.badges.filterNot { it.equals(WATCHED_BADGE, ignoreCase = true) })
    return if (played.identity.episode == null) resuming else continuedBy(resuming)
}

internal fun ApplicationState.withReflectedProgress(card: Card, progress: Double?, finished: Boolean = false, rewatched: Boolean = false): ApplicationState {
    val updatedDetail = detail?.takeIf { it.ownsCard(card) }?.let { loaded ->
        val coordinates = card.identity.episode
        when {
            coordinates == null && card.identity.kind != "series" ->
                if (continuesMovieCard(card, loaded.item)) {
                    val nextItem = loaded.item.withReflectedWatchState(progress, finished, rewatched)
                    if (nextItem == loaded.item) loaded else loaded.copy(item = nextItem)
                } else loaded
            coordinates != null -> {
                val episodes = loaded.episodes.map { existing ->
                    val same = sameLookupIdentity(existing.identity, card.identity) ||
                        existing.identity.episode?.let { it.seasonNumber() == coordinates.seasonNumber() && it.episode == coordinates.episode } == true
                    if (same) existing.withReflectedWatchState(progress, finished, rewatched) else existing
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
    val title = if (card.identity.episode == null) card else updatedDetail?.takeIf { it.ownsCard(card) }?.item
    val updatedHome = home?.let { snapshot ->
        val rows = snapshot.rows.map { row ->
            if (row.id != org.viptv.app.features.home.CONTINUE_ROW) row
            else {
                val cards = row.cards.withReflectedContinue(card, title, progress, finished, rewatched, following)
                    .take(maxOf(row.cards.size, HOME_CONTINUE_ROW_CAP))
                if (cards == row.cards) row else row.copy(cards = cards, state = if (row.state == RowState.EMPTY) RowState.READY else row.state)
            }
        }
        if (rows == snapshot.rows) snapshot else snapshot.copy(rows = rows)
    }
    val updatedContinue = continueWatching?.takeIf { it.profile == selectedProfile }?.let { list ->
        val cards = list.cards.withReflectedContinue(card, title, progress, finished, rewatched, following)
        if (cards == list.cards) list else list.copy(cards = cards)
    } ?: continueWatching
    if (updatedDetail === detail && updatedHome === home && updatedContinue === continueWatching) return this
    return copy(detail = updatedDetail, home = updatedHome,
        continueWatchingRead = if (updatedContinue === continueWatching) continueWatchingRead
            else continueWatchingRead?.copy(list = updatedContinue) ?: updatedContinue?.let { ContinueWatchingRead(null, it) })
}

private fun ApplicationController.latestPosition(write: ProgressWrite): ProgressWrite {
    if (mutable.value.playback !== write.input) return write
    val snapshot = savableProgress() ?: return write
    val position = if (write.completed && snapshot.durationMillis != null) snapshot.durationMillis else snapshot.positionMillis
    return if (position <= 0) write else write.copy(positionMillis = position, durationMillis = snapshot.durationOr(write.durationMillis, write.input), atMillis = progressEventAtMillis())
}

internal suspend fun ApplicationController.correctProgress(remote: RemoteConnection, profile: String, display: HistoryDisplay,
    correction: HistoryCorrection): ProgressCorrection = progressGate.withLock {
    val corrected = remote.correctProgress(profile, display, correction)
    if (!corrected.watched) {
        val card = display.entry.card
        progressWritten = null
        finishReport?.takeIf { it.covers(profile, card) }?.forget()
        pendingProgress?.takeIf { it.input.profileId == profile && sameTitle(it.card, card) }?.let { clearPendingProgress(it.sequence) }
        downloadEngine?.markUnfinished(profile, card, (corrected.position * 1_000).toLong())
    }
    corrected
}

private fun ApplicationController.clearPendingProgress(through: Long) {
    if ((pendingProgress?.sequence ?: 0) <= through) pendingProgress = null
}

internal fun ApplicationController.retryProgress() {
    if (progressRetryJob?.isActive == true) return
    progressRetryJob = scope.launch {
        var attempts = 0
        var sequence = pendingProgress?.sequence ?: return@launch
        while (true) {
            delay(progressRetryDelays[attempts])
            val write = pendingProgress ?: return@launch
            if (write.sequence != sequence) { sequence = write.sequence; attempts = 0 } else attempts++
            val failure = writeProgress(latestPosition(write)) { pendingProgress === write }
            if (failure != null && failure.transientFailure() && attempts < progressRetryDelays.size) continue
            clearPendingProgress(write.sequence)
            val next = pendingProgress ?: return@launch
            sequence = next.sequence
            attempts = 0
        }
    }.also { job -> job.invokeOnCompletion { cause -> if (cause == null && pendingProgress != null) retryProgress() } }
}
