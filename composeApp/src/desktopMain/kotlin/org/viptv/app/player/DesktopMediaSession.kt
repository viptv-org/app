package org.viptv.app.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

internal typealias DesktopMediaCommand = MediaRemoteCommand
internal const val DesktopMediaSeekStepMillis = MediaSeekStepMillis
private const val MaxMediaSessionArtworkBytes = 8 * 1024 * 1024

internal class DesktopMediaCallbacks(
    val play: () -> Unit,
    val pause: () -> Unit,
    val seekTo: (Long) -> Unit,
    val next: () -> Unit,
    val previous: () -> Unit,
) {
    fun perform(intent: MediaRemoteIntent) = when (intent) {
        MediaRemoteIntent.Ignore -> Unit
        MediaRemoteIntent.Play -> play()
        MediaRemoteIntent.Pause -> pause()
        is MediaRemoteIntent.SeekTo -> seekTo(intent.positionMillis)
        MediaRemoteIntent.Next -> next()
        MediaRemoteIntent.Previous -> previous()
    }
}

internal interface DesktopMediaSession {
    val available: StateFlow<Boolean>
    fun update(state: MediaSessionState?, callbacks: DesktopMediaCallbacks)
    fun setArtwork(artwork: MediaSessionArtwork?, bytes: ByteArray?)
    fun release()
}

internal object DesktopMediaSessions {
    private val open = ConcurrentHashMap.newKeySet<DesktopMediaSession>()

    fun opened(session: DesktopMediaSession) { open.add(session) }

    fun release(session: DesktopMediaSession) { if (open.remove(session)) session.release() }

    fun releaseAll() = open.toList().forEach(::release)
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
