package org.viptv.app.player.mpv

private const val AHEAD_OF_READING_SECONDS = 10.0
private const val PASSED_BY_READING_SECONDS = 60.0

// After opening, mpv only ever raises `duration` to the last packet it has read.
internal class MpvLength {
    private var opened = false
    private var seconds: Double? = null

    fun of(duration: Double?, readTo: Double?, atEnd: Boolean): Double? {
        val known = seconds
        seconds = when {
            atEnd -> listOfNotNull(duration, readTo).maxOrNull()
            !opened -> duration?.takeIf { it > (readTo ?: 0.0) + AHEAD_OF_READING_SECONDS }
            known != null && duration != null && duration > known + PASSED_BY_READING_SECONDS -> null
            else -> known
        }
        opened = true
        return seconds
    }
}
