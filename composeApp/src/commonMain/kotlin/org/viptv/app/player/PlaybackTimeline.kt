package org.viptv.app.player

// Gateway media begins at an already-applied seek; history and controls use the original timeline.
internal fun PlaybackInput.mediaProgress(positionMillis: Long, observedDurationMillis: Long?, windowOffsetMillis: Long = 0): PlayerFact.Progress {
    // A rolling HLS playlist reports a position in its current window, whose origin advances as segments expire.
    val offset = timelineOffsetMillis.coerceAtLeast(0) + windowOffsetMillis.coerceAtLeast(0)
    val position = positionMillis.coerceAtLeast(0) + offset
    val own = observedDurationMillis?.let { it + offset }
    val duration = if (durationMillis == null || own != null && own > durationMillis + PAST_THE_LENGTH_MILLIS && !isHlsPlaylist()) own else durationMillis
    return PlayerFact.Progress(position, duration.unlessPassed(position))
}

private const val PAST_THE_LENGTH_MILLIS = 60_000L

internal fun Long?.unlessPassed(positionMillis: Long): Long? = this?.takeIf { positionMillis <= it + PAST_THE_LENGTH_MILLIS }

internal fun PlayerFact.Progress.durationOr(known: Long?): Long? = durationMillis?.takeIf { it > 0 } ?: known.unlessPassed(positionMillis)

// Renderers report their own buffer in media coordinates; the timeline draws the title clock.
internal fun PlaybackInput.mediaBuffered(ranges: List<BufferedRange>, windowOffsetMillis: Long = 0): PlayerFact.Buffered {
    val offset = timelineOffsetMillis.coerceAtLeast(0) + windowOffsetMillis.coerceAtLeast(0)
    return PlayerFact.Buffered(ranges.map { BufferedRange(it.startMillis + offset, it.endMillis + offset) }
        .filter { it.endMillis > it.startMillis })
}

// Renderer seeks are relative to the current playlist; server seeks keep title coordinates.
internal fun PlaybackInput.mediaSeekPosition(positionMillis: Long, windowOffsetMillis: Long = 0): Long =
    (positionMillis - timelineOffsetMillis.coerceAtLeast(0) - windowOffsetMillis.coerceAtLeast(0)).coerceAtLeast(0)
