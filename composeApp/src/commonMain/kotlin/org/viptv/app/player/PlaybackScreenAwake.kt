package org.viptv.app.player

import androidx.compose.runtime.Composable

internal fun playbackKeepsScreenAwake(
    hasSurface: Boolean,
    paused: Boolean,
    ended: Boolean,
    stopped: Boolean,
): Boolean = hasSurface && !paused && !ended && !stopped

@Composable
internal expect fun PlaybackScreenAwake(active: Boolean)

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
