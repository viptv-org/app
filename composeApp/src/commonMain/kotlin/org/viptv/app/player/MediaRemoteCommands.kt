package org.viptv.app.player

internal enum class MediaRemoteCommand(val selector: String) {
    Play("playCommand"),
    Pause("pauseCommand"),
    TogglePlayPause("togglePlayPauseCommand"),
    NextTrack("nextTrackCommand"),
    PreviousTrack("previousTrackCommand"),
    ChangePosition("changePlaybackPositionCommand"),
    SeekForward("seekForwardCommand"),
    SeekBackward("seekBackwardCommand"),
}

internal enum class MediaSeekPhase(val rawValue: Long) {
    Begin(0),
    End(1);

    companion object {
        fun of(rawValue: Long?): MediaSeekPhase? = entries.firstOrNull { it.rawValue == rawValue }
    }
}

internal sealed interface MediaRemoteIntent {
    data object Ignore : MediaRemoteIntent
    data object Play : MediaRemoteIntent
    data object Pause : MediaRemoteIntent
    data class SeekTo(val positionMillis: Long) : MediaRemoteIntent
    data object Next : MediaRemoteIntent
    data object Previous : MediaRemoteIntent
}

internal const val MediaSeekStepMillis = 10_000L

internal fun enabledMediaCommands(actions: Set<MediaSessionAction>): Set<MediaRemoteCommand> = buildSet {
    if (MediaSessionAction.Play in actions) add(MediaRemoteCommand.Play)
    if (MediaSessionAction.Pause in actions) add(MediaRemoteCommand.Pause)
    if (MediaSessionAction.Play in actions || MediaSessionAction.Pause in actions) add(MediaRemoteCommand.TogglePlayPause)
    if (MediaSessionAction.NextTrack in actions) add(MediaRemoteCommand.NextTrack)
    if (MediaSessionAction.PreviousTrack in actions) add(MediaRemoteCommand.PreviousTrack)
    if (MediaSessionAction.SeekTo in actions) {
        add(MediaRemoteCommand.ChangePosition)
        add(MediaRemoteCommand.SeekForward)
        add(MediaRemoteCommand.SeekBackward)
    }
}

internal fun mediaCommandIntent(
    command: MediaRemoteCommand,
    playing: Boolean,
    positionMillis: Long,
    durationMillis: Long?,
    eventPositionMillis: Long?,
    actions: Set<MediaSessionAction>,
    seekPhase: MediaSeekPhase? = null,
): MediaRemoteIntent? {
    if (command !in enabledMediaCommands(actions)) return null
    fun seekTarget(millis: Long): MediaRemoteIntent.SeekTo {
        val forward = millis.coerceAtLeast(0L)
        val bounded = if (durationMillis != null && durationMillis > 0L) forward.coerceAtMost(durationMillis) else forward
        return MediaRemoteIntent.SeekTo(bounded)
    }
    fun heldSeek(stepMillis: Long): MediaRemoteIntent? = when (seekPhase) {
        MediaSeekPhase.Begin -> seekTarget(positionMillis + stepMillis)
        MediaSeekPhase.End -> MediaRemoteIntent.Ignore
        null -> null
    }
    return when (command) {
        MediaRemoteCommand.Play -> MediaRemoteIntent.Play
        MediaRemoteCommand.Pause -> MediaRemoteIntent.Pause
        MediaRemoteCommand.TogglePlayPause -> if (playing) MediaRemoteIntent.Pause else MediaRemoteIntent.Play
        MediaRemoteCommand.NextTrack -> MediaRemoteIntent.Next
        MediaRemoteCommand.PreviousTrack -> MediaRemoteIntent.Previous
        MediaRemoteCommand.ChangePosition -> eventPositionMillis?.let(::seekTarget)
        MediaRemoteCommand.SeekForward -> heldSeek(MediaSeekStepMillis)
        MediaRemoteCommand.SeekBackward -> heldSeek(-MediaSeekStepMillis)
    }
}
