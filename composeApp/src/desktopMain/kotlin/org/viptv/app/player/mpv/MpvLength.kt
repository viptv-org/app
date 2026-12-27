package org.viptv.app.player.mpv

import org.viptv.app.player.BUFFER_PAST_MILLIS

private const val AHEAD_OF_READING_SECONDS = 10.0

// After opening, mpv only ever raises `duration` to the last packet it has read.
internal class MpvLength {
    private var opened = false
    private var listed: Double? = null
    private var seconds: Double? = null
    var reading: Double? = null
        private set

    fun of(duration: Double?, readTo: Double?, atEnd: Boolean): Double? {
        val known = seconds
        if (!opened) listed = duration
        reading = listOfNotNull(readTo, duration?.takeIf { it > (listed ?: 0.0) }).maxOrNull()
        seconds = when {
            atEnd -> listOfNotNull(duration, readTo).maxOrNull()
            !opened -> duration?.takeIf { it > (readTo ?: 0.0) + AHEAD_OF_READING_SECONDS }
            known != null && duration != null && duration > known + BUFFER_PAST_MILLIS / 1_000 -> null
            else -> known
        }
        opened = true
        return seconds
    }
}
