package org.viptv.app.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

internal interface PlaybackAwakeBackend {
    fun acquire()
    fun release()
}

internal fun playbackKeepsDisplayAwake(paused: Boolean, status: String): Boolean =
    !paused && (status == "Playing" || status == "Buffering")

internal fun playbackKeepsScreenAwake(
    hasSurface: Boolean,
    paused: Boolean,
    ended: Boolean,
    stopped: Boolean,
): Boolean = hasSurface && !paused && !ended && !stopped

internal class PlaybackKeepAwake(private val backend: PlaybackAwakeBackend) {
    private val lock = SynchronizedObject()
    private val holders = mutableSetOf<Any>()

    fun hold(holder: Any) {
        synchronized(lock) {
            if (!holders.add(holder)) return
            if (holders.size == 1) runCatching { backend.acquire() }
        }
    }

    fun release(holder: Any) {
        synchronized(lock) {
            if (!holders.remove(holder)) return
            if (holders.isEmpty()) runCatching { backend.release() }
        }
    }

    fun releaseAll() {
        synchronized(lock) {
            if (holders.isEmpty()) return
            holders.clear()
            runCatching { backend.release() }
        }
    }
}

internal object NoopPlaybackAwakeBackend : PlaybackAwakeBackend {
    override fun acquire() = Unit
    override fun release() = Unit
}

internal class KeepAwakeState(
    private val original: Boolean,
    private val write: (Boolean) -> Unit,
) {
    private var holders = 0
    private var foreground = true
    private var applied = original

    val held: Boolean get() = holders > 0

    fun acquire() {
        holders++
        update()
    }

    fun release() {
        if (holders == 0) return
        holders--
        update()
    }

    fun foreground(active: Boolean) {
        foreground = active
        update()
    }

    private fun update() {
        val wanted = if (holders > 0 && foreground) true else original
        if (wanted == applied) return
        applied = wanted
        write(wanted)
    }
}

internal expect fun playbackAwakeKeeper(): PlaybackKeepAwake

@Composable
internal fun KeepDisplayAwake(playing: Boolean) {
    val holder = remember { Any() }
    DisposableEffect(holder) { onDispose { playbackAwakeKeeper().release(holder) } }
    LaunchedEffect(holder, playing) {
        if (playing) playbackAwakeKeeper().hold(holder) else playbackAwakeKeeper().release(holder)
    }
}
