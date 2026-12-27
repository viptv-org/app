package org.viptv.app.player

// Gateway media begins at an already-applied seek; history and controls use the original timeline.
internal fun PlaybackInput.mediaProgress(positionMillis: Long, observedDurationMillis: Long?, windowOffsetMillis: Long = 0): PlayerFact.Progress {
    // A rolling HLS playlist reports a position in its current window, whose origin advances as segments expire:
    // the position is negative while the picture is from a part that has expired.
    val start = timelineOffsetMillis.coerceAtLeast(0)
    val window = windowOffsetMillis.coerceAtLeast(0)
    val position = start + (positionMillis + window).coerceAtLeast(0)
    val own = observedDurationMillis?.let { it + start + window }
    val duration = if (durationMillis == null || own != null && own > durationMillis + INDEX_PAST_MILLIS && !isHlsPlaylist()) own else durationMillis
    return PlayerFact.Progress(position, duration.unlessPassed(position, length))
}

internal fun Long?.unlessPassed(positionMillis: Long, length: MediaLength? = null): Long? =
    this?.takeIf { positionMillis <= it + POSITION_PAST_MILLIS && length?.disproves(it) != true }

internal fun PlayerFact.Progress.durationOr(known: Long?, input: PlaybackInput?): Long? =
    durationMillis?.takeIf { it > 0 } ?: known.unlessPassed(positionMillis, input?.length)

internal fun seekLanding(wantedMillis: Long, positionMillis: Long, lengthMillis: Long?): Long =
    wantedMillis.coerceIn(0, lengthMillis?.takeIf { it > 0 }?.let { maxOf(it, positionMillis) } ?: Long.MAX_VALUE)

// A gateway only reopens inside the length it lists, whatever the media says.
internal fun PlaybackInput?.seekLimit(lengthMillis: Long?): Long? = this?.takeIf { remoteSeek != null }?.durationMillis ?: lengthMillis

internal fun placeOnTheBar(fraction: Float, positionMillis: Long, lengthMillis: Long): Long =
    if (fraction >= 1f) maxOf(lengthMillis, positionMillis) else (fraction.coerceAtLeast(0f).toDouble() * lengthMillis).toLong()

// Renderers report their own buffer in media coordinates; the timeline draws the title clock.
internal fun PlaybackInput.mediaBuffered(ranges: List<BufferedRange>, windowOffsetMillis: Long = 0): PlayerFact.Buffered {
    val offset = timelineOffsetMillis.coerceAtLeast(0) + windowOffsetMillis.coerceAtLeast(0)
    return PlayerFact.Buffered(ranges.map { BufferedRange(it.startMillis + offset, it.endMillis + offset) }
        .filter { it.endMillis > it.startMillis })
}

internal fun PlaybackInput.mediaRead(endMillis: Long) {
    if (!live) length.buffered(endMillis + timelineOffsetMillis.coerceAtLeast(0))
}

// Renderer seeks are relative to the current playlist; server seeks keep title coordinates.
internal fun PlaybackInput.mediaSeekPosition(positionMillis: Long, windowOffsetMillis: Long = 0): Long =
    (positionMillis - timelineOffsetMillis.coerceAtLeast(0) - windowOffsetMillis.coerceAtLeast(0)).coerceAtLeast(0)
