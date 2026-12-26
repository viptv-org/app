package org.viptv.app.player.mpv

private const val READING_MARGIN_SECONDS = 2.0

// After opening, mpv only ever raises `duration` to the last packet it has read.
internal class MpvLength {
    private var opened = false
    private var seconds: Double? = null

    fun of(duration: Double?, readTo: Double?, atEnd: Boolean): Double? {
        val ahead = duration != null && (readTo == null || duration > readTo + READING_MARGIN_SECONDS)
        if (atEnd) seconds = listOfNotNull(duration, readTo).maxOrNull()
        else if (!opened && ahead) seconds = duration
        opened = true
        return seconds
    }
}
