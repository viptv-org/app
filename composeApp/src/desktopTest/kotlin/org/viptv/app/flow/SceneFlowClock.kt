package org.viptv.app.flow

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

internal class SceneFlowClock : FlowClock {
    private class Sleeper(val atMillis: Long, val continuation: CancellableContinuation<Unit>)

    private var firstFrameNanos: Long? = null
    private var now = 0L
    private val sleepers = mutableListOf<Sleeper>()

    override fun nowMillis(): Long = now

    override suspend fun sleep(millis: Long) {
        if (millis <= 0) return
        suspendCancellableCoroutine { continuation ->
            val sleeper = Sleeper(now + millis, continuation)
            sleepers += sleeper
            continuation.invokeOnCancellation { sleepers -= sleeper }
        }
    }

    fun frame(frameNanos: Long) {
        val first = firstFrameNanos ?: frameNanos.also { firstFrameNanos = it }
        now = (frameNanos - first) / 1_000_000
        while (true) {
            val due = sleepers.filter { it.atMillis <= now }.minByOrNull { it.atMillis } ?: return
            sleepers -= due
            due.continuation.resume(Unit)
        }
    }

    @Composable
    fun Drive() {
        LaunchedEffect(this) { while (true) frame(withFrameNanos { it }) }
    }
}
