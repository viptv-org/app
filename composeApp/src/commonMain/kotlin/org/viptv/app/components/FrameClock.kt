package org.viptv.app.components

import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

// A visible timeout counts the frames the viewer is shown: delay() runs on the dispatcher's clock, which no scene renders.
internal suspend fun frameDelay(millis: Long) = countFrames(millis) {}

// Every awaited frame redraws the window, so a page at rest sleeps between the frames it counts.
internal suspend fun restingFrameDelay(millis: Long) = countFrames(millis) { left -> delay(minOf(left, 500)) }

private suspend inline fun countFrames(millis: Long, rest: (leftMillis: Long) -> Unit) {
    var remaining = millis * 1_000_000L
    var last = withFrameNanos { it }
    while (remaining > 0) {
        rest(remaining / 1_000_000L + 1)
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
