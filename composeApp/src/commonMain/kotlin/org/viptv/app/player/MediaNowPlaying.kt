package org.viptv.app.player

import kotlin.math.abs

internal data class MediaSessionDisplay(
    val title: String,
    val secondLine: String?,
    val album: String?,
    val kind: MediaSessionKind,
)

internal fun MediaSessionMetadata.display(): MediaSessionDisplay {
    val episodeLine = album?.let { album -> listOf(album, title).distinct().joinToString(" · ") }
    val title = if (kind == MediaSessionKind.Episode) artist ?: title else title
    val secondLine = when (kind) {
        MediaSessionKind.Episode -> episodeLine
        MediaSessionKind.Channel -> artist
        MediaSessionKind.Movie, MediaSessionKind.Video -> null
    }
    return MediaSessionDisplay(title, secondLine, album, kind)
}

internal fun MediaSessionMetadata.preferredArtwork(): MediaSessionArtwork? =
    artwork.firstOrNull { it.landscape } ?: artwork.firstOrNull()

internal data class MediaNowPlayingInfo(
    val title: String,
    val artist: String?,
    val album: String?,
    val elapsedSeconds: Double,
    val durationSeconds: Double?,
    val playbackRate: Double,
    val live: Boolean,
    val kind: MediaSessionKind,
    val artwork: MediaSessionArtwork?,
)

internal fun mediaNowPlayingInfo(state: MediaSessionState?): MediaNowPlayingInfo? {
    val metadata = state?.metadata ?: return null
    val display = metadata.display()
    val position = state.position
    return MediaNowPlayingInfo(
        title = display.title,
        artist = display.secondLine,
        album = display.album,
        elapsedSeconds = (position?.positionMillis ?: 0L) / 1000.0,
        durationSeconds = position?.let { it.durationMillis / 1000.0 },
        playbackRate = if (state.playing) (position?.playbackRate ?: 1.0) else 0.0,
        live = position == null,
        kind = metadata.kind,
        artwork = metadata.preferredArtwork(),
    )
}

internal enum class NowPlayingUpdate { None, Publish, Clear }

internal class NowPlayingUpdateTracker(private val seekToleranceMillis: Long = 1_000L) {
    private var published: MediaSessionState? = null
    private var publishedAtMillis: Long = 0L

    fun next(state: MediaSessionState?, nowMillis: Long): NowPlayingUpdate {
        if (state == null) {
            if (published == null) return NowPlayingUpdate.None
            published = null
            return NowPlayingUpdate.Clear
        }
        val previous = published
        if (previous == null) {
            remember(state, nowMillis)
            return NowPlayingUpdate.Publish
        }
        if (previous.metadata != state.metadata || previous.playing != state.playing || previous.actions != state.actions) {
            remember(state, nowMillis)
            return NowPlayingUpdate.Publish
        }
        val previousPosition = previous.position
        val nextPosition = state.position
        if (previousPosition == null || nextPosition == null) {
            if (previousPosition == null && nextPosition == null) return NowPlayingUpdate.None
            remember(state, nowMillis)
            return NowPlayingUpdate.Publish
        }
        if (previousPosition.durationMillis != nextPosition.durationMillis ||
            previousPosition.playbackRate != nextPosition.playbackRate) {
            remember(state, nowMillis)
            return NowPlayingUpdate.Publish
        }
        if (!state.playing) {
            if (previousPosition.positionMillis != nextPosition.positionMillis) {
                remember(state, nowMillis)
                return NowPlayingUpdate.Publish
            }
            return NowPlayingUpdate.None
        }
        val expected = previousPosition.positionMillis +
            ((nowMillis - publishedAtMillis).coerceAtLeast(0L) * previousPosition.playbackRate).toLong()
        if (abs(nextPosition.positionMillis - expected) > seekToleranceMillis) {
            remember(state, nowMillis)
            return NowPlayingUpdate.Publish
        }
        return NowPlayingUpdate.None
    }

    private fun remember(state: MediaSessionState, nowMillis: Long) {
        published = state
        publishedAtMillis = nowMillis
    }
}

internal fun mediaArtworkBounds(sizes: String?): Pair<Double, Double> {
    val match = sizes?.let(MediaSizePattern::matchEntire) ?: return 512.0 to 512.0
    val width = match.groupValues[1].toDoubleOrNull()?.takeIf { it > 0.0 } ?: return 512.0 to 512.0
    val height = match.groupValues[2].toDoubleOrNull()?.takeIf { it > 0.0 } ?: return 512.0 to 512.0
    return width to height
}

private val MediaSizePattern = Regex("(\\d+)x(\\d+)")
