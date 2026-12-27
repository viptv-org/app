package org.viptv.app.player

// The host's HLS format also covers signed/opaque endpoints without a file extension.
internal fun PlaybackInput.isHlsPlaylist(): Boolean =
    mimeType?.substringBefore(';')?.trim()?.lowercase() in setOf(
        "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl"
    ) || address.endsWith(".m3u8", ignoreCase = true)

internal fun PlaybackInput.onlyStreams(): Boolean = isHlsPlaylist() || address.endsWith(".mpd", ignoreCase = true)

private val PlaybackInput.address: String get() = uri.substringBefore('?').substringBefore('#')
