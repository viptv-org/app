package org.viptv.app.player

import android.net.Uri
import androidx.media3.common.MediaMetadata

internal fun media3Metadata(metadata: MediaSessionMetadata?): MediaMetadata? = metadata?.let { value ->
    val display = value.display()
    MediaMetadata.Builder()
        .setTitle(display.title)
        .setDisplayTitle(display.title)
        .setArtist(display.secondLine)
        .setSubtitle(display.secondLine)
        .setAlbumTitle(display.album)
        .setArtworkUri(value.preferredArtwork()?.let { Uri.parse(it.url) })
        .setMediaType(display.kind.media3Type)
        .build()
}

private val MediaSessionKind.media3Type: Int
    get() = when (this) {
        MediaSessionKind.Movie -> MediaMetadata.MEDIA_TYPE_MOVIE
        MediaSessionKind.Episode -> MediaMetadata.MEDIA_TYPE_TV_SHOW
        MediaSessionKind.Channel -> MediaMetadata.MEDIA_TYPE_TV_CHANNEL
        MediaSessionKind.Video -> MediaMetadata.MEDIA_TYPE_VIDEO
    }
