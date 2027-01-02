package org.viptv.app.player

internal data class LiveJoin(val startMillis: Long?, val clockRestarted: Boolean, val action: String = "kept", val droppedMillis: Long = 0)

internal class LastLivePicture {
    private var ticks: Long? = null
    private var atMillis = 0L

    fun set(ticks: Long, atMillis: Long) { this.ticks = ticks; this.atMillis = atMillis }

    fun join(first: Long, nowMillis: Long): LiveJoin? {
        val start = ticksFrom(ticks ?: return null, first) / TICKS_PER_MILLI
        val restarted = start < -LONGEST_BACKLOG_MILLIS || start > nowMillis - atMillis + LONGEST_BACKLOG_MILLIS ||
            start < 0 && first < CLOCK_START_MILLIS * TICKS_PER_MILLI
        return LiveJoin(start.takeUnless { restarted }, restarted)
    }
}

internal fun ticksFrom(from: Long, to: Long): Long = (to - from + CLOCK_TICKS / 2).mod(CLOCK_TICKS) - CLOCK_TICKS / 2

internal const val TICKS_PER_MILLI = 90L
private const val CLOCK_TICKS = 1L shl 33
private const val LONGEST_BACKLOG_MILLIS = 120_000L
private const val CLOCK_START_MILLIS = 10_000L
