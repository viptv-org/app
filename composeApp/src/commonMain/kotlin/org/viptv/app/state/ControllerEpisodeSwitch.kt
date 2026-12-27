package org.viptv.app.state

import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.app.features.player.phonePlaybackEpisodes
import org.viptv.app.player.PlaybackInput
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.SourceCandidate

internal enum class EpisodeSwitchPhase { Finding, Choosing, Opening, Starting, Restoring, Failed }

internal data class EpisodeSwitch(
    val current: PlaybackInput,
    val episode: Card,
    val profile: String,
    val phase: EpisodeSwitchPhase,
    val ranked: RankedSources? = null,
    val source: SourceCandidate? = null,
) {
    val key: String get() = cardLookupKey(episode)
}

internal data class OpenedEpisodePlayback(val input: PlaybackInput, val lease: RemotePlaybackLease?, val download: String?,
    val profile: String, val episode: Card, val generation: Long, val selection: EpisodeSwitch, val reuseInput: Boolean = false)

internal data class EpisodeSwitchRollback(
    val previous: ApplicationState,
    val replacement: Card,
    val replacementId: String,
    val position: Long,
    val previousLease: RemotePlaybackLease?,
)

internal fun ApplicationController.choosePlayerEpisode(episode: Card) {
    val state = mutable.value
    val current = state.playback ?: return
    val profile = state.selectedProfile ?: return
    val playing = state.sourceTitle ?: return
    if (state.screen != Screen.Player || current.live || sameTitle(playing, episode) ||
        episodeUpcoming(episode, null, clockMillis()) || episodeSwitchJob?.isActive == true) return
    val loaded = phonePlaybackEpisodes(playing, state.detail?.episodes.orEmpty() + state.playbackSeason + state.downloadedEpisodes(playing))
    if (loaded.none { cardLookupKey(it) == cardLookupKey(episode) }) return
    val download = completedDownloadFor(episode)?.let { id -> downloadEngine?.record(id)?.let { id to it } }
    if (download == null && rejectOfflinePlayerAction()) return
    val operation = EpisodeSwitch(current, episode, profile, EpisodeSwitchPhase.Finding)
    runEpisodeSwitch(operation) {
        if (download != null) {
            openPlayerEpisode(operation, download.second.localSource(), null, download.first, manual = false)
            return@runEpisodeSwitch
        }
        check(!serverOffline())
        val remote = connection
        val device = local
        val remembered = sourceMemory.choice(profile, episode).takeIf { state.preferences.rememberedSourceReuseEnabled() && !episode.direct_play }
        val reuse = if (remembered == null) SourceReuseContext() else sourceMemory.context(profile, episode)
        val context = rankingContext(profile, episode, reuse = reuse)
        val ranked = withTimeoutOrNull(NEXT_EPISODE_DISCOVERY_BUDGET_MILLIS) {
            val outcome = device?.discoverSources(profile, episode, context) ?: requireNotNull(remote).sources(episode, reuse, context.device)
            device?.rankSources(profile, outcome.candidates, context) ?: requireNotNull(remote).rankSources(profile, outcome.candidates, context)
        } ?: error("Episode sources timed out")
        currentCoroutineContext().ensureActive()
        if (!operation.isCurrent(this)) return@runEpisodeSwitch
        check(ranked.rows.isNotEmpty())
        val target = when {
            episode.direct_play -> ranked.autoplayTarget() ?: ranked.rows.firstOrNull()
            asksForSource(episode, state) -> null
            remembered != null -> ranked.rememberedTarget(remembered, device != null)
            else -> ranked.autoplayTarget()
        }
        if (target != null) openPlayerEpisode(operation, target, ranked, null, manual = false)
        else episodeSwitch.value = operation.copy(phase = EpisodeSwitchPhase.Choosing, ranked = ranked)
    }
}

internal fun ApplicationController.pickEpisodeSource(source: SourceCandidate) {
    val pending = episodeSwitch.value?.takeIf { it.phase == EpisodeSwitchPhase.Choosing && it.isCurrent(this) } ?: return
    val ranked = pending.ranked ?: return
    val picked = ranked.rows.firstOrNull { it.id == source.id } ?: return
    runEpisodeSwitch(pending.copy(phase = EpisodeSwitchPhase.Opening, source = picked)) {
        openPlayerEpisode(pending, picked, ranked, null, manual = true)
    }
}

internal fun ApplicationController.cancelEpisodeSwitch() {
    if (!rollbackEpisodeSwitch(null, failed = false)) abandonEpisodeSwitch()
}

