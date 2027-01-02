package org.viptv.app.features.player

import org.viptv.app.player.PlaybackControl
import org.viptv.app.player.PlayerFact

internal val PlaybackWaitingStatuses = listOf("Opening", "Buffering", "Preparing")
internal val PlaybackSettledStatuses = listOf("Playing", "Paused", "Ended")

// A replaced source reports no facts until its new element has data, so a clock past the target is its receipt.
internal const val SeekClockResumedMillis = 500L
internal const val SeekAbandonSeconds = 10

internal fun PlayerFact.settlesSeek(targetMillis: Long?): Boolean = when (this) {
    is PlayerFact.Status -> name in PlaybackSettledStatuses
    is PlayerFact.Progress -> targetMillis != null && positionMillis > targetMillis + SeekClockResumedMillis
    PlayerFact.Failed, PlayerFact.Stuck, PlayerFact.Undecodable, is PlayerFact.CutShort, is PlayerFact.Presentation -> true
    is PlayerFact.ControlFailed -> control == PlaybackControl.Seek
    is PlayerFact.Properties, is PlayerFact.Tracks, is PlayerFact.Buffered, is PlayerFact.Startup, is PlayerFact.Working, is PlayerFact.PauseChanged,
    PlayerFact.ProbableErrorSlate -> false
}
