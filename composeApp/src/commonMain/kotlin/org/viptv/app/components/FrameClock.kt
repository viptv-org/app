package org.viptv.app.components

import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

// A visible timeout counts the frames the viewer is shown: delay() runs on the dispatcher's clock, which no scene renders.
internal suspend fun frameDelay(millis: Long) {
    var remaining = millis * 1_000_000L
    var last = withFrameNanos { it }
    while (remaining > 0) {
        val now = withFrameNanos { it }
        remaining -= (now - last).coerceAtLeast(0)
        last = now
    }
}

internal suspend fun <T> withFrameTimeoutOrNull(millis: Long, block: suspend CoroutineScope.() -> T): T? = coroutineScope {
    val work = async(start = CoroutineStart.UNDISPATCHED) { block() }
    val timer = launch(start = CoroutineStart.UNDISPATCHED) { frameDelay(millis); work.cancel() }
    try { work.await() } catch (cancelled: CancellationException) { ensureActive(); null } finally { timer.cancel() }
}
