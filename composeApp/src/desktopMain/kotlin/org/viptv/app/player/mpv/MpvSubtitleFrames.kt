package org.viptv.app.player.mpv

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal fun needsMpvFrame(videoChanged: Boolean, surfaceChanged: Boolean, requested: Long, rendered: Long): Boolean =
    videoChanged || surfaceChanged || requested != rendered

internal class MpvSubtitleFrames(private val redraw: () -> Unit) {
    private val issued = AtomicLong()
    private val displayed = MutableStateFlow(0L)
    val requested: Long get() = issued.get()

    suspend fun refresh() {
        val revision = issued.incrementAndGet()
        redraw()
        checkNotNull(withTimeoutOrNull(1_500) { displayed.first { it >= revision } })
    }

    fun drawn(revision: Long) {
        if (revision > displayed.value) displayed.value = revision
    }
}
