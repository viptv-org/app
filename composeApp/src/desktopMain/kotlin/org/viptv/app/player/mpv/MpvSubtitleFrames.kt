package org.viptv.app.player.mpv

import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.viptv.app.player.OFFSET_LIMIT_US

internal fun needsMpvFrame(videoChanged: Boolean, surfaceChanged: Boolean, requested: Long, rendered: Long): Boolean =
    videoChanged || surfaceChanged || requested != rendered

// mpv stores sub-delay as a float and reports 32.1 seconds as 32.099998.
internal fun mpvDelayMatches(seconds: Double, actual: Double?): Boolean =
    actual != null && abs(actual - seconds) <= 0.00001

internal fun selectBufferedSubtitle(id: Int, bufferedSeconds: Double?, previous: String?, write: (String, String) -> Unit) {
    val ahead = bufferedSeconds?.takeIf { it.isFinite() && it > 0 }?.coerceAtMost(OFFSET_LIMIT_US / 1_000_000.0)
    if (ahead == null || previous == null) return write("sid", id.toString())
    // While paused, mpv reads embedded cues up to the subtitle clock only when it selects the track.
    write("sub-delay", (-ahead).toString())
    try {
        write("sid", id.toString())
    } finally {
        write("sub-delay", previous)
    }
}

internal class MpvSubtitleFrames(private val redraw: () -> Unit) {
    private val issued = AtomicLong()
    private val displayed = MutableStateFlow(0L)
    @Volatile private var ready = 0L
    val requested: Long get() = issued.get()
    val writing: Boolean get() = requested != ready

    suspend fun refresh(write: suspend () -> Unit = {}) {
        val revision = issued.incrementAndGet()
        try {
            write()
        } finally {
            if (revision == requested) {
                ready = revision
                redraw()
            }
        }
        checkNotNull(withTimeoutOrNull(1_500) { displayed.first { it >= revision } })
    }

    fun drawn(revision: Long) {
        if (revision > displayed.value) displayed.value = revision
    }
}
