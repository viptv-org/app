package org.viptv.app.player

enum class PlaybackControl { PlayPause, Seek, Volume, Speed, SubtitleStyle, Track, Fill, Sync }

internal const val seekErrorCopy = "The stream could not seek there."
internal const val playbackControlErrorCopy = "Could not apply this playback control."
internal const val playbackControlErrorVisibleMillis = 5_000L
internal const val controlsAutoHideMillis = 5_000L
internal const val pointerControlsAutoHideMillis = 4_000L

internal val PlaybackControl.errorCopy: String get() = if (this == PlaybackControl.Seek) seekErrorCopy else playbackControlErrorCopy

internal val PlayerCommand.control: PlaybackControl get() = when (this) {
    is PlayerCommand.Seek -> PlaybackControl.Seek
    is PlayerCommand.Volume -> PlaybackControl.Volume
    is PlayerCommand.Speed -> PlaybackControl.Speed
    is PlayerCommand.SelectTrack -> PlaybackControl.Track
}

internal val PlayerCommand.isAutomatic: Boolean get() = this is PlayerCommand.Seek && automatic

internal fun PlayerCommand.failureObserver(observe: (PlayerFact) -> Unit): ((PlayerFact) -> Unit)? =
    if (isAutomatic) null else observe

// Only a control the viewer asked for is observable; automatic and teardown work passes no observer and stays in diagnostics.
internal fun PlaybackInput.controlFailed(control: PlaybackControl, cause: String, observe: ((PlayerFact) -> Unit)?) {
    if (control == PlaybackControl.Track && observe != null) viewerTrackChoiceRefused()
    diagnostics?.invoke("control_failed control=${control.name} cause=$cause user=${observe != null}")
    observe?.invoke(PlayerFact.ControlFailed(control))
}

internal fun Throwable.controlCause(): String = this::class.simpleName ?: "error"
