package org.viptv.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import org.viptv.app.components.frameDelay

internal const val IdlePlayerCloseMillis = 30 * 60_000L
internal const val IdlePlayerClosedNotice = "Closed after 30 minutes paused"
internal const val IdlePlayerInactiveNotice = "Closed after 30 minutes without activity"

class PlayerIdle(private val now: () -> Long) {
    internal var inputs by mutableIntStateOf(0)
        private set
    internal var buffering by mutableStateOf(false)
    private var since: Long? = null

    fun input() { inputs++; if (since != null) since = now() }

    internal fun idleFromNow() { since = now() }

    internal fun moving() { since = null }

    internal fun leftAt() { if (since == null) since = now() }

    internal fun expired(): Boolean = since?.let { now() - it >= IdlePlayerCloseMillis } == true

    internal fun closed() { since = null; buffering = false }
}

@Composable
internal fun IdlePlayerClose(idle: PlayerIdle, paused: Boolean, presented: Boolean, failed: Boolean, close: () -> Unit) {
    val closeNow by rememberUpdatedState(close)
    val waiting = paused || idle.buffering || !presented || failed
    LaunchedEffect(waiting, idle.inputs) {
        if (!waiting) { idle.moving(); return@LaunchedEffect }
        idle.idleFromNow()
        frameDelay(IdlePlayerCloseMillis)
        closeNow()
    }
}