internal fun ApplicationController.abandonEpisodeSwitch(keep: RemotePlaybackLease? = null): Job? {
    episodeSwitchJob?.cancel()
    episodeSwitchJob = null
    episodeSwitch.value = null
    val parked = listOfNotNull(episodeRollback?.previousLease, restoringEpisodeLease).distinct()
        .filterNot { it === remotePlayback || it === keep }
    episodeRollback = null
    restoringEpisodeLease = restoringEpisodeLease.takeIf { it === keep }
    episodeLeaseRenewal?.cancel()
    episodeLeaseRenewal = null
    return if (parked.isEmpty()) null else scope.launch(start = CoroutineStart.UNDISPATCHED) {
        for (lease in parked) withTimeoutOrNull(5_000) { closePlaybackQuietly(lease) }
    }
}

internal fun ApplicationController.confirmEpisodeSwitch(input: PlaybackInput?) {
    if (input == null || episodeRollback?.replacementId != input.id) return
    episodeRollback?.previous?.playback?.revokeTiming()
    input.episodeSwitchConfirmed = true
    abandonEpisodeSwitch()
}

private fun ApplicationController.keepEpisodeLease(rollback: EpisodeSwitchRollback) {
    val parked = rollback.previousLease ?: return
    episodeLeaseRenewal?.cancel()
    episodeLeaseRenewal = scope.launch {
        while (episodeRollback === rollback) {
            delay(parked.renewSeconds.coerceIn(1, 30) * 1000)
            if (episodeRollback !== rollback) return@launch
            try { parked.renew() }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { return@launch }
        }
    }
}

private fun EpisodeSwitch.isCurrent(controller: ApplicationController): Boolean {
    val state = controller.mutable.value
    val wanted = controller.episodeSwitch.value
    return state.screen == Screen.Player && state.playback === current && state.selectedProfile == profile &&
        wanted?.current === current && wanted.key == key
}

private fun ApplicationController.runEpisodeSwitch(operation: EpisodeSwitch, action: suspend () -> Unit) {
    if (episodeSwitchJob?.isActive == true) return
    episodeSwitch.value = operation
    val task = scope.launch(start = CoroutineStart.LAZY) {
        val self = currentCoroutineContext()[Job]
        try { action() }
        catch (error: Exception) {
            if (error is CancellationException && error !is TimeoutCancellationException) throw error
            currentCoroutineContext().ensureActive()
            if (operation.isCurrent(this@runEpisodeSwitch)) episodeSwitch.value = operation.copy(phase = EpisodeSwitchPhase.Failed, ranked = null)
        } finally { if (episodeSwitchJob === self) episodeSwitchJob = null }
    }
    episodeSwitchJob = task
    task.start()
}

private suspend fun ApplicationController.openPlayerEpisode(operation: EpisodeSwitch, source: SourceCandidate, ranked: RankedSources?,
    download: String?, manual: Boolean) {
    if (!operation.isCurrent(this)) return
    episodeSwitch.value = operation.copy(phase = EpisodeSwitchPhase.Opening, ranked = ranked, source = source)
    var staged: RemotePlaybackLease? = null
    try {
        val opened = when {
            download != null -> openDownload(download, operation.profile, null, markPlaying = false)
            local != null -> requireNotNull(local).openSource(source.id)
            else -> leaseOpener.open(requireNotNull(connection), source, operation.profile, false, null) {}.also { staged = it }.input
        }
        currentCoroutineContext().ensureActive()
        if (!operation.isCurrent(this)) return
        val state = mutable.value
        val previousPosition = placeToReopen() ?: state.playback?.titlePositionMillis ?: 0L
        saveLeavingProgress()
        progressJob?.join()
        currentCoroutineContext().ensureActive()
        if (!operation.isCurrent(this)) return
        cancelSeekReopen()
        cancelLiveRecovery()
        clearBestMatchSession()
        episodeSwitchJob = null
        val starting = operation.copy(phase = EpisodeSwitchPhase.Starting, ranked = ranked)
        episodeSwitch.value = starting
        val episode = operation.episode
        operation.current.restoreCurrentTrackChoices()
        val rollback = EpisodeSwitchRollback(state, episode, opened.id, previousPosition, remotePlayback)
        episodeRollback = rollback
        keepEpisodeLease(rollback)
        updateState { next -> next.withoutPickerReturn().copy(sourceTitle = episode, playerSources = false,
            bestMatch = ranked?.takeUnless { manual }?.let { BestMatchSession(it.rows, tried = listOf(source.id), playingId = source.id,
                reuseAudioLanguages = it.reuseAudioLanguages) }, error = null, playbackFailure = null)
            .withSourceList(episode, rows = ranked?.rows ?: listOf(source), groups = ranked?.groups, complete = true) }
        try {
            openSourceNow(source, forceGateway = false, positionMillis = null, pausedAfterOpen = false,
                choice = if (manual) SourceChoice.Manual else SourceChoice.None, localCopy = download,
                openedEpisode = OpenedEpisodePlayback(opened, staged, download, operation.profile, episode, generation, starting))
        } catch (error: Exception) {
            if (error is CancellationException && error !is TimeoutCancellationException) throw error
            currentCoroutineContext().ensureActive()
            if (!rollbackEpisodeSwitch(null)) throw error
        }
    } finally {
        if (remotePlayback !== staged) withContext(NonCancellable) { closePlaybackQuietly(staged) }
    }
}

