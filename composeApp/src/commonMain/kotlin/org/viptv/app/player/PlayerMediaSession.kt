package org.viptv.app.player

import androidx.compose.runtime.Composable
import org.viptv.app.connection.seasonNumber
import org.viptv.app.images.sizedArtwork
import org.viptv.engine.wire.Card

internal data class MediaSessionArtwork(val url: String, val sizes: String? = null)

internal data class MediaSessionMetadata(
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val artwork: List<MediaSessionArtwork> = emptyList(),
)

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
): MediaSessionMetadata? {
    val picture = artwork ?: card
    val live = liveChannel?.takeIf { it.isNotBlank() }
    if (live != null) return MediaSessionMetadata(title = live, artwork = mediaSessionArtwork(picture))
    val title = card?.title?.takeIf { it.isNotBlank() } ?: fallbackTitle?.takeIf { it.isNotBlank() } ?: return null
    val episode = card?.identity?.episode
    if (episode != null) {
        val series = show?.takeIf { it.isNotBlank() } ?: picture?.title?.takeIf { it.isNotBlank() && it != title }
        return MediaSessionMetadata(
            title = title,
            artist = series,
            album = "S${episode.seasonNumber()} E${episode.episode}",
            artwork = mediaSessionArtwork(picture),
        )
    }
    return MediaSessionMetadata(title = title, artwork = mediaSessionArtwork(picture))
}

private fun mediaSessionArtwork(card: Card?): List<MediaSessionArtwork> {
    if (card == null) return emptyList()
    val poster = card.poster?.takeIf { it.isNotBlank() }?.let {
        MediaSessionArtwork(sizedArtwork(it, PosterWidth, PosterHeight) ?: it, "${PosterWidth}x$PosterHeight")
    }
    val landscape = card.landscape?.takeIf { it.isNotBlank() }?.let {
        MediaSessionArtwork(sizedArtwork(it, LandscapeWidth, LandscapeHeight) ?: it, "${LandscapeWidth}x$LandscapeHeight")
    }
    return listOfNotNull(poster, landscape).distinctBy { it.url }
}

private const val PosterWidth = 512
private const val PosterHeight = 768
private const val LandscapeWidth = 512
private const val LandscapeHeight = 288

@Composable
internal expect fun PlayerMediaSession(
    state: MediaSessionState?,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
)
