package org.viptv.app.state

import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import org.viptv.app.connection.PlaybackEvent
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.features.player.PlaybackWaitingStatuses
import org.viptv.app.player.PlaybackErrorDetail
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.SOURCE_CUT
import org.viptv.app.player.ended
import kotlin.math.abs

private const val SAME_END_MILLIS = 100L
internal const val LIVE_STEADY_MILLIS = 60_000L
internal const val LIVE_PLAYED_ON_MILLIS = 20_000L
private const val LIVE_TICK_MILLIS = 5_000L
internal const val LIVE_LEFTOVER = "live_leftover"

internal class LiveStream(val sourceId: String, val recording: Boolean) {
    private var endMillis: Long? = null
    var playedOn = false
        private set

    fun overAt(positionMillis: Long, playedMillis: Long, repeats: Boolean?): Boolean {
        val again = repeats ?: (endMillis?.let { abs(positionMillis - it) <= SAME_END_MILLIS } == true)
        endMillis = positionMillis
        playedOn = playedMillis >= LIVE_PLAYED_ON_MILLIS && !again
        return positionMillis >= LIVE_STEADY_MILLIS && (recording || again)
    }
}

internal class SteadyPlay(val input: PlaybackInput) {
    var played = 0L
        private set
    private var at: Long? = null
    private var position: Long? = null

    fun observe(fact: PlayerFact, now: Long): Boolean {
        when {
            fact is PlayerFact.Progress -> {
                if (fact.positionMillis != position) played += at?.let { (now - it).coerceIn(0, LIVE_TICK_MILLIS) } ?: 0
                at = now; position = fact.positionMillis
            }
            fact is PlayerFact.Status && fact.name == "Paused" -> at = null
            fact is PlayerFact.Status && fact.name in PlaybackWaitingStatuses -> { at = null; played = 0 }
        }
        return played >= LIVE_STEADY_MILLIS
    }
}

internal fun ApplicationController.liveEnded(fact: PlayerFact): Boolean {
    val input = mutable.value.playback?.takeIf { it.live } ?: return false
    val source = mutable.value.playingSource?.id ?: return false
    if (fact is PlayerFact.Presentation && !firstFrameSeen) {
        val stream = liveStream?.takeIf { it.sourceId == source } ?: LiveStream(source, fact.statesEnd).also { liveStream = it }
        if (!fact.statesEnd || stream.recording) return false
        loseChannel(input, LIVE_LEFTOVER)
        return true
    }
    if (!fact.ended) return false
    if (liveRecoveryJob?.isActive == true || declaredFailure?.input === input) return true
    if (liveStream?.takeIf { it.sourceId == source }?.overAt(lastProgress?.positionMillis ?: 0, liveSteady?.takeIf { it.input === input }?.played ?: 0, input.repeats) == true) finishRecording(input)
    else loseChannel(input, SOURCE_CUT)
    return true
}

private fun ApplicationController.loseChannel(input: PlaybackInput, code: String) {
    input.failureDetail = PlaybackErrorDetail(code)
    sourceChoice = SourceChoice.None
    startFailed(PlaybackFailureOrigin.Renderer, input)
}

private fun ApplicationController.finishRecording(input: PlaybackInput) {
    cancelLiveRecovery()
    cancelPlaybackStall()
    startDeadlineJob?.cancel(); startDeadlineJob = null
    if (firstFrameSeen) tracking?.transition(PlaybackEvent.Stop, trackedProgress(), ended = true)
    declaredFailure = DeclaredPlaybackFailure(PlaybackFailureOrigin.Renderer, input, lastProgress?.positionMillis, paused = false)
    updateState { it.copy(playbackFailure = PlaybackFailure.RecordingEnded, paused = true) }
}

internal fun ApplicationController.viewerIsAway(input: PlaybackInput?): Boolean =
    suspended.value || input != null && firstFrameSeen && mutable.value.paused

internal suspend fun ApplicationController.awaitViewer(playback: PlaybackInput?) {
    combine(suspended, mutable) { away, state -> !away && !state.paused || state.playback !== playback }.first { it }
}
