package org.viptv.app.player

import android.net.Uri
import androidx.media3.common.MediaMetadata

internal fun media3Metadata(metadata: MediaSessionMetadata?): MediaMetadata? = metadata?.let { value ->
    val episodeLine = value.album?.let { album -> listOf(album, value.title).distinct().joinToString(" · ") }
    val title = if (value.kind == MediaSessionKind.Episode) value.artist ?: value.title else value.title
    val secondLine = when (value.kind) {
        MediaSessionKind.Episode -> episodeLine
        MediaSessionKind.Channel -> value.artist
        MediaSessionKind.Movie, MediaSessionKind.Video -> null
    }
    MediaMetadata.Builder()
        .setTitle(title)
        .setDisplayTitle(title)
        .setArtist(secondLine)
        .setSubtitle(secondLine)
        .setAlbumTitle(value.album)
        .setArtworkUri(notificationArtwork(value)?.let { Uri.parse(it.url) })
        .setMediaType(value.kind.media3Type)
        .setDurationMs(value.durationMillis)
        .build()
}

private fun notificationArtwork(metadata: MediaSessionMetadata): MediaSessionArtwork? =
    metadata.artwork.firstOrNull { it.landscape } ?: metadata.artwork.firstOrNull()

private val MediaSessionKind.media3Type: Int
    get() = when (this) {
        MediaSessionKind.Movie -> MediaMetadata.MEDIA_TYPE_MOVIE
        MediaSessionKind.Episode -> MediaMetadata.MEDIA_TYPE_TV_SHOW
        MediaSessionKind.Channel -> MediaMetadata.MEDIA_TYPE_TV_CHANNEL
        MediaSessionKind.Video -> MediaMetadata.MEDIA_TYPE_VIDEO
    }