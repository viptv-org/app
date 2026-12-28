package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.SourceCandidate

fun ApplicationController.chooseAnotherSource() {
    val state = mutable.value
    if (state.screen != Screen.Player) return
    val title = state.sourceTitle ?: return
    val deviceFailure = state.playbackFailure != null && (failedNativeTorrent != null || desktopLocalPlayback(state.playingSource))
    if (title.direct_play && !deviceFailure && state.playback?.live != true && playerChannel(state) == null) return
    if (!state.findingSources && !state.sourceListComplete() && rejectOfflinePlayerAction()) return
    updateState { it.copy(playerSources = true, error = null, errorCode = null) }
    if (state.findingSources || state.sourceListComplete()) return
    loadPlayerSources(title)
}

fun ApplicationController.retryPlayerSources() {
    val title = mutable.value.sourceTitle ?: return
    if (!mutable.value.playerSources) return
    if (rejectOfflinePlayerAction()) return
    updateState { it.copy(error = null, errorCode = null) }
    loadPlayerSources(title)
}

fun ApplicationController.closePlayerSources() {
    if (!mutable.value.playerSources) return
    stopPlayerSources()
    updateState { it.copy(playerSources = false, error = null, errorCode = null) }
}

fun ApplicationController.pickPlayerSource(source: SourceCandidate) {
    val state = mutable.value
    if (!state.playerSources) { playSource(source); return }
    stopPlayerSources()
    updateState { it.copy(playerSources = false, error = null, errorCode = null) }
    val playing = state.playingSource
    if ((source.id == playing?.id || playing?.let { source.playsSameRelease(it) } == true) && state.playback != null && state.playbackFailure == null) return
    val current = state.sources.firstOrNull { it.id == source.id } ?: return
    val paused = pausedByViewer()
    if (playLocalCopy(current, paused)) return
    if (rejectOfflinePlayerAction()) return
    if (!beginPendingSource(current)) return
    val live = state.playback?.live == true || playerChannel(state) != null
    val failedPosition = state.openFailure?.positionMillis.takeIf { state.playbackFailure == PlaybackFailure.NotReopened || desktopLocalPlayback(playing) }
    val torrent = failedNativeTorrent
    val position = when {
        live -> null
        torrent != null -> torrent.positionMillis
        else -> failedPosition ?: placeToReopen() ?: refusedPlayback()?.chosenPositionMillis
    }
    if (!live && !completionSeen && lastProgress != null) saveProgress(false)
    cancelSeekReopen()
    cancelLiveRecovery()
    clearBestMatchSession()
    if (live) liveAutoFailover = false
    if (torrent != null && playing != null && listOf(current).matchingSourceKey(playing) != null)
        return openNativeAgain(current, torrent, paused, SourceChoice.Manual)
    openSource(current, forceGateway = false, positionMillis = position, pausedAfterOpen = paused, choice = SourceChoice.Manual)
}

internal fun ApplicationController.stopPlayerSources() {
    val running = playerSourcesJob ?: return
    playerSourcesJob = null
    running.cancel()
    updateState { it.copy(findingSources = false) }
}

internal fun ApplicationController.pickerSearching(state: ApplicationState): Boolean = state.findingSources && playerSourcesJob != null

private fun ApplicationController.playerChannel(state: ApplicationState): String? =
    (livePlaybackChannel ?: liveSurf.playing?.id)?.takeIf { state.playback?.live == true || state.sourceTitle?.identity?.kind in LIVE_KINDS }

private val LIVE_KINDS = setOf("channel", "tv", "live")

private fun ApplicationController.loadPlayerSources(title: Card) {
    val profile = mutable.value.selectedProfile ?: return
    val channel = playerChannel(mutable.value)
    playerSourcesJob?.cancel()
    if (channel == null) {
        sourcesScrolled = false
        sourcesStartPlayback = false
        sourcesManualSelection = true
    }
    lateinit var started: Job
    started = scope.launch(start = CoroutineStart.LAZY) {
        try {
            if (channel != null) {
                val sources = liveSourcesOf(connection, local, profile, channel)
                if (playerSourcesJob === started) updateState { state ->
                    state.withSourceList(title, rows = state.playerSourceRows(sources), complete = true)
                }
            } else discoverSources(title, listing = { playerSourcesJob === started && !mutable.value.viewerMovedOn(profile, title) })
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            if (playerSourcesJob === started) updateState { it.copy(error = failureMessage(error), errorCode = (error as? RemoteFailure)?.code) }
        } finally {
            if (playerSourcesJob === started) { playerSourcesJob = null; updateState { it.copy(findingSources = false) } }
        }
    }
    playerSourcesJob = started
    updateState { state ->
        state.withSourceList(title, rows = state.playerSourceRows(state.sources), complete = false).copy(findingSources = true)
    }
    started.start()
}
