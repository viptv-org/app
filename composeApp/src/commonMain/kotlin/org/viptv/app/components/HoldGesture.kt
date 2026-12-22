package org.viptv.app.components

import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

// The pointer scope's own timeout leaves the awaiter set and throws Already resumed, so events go through a channel.
internal class PointerHoldStream {
    private val channel = Channel<PointerEvent>(Channel.UNLIMITED)
    @Volatile var consumeAll = false
    private var pointersDown = false

    fun offer(event: PointerEvent) { channel.trySend(event) }

    private suspend fun next(): PointerEvent = channel.tryReceive().getOrNull() ?: channel.receive()

    private fun remainingAfter(
        event: PointerEvent,
        id: PointerId,
        start: Long,
        holdMillis: Long,
        cancelled: (PointerInputChange) -> Boolean,
    ): Long? {
        val change = event.changes.firstOrNull { it.id == id } ?: return null
        if (!change.pressed || cancelled(change)) return null
        return holdMillis - (change.uptimeMillis - start).coerceAtLeast(0)
    }

    suspend fun awaitDown(): PointerInputChange {
        while (true) {
            val event = next()
            pointersDown = event.changes.any { it.pressed }
            val down = event.changes.firstOrNull { it.pressed && !it.previousPressed }
            if (down != null) return down
        }
    }

    suspend fun awaitHold(
        down: PointerInputChange,
        holdMillis: Long,
        cancelled: (PointerInputChange) -> Boolean,
    ): Boolean {
        val start = down.uptimeMillis
        var remaining = holdMillis
        while (true) {
            if (remaining <= 0) return true
            val event = withTimeoutOrNull(remaining) { channel.receive() }
            if (event == null) {
                val queued = channel.tryReceive().getOrNull() ?: return true
                pointersDown = queued.changes.any { it.pressed }
                remaining = remainingAfter(queued, down.id, start, holdMillis, cancelled) ?: return false
            } else {
                pointersDown = event.changes.any { it.pressed }
                remaining = remainingAfter(event, down.id, start, holdMillis, cancelled) ?: return false
            }
        }
    }

    suspend fun awaitUp(onEvent: (PointerEvent) -> Unit = {}) {
        while (pointersDown) {
            val event = next()
            pointersDown = event.changes.any { it.pressed }
            onEvent(event)
        }
    }
}

internal fun PointerInputScope.launchPointerEvents(
    owner: CoroutineScope,
    pass: PointerEventPass,
    stream: PointerHoldStream,
): Job {
    val input = this
    return owner.launch(start = CoroutineStart.UNDISPATCHED) {
        input.awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(pass)
                if (stream.consumeAll) event.changes.forEach { it.consume() }
                stream.offer(event)
            }
        }
    }
}