internal fun ApplicationController.rollbackEpisodeSwitch(input: PlaybackInput?, failed: Boolean = true): Boolean {
    val rollback = episodeRollback ?: return false
    val previous = rollback.previous
    val source = previous.playingSource ?: return false
    val title = previous.sourceTitle ?: return false
    val profile = previous.selectedProfile ?: return false
    val oldInput = previous.playback ?: return false
    val state = mutable.value
    if (state.screen != Screen.Player || state.selectedProfile != profile || !sameTitle(state.sourceTitle, rollback.replacement) ||
        input != null && (state.playback !== input || input.id != rollback.replacementId)) return false
    episodeRollback = null
    endDownloadPlayback(state.playback)
    episodeLeaseRenewal?.cancel()
    episodeLeaseRenewal = null
    val parked = rollback.previousLease
    restoringEpisodeLease = parked
    val restoring = EpisodeSwitch(oldInput, rollback.replacement, profile, EpisodeSwitchPhase.Restoring)
    episodeSwitch.value = restoring
    startDeadlineJob?.cancel()
    cancelPlaybackStall()
    updateState { now -> now.copy(sourceTitle = title, detail = previous.detail, playback = null, presentation = null,
        playbackFailure = null, openFailure = null, playerSources = false, bestMatch = null, playingSource = source)
        .withSourceList(title, rows = previous.sources, groups = previous.sourceGroups, complete = previous.sourceListComplete()) }
    val film = oldInput.gatewayFilm
    val position = if (film) rollback.position.coerceIn(0, lastReopenMillis(oldInput) ?: Long.MAX_VALUE) else rollback.position
    val tracks = if (film) oldInput.tracksPlaying() else oldInput.trackChoicesForReopen()
    val origin = parked.takeIf { film }
    oldInput.viewing.returnToEpisodePicker = failed
    if (film) { oldInput.revokeTiming(); presentedPlayback = null }
    asksToOpen(position, tracks, origin)
    run {
        val ownerGeneration = generation
        fun ownsRestore() = generation == ownerGeneration && episodeSwitch.value === restoring &&
            mutable.value.screen == Screen.Player && mutable.value.selectedProfile == profile &&
            mutable.value.playback == null && sameTitle(mutable.value.sourceTitle, title)
        var reusedLease: RemotePlaybackLease? = null
        try {
            if (!ownsRestore()) return@run
            val restoreLease = if (film) null else try { parked?.renew(); parked }
                catch (error: CancellationException) { if (error !is TimeoutCancellationException) throw error else null }
                catch (_: Exception) { null }
            currentCoroutineContext().ensureActive()
            if (!ownsRestore()) return@run
            val download = oldInput.downloadId()
            val reuse = if (restoreLease != null || download != null || (parked == null && local != null)) {
                reusedLease = restoreLease
                OpenedEpisodePlayback(oldInput, restoreLease, download, profile, title, ownerGeneration, restoring, reuseInput = true)
            } else null
            suspend fun open() = openSourceNow(source, forceGateway = film, positionMillis = position, pausedAfterOpen = previous.paused,
                localCopy = download, openedEpisode = reuse, trackRestore = tracks, managedSeek = origin?.let(::ManagedSeekReopen), viewing = oldInput.viewing)
            if (film) retryingFullCapacity { open() } else open()
            if (generation != ownerGeneration || mutable.value.selectedProfile != profile || !sameTitle(mutable.value.sourceTitle, title)) return@run
            val restored = mutable.value.playback ?: return@run
            if (restoringEpisodeLease === reusedLease) restoringEpisodeLease = null
            episodeSwitch.value = null
            if (failed) episodeSwitch.value = EpisodeSwitch(restored, rollback.replacement, profile, EpisodeSwitchPhase.Failed)
        } catch (error: Exception) {
            if (error is CancellationException && error !is TimeoutCancellationException) throw error
            val opened = mutable.value.playingSource ?: source
            val again = if (film && oldInput.viewing.shown) ({
                castBypass = true
                openSource(opened, forceGateway = true, positionMillis = position, pausedAfterOpen = previous.paused, retryFullCapacity = true,
                    trackRestore = tracks, seekOrigin = origin, viewing = oldInput.viewing.anew().also { it.returnToEpisodePicker = false })
            }) else null
            if (generation == ownerGeneration && sameTitle(mutable.value.sourceTitle, title) &&
                !failOpen(opened, error, position, previous.paused, again)) throw error
        } finally {
            if (parked != null && (restoringEpisodeLease === parked || reusedLease === parked) && remotePlayback !== parked) {
                if (restoringEpisodeLease === parked) restoringEpisodeLease = null
                closePlaybackQuietly(parked)
            }
        }
    }
    return true
}
