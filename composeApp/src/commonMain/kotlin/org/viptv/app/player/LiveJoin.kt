package org.viptv.app.player

internal data class LiveJoin(val startMillis: Long?, val clockRestarted: Boolean, val action: LiveJoinAction = LiveJoinAction.Kept,
    val droppedMillis: Long = 0, val missingMillis: Long = 0)

internal enum class LiveJoinAction(val word: String) { Kept("kept"), Dropped("dropped"), NoMatch("no_match"), OnlyOld("only_old"), TooLate("too_late") }

internal data class LiveUnit(val ticks: Long, val print: Long)

internal class LastLivePicture {
    var ticks: Long? = null
        private set
    var pictures = false
        private set
    private var units = emptyList<LiveUnit>()
    private var atMillis = 0L
    @kotlin.concurrent.Volatile var playsAsItComes = false

    fun set(ticks: Long, atMillis: Long, pictures: Boolean = false, units: List<LiveUnit> = emptyList()) {
        this.ticks = ticks; this.atMillis = atMillis; this.pictures = pictures; this.units = units
    }

    fun shownOnce(): Map<Long, Long> = ticks.let { last ->
        if (last == null) emptyMap() else units.groupBy { it.print }.values.mapNotNull { same -> same.singleOrNull()?.takeIf { ticksFrom(last, it.ticks) <= 0 } }
            .associate { it.print to it.ticks }
    }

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
