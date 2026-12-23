package org.viptv.app.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import org.viptv.app.connection.seasonNumber
import org.viptv.app.images.sizedArtwork
import org.viptv.engine.wire.Card

internal data class MediaSessionArtwork(val url: String, val sizes: String? = null, val landscape: Boolean = false)

internal enum class MediaSessionKind { Movie, Episode, Channel, Video }

internal data class MediaSessionMetadata(
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val kind: MediaSessionKind = MediaSessionKind.Video,
    val artwork: List<MediaSessionArtwork> = emptyList(),
)

// What the platform surface shows while this playback runs, set once by the player screen.
internal val LocalPlaybackSessionMetadata = compositionLocalOf<MediaSessionMetadata?> { null }

internal data class MediaSessionPosition(
    val positionMillis: Long,
    val durationMillis: Long,
    val playbackRate: Double,
)

internal enum class MediaSessionAction(val id: String) {
    Play("play"),
    Pause("pause"),
    SeekTo("seekto"),
    NextTrack("nexttrack"),
    PreviousTrack("previoustrack"),
}

internal data class MediaSessionState(
    val metadata: MediaSessionMetadata,
    val playing: Boolean,
    val position: MediaSessionPosition?,
    val actions: Set<MediaSessionAction>,
)

internal data class MediaSessionSnapshot(
    val metadata: MediaSessionMetadata?,
    val live: Boolean,
    val ended: Boolean,
    val stopped: Boolean,
    val paused: Boolean,
    val positionMillis: Long,
    val durationMillis: Long?,
    val playbackRate: Double,
    val seekable: Boolean,
    val next: Boolean,
    val previous: Boolean,
)

internal fun mediaSessionState(snapshot: MediaSessionSnapshot): MediaSessionState? {
    val metadata = snapshot.metadata ?: return null
    if (snapshot.ended || snapshot.stopped) return null
    val duration = snapshot.durationMillis?.takeIf { it > 0 && !snapshot.live }
    val position = duration?.let { total ->
        MediaSessionPosition(
            positionMillis = snapshot.positionMillis.coerceIn(0, total),
            durationMillis = total,
            playbackRate = snapshot.playbackRate.takeIf { it.isFinite() && it > 0 } ?: 1.0,
        )
    }
    val actions = buildSet {
        add(MediaSessionAction.Play)
        add(MediaSessionAction.Pause)
        if (snapshot.seekable) add(MediaSessionAction.SeekTo)
        if (snapshot.next) add(MediaSessionAction.NextTrack)
        if (snapshot.previous) add(MediaSessionAction.PreviousTrack)
    }
    return MediaSessionState(metadata = metadata, playing = !snapshot.paused, position = position, actions = actions)
}

internal fun mediaSessionMetadata(
    card: Card?,
    artwork: Card?,
    show: String?,
    liveChannel: String?,
    fallbackTitle: String?,
    programme: String? = null,
): MediaSessionMetadata? {
    val picture = artwork ?: card
    val live = liveChannel?.takeIf { it.isNotBlank() }
    if (live != null) return MediaSessionMetadata(title = live, artist = programme?.takeIf { it.isNotBlank() },
        kind = MediaSessionKind.Channel, artwork = mediaSessionArtwork(picture))
    val title = card?.title?.takeIf { it.isNotBlank() } ?: fallbackTitle?.takeIf { it.isNotBlank() } ?: return null
    val episode = card?.identity?.episode
    if (episode != null) {
        val series = show?.takeIf { it.isNotBlank() } ?: picture?.title?.takeIf { it.isNotBlank() && it != title }
        return MediaSessionMetadata(
            title = title,
            artist = series,
            album = "S${episode.seasonNumber()} E${episode.episode}",
            kind = MediaSessionKind.Episode,
            artwork = mediaSessionArtwork(picture),
        )
    }
    return MediaSessionMetadata(title = title, kind = if (card == null) MediaSessionKind.Video else MediaSessionKind.Movie,
        artwork = mediaSessionArtwork(picture))
}

private fun mediaSessionArtwork(card: Card?): List<MediaSessionArtwork> {
    if (card == null) return emptyList()
    val poster = card.poster?.takeIf { it.isNotBlank() }?.let {
        MediaSessionArtwork(sizedArtwork(it, PosterWidth, PosterHeight) ?: it, "${PosterWidth}x$PosterHeight")
    }
    val landscape = card.landscape?.takeIf { it.isNotBlank() }?.let {
        MediaSessionArtwork(sizedArtwork(it, LandscapeWidth, LandscapeHeight) ?: it, "${LandscapeWidth}x$LandscapeHeight", landscape = true)
    }
    return listOfNotNull(poster, landscape).distinctBy { it.url }
}

internal fun liveProgrammeTitle(programs: List<org.viptv.engine.wire.LiveProgram>, nowMillis: Long): String? =
    programs.firstOrNull { nowMillis >= it.start_millis && nowMillis < it.end_millis }?.title?.takeIf { it.isNotBlank() }

private const val PosterWidth = 512
private const val PosterHeight = 768
private const val LandscapeWidth = 512
private const val LandscapeHeight = 288

// False where a new source needs a frame before its player exists and the platform draws none in the background.
internal expect val opensPlaybackInBackground: Boolean

@Composable
internal expect fun PlayerMediaSession(
    state: MediaSessionState?,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
)
