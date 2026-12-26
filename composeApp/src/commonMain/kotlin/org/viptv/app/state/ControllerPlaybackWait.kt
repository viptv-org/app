package org.viptv.app.state

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.viptv.app.features.player.PlaybackWaitingStatuses
import org.viptv.app.player.PLAYBACK_WAIT_LIMIT_MILLIS
import org.viptv.app.player.PLAYBACK_WAIT_NOTICE_MILLIS
import org.viptv.app.player.PlaybackWait
import org.viptv.app.player.PlaybackWaitEnd
import org.viptv.app.player.PlaybackWaitNotice
import org.viptv.app.player.PlayerFact

internal const val PLAYBACK_STALL_WINDOW_MILLIS = 30_000L
internal const val PLAYER_GAVE_UP = "stall_player_gave_up"
internal val playerHangOperations = setOf(PLAYER_GAVE_UP, PlaybackWaitEnd.NoAnswer.operation)

// A renderer that keeps waiting on a dead socket reports a waiting status and no failure: a window without progress is the failure.
internal fun ApplicationController.watchPlaybackStall(fact: PlayerFact) {
    // A torrent buffers while its runtime gathers pieces, on its own 120 s startup budget, and reports its own failures.
    if (mutable.value.playingSource?.delivery == "torrent") return
    when (fact) {
        is PlayerFact.Status -> {
            playbackWaiting = fact.name in PlaybackWaitingStatuses
            if (playbackWaiting) armPlaybackStall(lastProgress?.positionMillis ?: 0L) else cancelPlaybackStall()
        }
        is PlayerFact.Progress -> if (playbackWaiting && mutable.value.playbackFailure == null && fact.positionMillis != playbackStallPosition) armPlaybackStall(fact.positionMillis)
        is PlayerFact.Working -> playbackWait?.let { it.observe(fact); showWaitNotice(it.notice) }
        PlayerFact.Failed, PlayerFact.Stuck, PlayerFact.Undecodable, is PlayerFact.CutShort -> cancelPlaybackStall()
        else -> Unit
    }
}

private fun ApplicationController.armPlaybackStall(positionMillis: Long) {
    val input = mutable.value.playback ?: return cancelPlaybackStall()
    if (playbackStall?.isActive == true && playbackStallPosition == positionMillis) return
    playbackStallPosition = positionMillis
    playbackStall?.cancel()
    val wait = PlaybackWait()
    playbackWait = wait
    showWaitNotice(null)
    playbackStall = scope.launch {
        val notice = if (input.live) null else launch { delay(PLAYBACK_WAIT_NOTICE_MILLIS); wait.overdue = true; showWaitNotice(wait.notice) }
        val end = wait.end(PLAYBACK_STALL_WINDOW_MILLIS, if (input.live) PLAYBACK_STALL_WINDOW_MILLIS else PLAYBACK_WAIT_LIMIT_MILLIS)
        notice?.cancel()
        playbackStall = null
        playbackWait = null
        showWaitNotice(null)
        if (mutable.value.playback !== input || mutable.value.paused) return@launch
        if ((lastProgress?.positionMillis ?: positionMillis) != positionMillis) return@launch
        sourceChoice = SourceChoice.None
        startFailed(if (end.device) PlaybackFailureOrigin.DeviceStall else PlaybackFailureOrigin.Stall, input,
            operation = end.operation, detail = wait.detail)
    }
}

internal fun ApplicationController.cancelPlaybackStall() {
    playbackWaiting = false
    playbackStall?.cancel(); playbackStall = null
    playbackWait = null
    showWaitNotice(null)
}

internal fun ApplicationController.startHeldByDevice(): Boolean = playbackWait?.heldByDevice == true

private fun ApplicationController.showWaitNotice(notice: PlaybackWaitNotice?) {
    if (mutable.value.waitNotice != notice) updateState { it.copy(waitNotice = notice) }
}
