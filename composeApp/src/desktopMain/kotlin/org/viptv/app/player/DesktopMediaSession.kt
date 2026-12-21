package org.viptv.app.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path

internal enum class DesktopMediaCommand(val selector: String) {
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

internal sealed interface DesktopMediaIntent {
    data object Ignore : DesktopMediaIntent
    data object Play : DesktopMediaIntent
    data object Pause : DesktopMediaIntent
    data class SeekTo(val positionMillis: Long) : DesktopMediaIntent
    data object Next : DesktopMediaIntent
    data object Previous : DesktopMediaIntent
}

internal const val DesktopMediaSeekStepMillis = 10_000L
private const val MaxMediaSessionArtworkBytes = 8 * 1024 * 1024
private val MediaSizePattern = Regex("(\\d+)x(\\d+)")

internal class MacMediaCallbacks(
    val play: () -> Unit,
    val pause: () -> Unit,
    val seekTo: (Long) -> Unit,
    val next: () -> Unit,
    val previous: () -> Unit,
)

internal fun enabledMediaCommands(actions: Set<MediaSessionAction>): Set<DesktopMediaCommand> = buildSet {
    if (MediaSessionAction.Play in actions) add(DesktopMediaCommand.Play)
    if (MediaSessionAction.Pause in actions) add(DesktopMediaCommand.Pause)
    if (MediaSessionAction.Play in actions || MediaSessionAction.Pause in actions) add(DesktopMediaCommand.TogglePlayPause)
    if (MediaSessionAction.NextTrack in actions) add(DesktopMediaCommand.NextTrack)
    if (MediaSessionAction.PreviousTrack in actions) add(DesktopMediaCommand.PreviousTrack)
    if (MediaSessionAction.SeekTo in actions) {
        add(DesktopMediaCommand.ChangePosition)
        add(DesktopMediaCommand.SeekForward)
        add(DesktopMediaCommand.SeekBackward)
    }
}

internal fun mediaCommandIntent(
    command: DesktopMediaCommand,
    playing: Boolean,
    positionMillis: Long,
    durationMillis: Long?,
    eventPositionMillis: Long?,
    actions: Set<MediaSessionAction>,
    seekPhase: MediaSeekPhase? = null,
): DesktopMediaIntent? {
    if (command !in enabledMediaCommands(actions)) return null
    fun seekTarget(millis: Long): DesktopMediaIntent.SeekTo {
        val forward = millis.coerceAtLeast(0L)
        val bounded = if (durationMillis != null && durationMillis > 0L) forward.coerceAtMost(durationMillis) else forward
        return DesktopMediaIntent.SeekTo(bounded)
    }
    fun heldSeek(stepMillis: Long): DesktopMediaIntent? = when (seekPhase) {
        MediaSeekPhase.Begin -> seekTarget(positionMillis + stepMillis)
        MediaSeekPhase.End -> DesktopMediaIntent.Ignore
        null -> null
    }
    return when (command) {
        DesktopMediaCommand.Play -> DesktopMediaIntent.Play
        DesktopMediaCommand.Pause -> DesktopMediaIntent.Pause
        DesktopMediaCommand.TogglePlayPause -> if (playing) DesktopMediaIntent.Pause else DesktopMediaIntent.Play
        DesktopMediaCommand.NextTrack -> DesktopMediaIntent.Next
        DesktopMediaCommand.PreviousTrack -> DesktopMediaIntent.Previous
        DesktopMediaCommand.ChangePosition -> eventPositionMillis?.let(::seekTarget)
        DesktopMediaCommand.SeekForward -> heldSeek(DesktopMediaSeekStepMillis)
        DesktopMediaCommand.SeekBackward -> heldSeek(-DesktopMediaSeekStepMillis)
    }
}

internal data class DesktopNowPlayingArtwork(val url: String, val width: Double, val height: Double)

internal data class DesktopNowPlayingInfo(
    val title: String,
    val artist: String?,
    val album: String?,
    val elapsedSeconds: Double,
    val durationSeconds: Double?,
    val playbackRate: Double,
    val live: Boolean,
    val artwork: DesktopNowPlayingArtwork?,
)

internal enum class DesktopPlaybackState(val rawValue: Long) {
    Playing(1),
    Paused(2),
    Stopped(3),
}

internal fun desktopNowPlayingInfo(state: MediaSessionState?): DesktopNowPlayingInfo? {
    val metadata = state?.metadata ?: return null
    val position = state.position
    return DesktopNowPlayingInfo(
        title = metadata.title,
        artist = metadata.artist,
        album = metadata.album,
        elapsedSeconds = (position?.positionMillis ?: 0L) / 1000.0,
        durationSeconds = position?.let { it.durationMillis / 1000.0 },
        playbackRate = if (state.playing) (position?.playbackRate ?: 1.0) else 0.0,
        live = position == null,
        artwork = metadata.artwork.firstOrNull()?.let { entry ->
            val (width, height) = mediaArtworkBounds(entry.sizes)
            DesktopNowPlayingArtwork(entry.url, width, height)
        },
    )
}

internal fun desktopPlaybackState(state: MediaSessionState?): DesktopPlaybackState = when {
    state == null -> DesktopPlaybackState.Stopped
    state.playing -> DesktopPlaybackState.Playing
    else -> DesktopPlaybackState.Paused
}

internal fun mediaArtworkBounds(sizes: String?): Pair<Double, Double> {
    val match = sizes?.let(MediaSizePattern::matchEntire) ?: return 512.0 to 512.0
    val width = match.groupValues[1].toDoubleOrNull()?.takeIf { it > 0.0 } ?: return 512.0 to 512.0
    val height = match.groupValues[2].toDoubleOrNull()?.takeIf { it > 0.0 } ?: return 512.0 to 512.0
    return width to height
}

internal suspend fun fetchMediaSessionArtwork(url: String): ByteArray? = withContext(Dispatchers.IO) {
    runCatching { readMediaSessionArtwork(url) }.getOrNull()
}

private fun readMediaSessionArtwork(url: String): ByteArray? {
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    return when (uri.scheme?.lowercase()) {
        "file" -> runCatching { Files.readAllBytes(Path.of(uri)) }.getOrNull()
            ?.takeIf { it.size <= MaxMediaSessionArtworkBytes }
        "http", "https" -> {
            val connection = uri.toURL().openConnection() as? HttpURLConnection ?: return null
            try {
                connection.connectTimeout = 5_000
                connection.readTimeout = 10_000
                connection.instanceFollowRedirects = true
                connection.setRequestProperty("User-Agent", "VIPTV")
                connection.inputStream.use { stream ->
                    stream.readNBytes(MaxMediaSessionArtworkBytes + 1)
                        .takeIf { it.size <= MaxMediaSessionArtworkBytes }
                }
            } finally {
                connection.disconnect()
            }
        }
        else -> null
    }
}
