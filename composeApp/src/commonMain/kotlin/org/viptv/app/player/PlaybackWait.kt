package org.viptv.app.player

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

internal const val PLAYBACK_WAIT_LIMIT_MILLIS = 120_000L
internal const val PLAYBACK_WAIT_NOTICE_MILLIS = 10_000L

enum class PlaybackWaitNotice(val text: String) {
    Loading("Still loading, slower than usual."),
    Device("This device needs a little longer."),
}

internal enum class PlaybackWaitEnd(val operation: String, val device: Boolean = false) {
    Unknown("stall_window"),
    NoData("stall_no_data"),
    SlowData("stall_slow_data"),
    NoFrames("stall_no_frames", device = true),
    NoMovement("stall_no_movement", device = true),
    NoAnswer("stall_no_answer", device = true),
}

internal const val PLAYBACK_FED_MILLIS = 5_000L
internal const val PLAYER_SILENT_MILLIS = 5_000L

internal fun bufferedWork(ranges: List<BufferedRange>, positionMillis: Long): PlayerFact.Working {
    val end = ranges.firstOrNull { positionMillis in it.startMillis..it.endMillis }?.endMillis ?: positionMillis
    return PlayerFact.Working(ranges.sumOf { it.endMillis - it.startMillis }, null, fed = end - positionMillis >= PLAYBACK_FED_MILLIS)
}

internal class PlaybackWait {
    private var first: PlayerFact.Working? = null
    private var last: PlayerFact.Working? = null
    private var loading = false
    private val work = Channel<Unit>(Channel.CONFLATED)

    var overdue = false
    private var decoding = false
    private val silent: Boolean get() = last?.silent == true
    val heldByDevice: Boolean get() = last?.fed == true || silent
    val notice: PlaybackWaitNotice? get() = when {
        !overdue -> null
        heldByDevice -> PlaybackWaitNotice.Device
        loading -> PlaybackWaitNotice.Loading
        else -> null
    }
    val detail: String? get() = last?.let { now ->
        listOfNotNull("fed=${now.fed}", now.decoded?.let { "frames=${it - (first?.decoded ?: it)}" }, "loaded=$loading",
            "silent=${now.silentMillis}".takeIf { silent }).joinToString(";")
    }

    fun observe(fact: PlayerFact.Working) {
        val before = last
        last = fact
        if (before == null) { first = fact; return }
        val loaded = fact.loaded != before.loaded
        val decoded = fact.decoded != before.decoded
        loading = loading || loaded
        decoding = decoding || decoded
        if (decoded || before.silent && !fact.silent || loaded && !(before.fed && fact.fed)) work.trySend(Unit)
    }

    private val PlayerFact.Working.silent get() = silentMillis >= PLAYER_SILENT_MILLIS

    suspend fun end(windowMillis: Long, limitMillis: Long = PLAYBACK_WAIT_LIMIT_MILLIS): PlaybackWaitEnd {
        val quiet = withTimeoutOrNull(limitMillis) {
            while (withTimeoutOrNull(windowMillis) { work.receive() } != null) Unit
            true
        } ?: false
        return when {
            last == null -> PlaybackWaitEnd.Unknown
            silent -> PlaybackWaitEnd.NoAnswer
            !heldByDevice -> if (quiet) PlaybackWaitEnd.NoData else PlaybackWaitEnd.SlowData
            decoding || last?.decoded == null -> PlaybackWaitEnd.NoMovement
            else -> PlaybackWaitEnd.NoFrames
        }
    }
}
