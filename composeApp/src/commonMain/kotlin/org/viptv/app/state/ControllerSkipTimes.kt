package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.RemotePlaybackLease
import org.viptv.app.connection.isFinalRefusal
import org.viptv.app.features.player.TvSkipRange
import org.viptv.app.player.PlaybackInput
import org.viptv.engine.wire.Card

private val skipTimesRetryDelays = listOf(2_000L, 5_000L, 15_000L, 45_000L)

internal fun ApplicationController.loadSkipTimes(input: PlaybackInput, card: Card, lease: RemotePlaybackLease?) {
    playbackSegmentsJob?.cancel()
    playbackSegmentsJob = scope.launch {
        val asking = launch { askForSkipTimes(input, card, lease) }
        val leaving = launch { mutable.first { it.playback !== input }; asking.cancel() }
        asking.join()
        leaving.cancel()
    }
}

private suspend fun ApplicationController.askForSkipTimes(input: PlaybackInput, card: Card, lease: RemotePlaybackLease?) {
    fun use(ranges: List<TvSkipRange>) = updateState { if (it.playback === input) it.copy(playbackSegments = PlaybackSegments(input, ranges)) else it }
    val download = input.downloadId()
    use(download?.let { storedSkipTimes(it) }.orEmpty())
    val ask: suspend () -> List<TvSkipRange> = when {
        lease != null -> lease::segments
        download != null && downloadsOnline() -> ({ downloadSkipTimes(download, card) })
        else -> return
    }
    for (pause in skipTimesRetryDelays + null) {
        try { return use(ask()) }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) { if (error is RemoteFailure && isFinalRefusal(error.status)) return }
        delay(pause ?: return)
    }
}
