package org.viptv.app.components

import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal expect fun firstDownRequiresPrimaryMouseButton(): Boolean

// The pointer scope's own timeout leaves the awaiter set and throws Already resumed, so events go through a channel.
internal class PointerHoldStream {
    private val channel = Channel<PointerEvent>(Channel.UNLIMITED)
    private val holding = Channel<Unit>(Channel.CONFLATED)
    private var consuming = false
    private var pointersDown = false

    fun markHolding() { holding.trySend(Unit) }

    fun accept(event: PointerEvent) {
        if (holding.tryReceive().isSuccess) consuming = true
        if (consuming) {
            event.changes.forEach { it.consume() }
            if (event.changes.none { it.pressed }) consuming = false
        }
        channel.trySend(event)
    }

    private suspend fun next(): PointerEvent = channel.tryReceive().getOrNull() ?: channel.receive()

    private fun isDown(event: PointerEvent, change: PointerInputChange): Boolean {
        if (!change.pressed || change.previousPressed) return false
        if (firstDownRequiresPrimaryMouseButton() && event.changes.all { it.type == PointerType.Mouse } && !event.buttons.isPrimaryPressed) return false
        return true
    }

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
            val down = event.changes.firstOrNull { isDown(event, it) }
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
        fun process(event: PointerEvent): Boolean {
            pointersDown = event.changes.any { it.pressed }
            val next = remainingAfter(event, down.id, start, holdMillis, cancelled) ?: return false
            remaining = next
            return true
        }
        while (true) {
            var queued = channel.tryReceive().getOrNull()
            while (queued != null) {
                if (!process(queued)) return false
                queued = channel.tryReceive().getOrNull()
            }
            if (remaining <= 0) return true
            val event = withTimeoutOrNull(remaining) { channel.receive() }
            if (event == null) {
                var after = channel.tryReceive().getOrNull() ?: return true
                while (true) {
                    if (!process(after)) return false
                    after = channel.tryReceive().getOrNull() ?: break
                }
            } else if (!process(event)) return false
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
                stream.accept(awaitPointerEvent(pass))
            }
        }
    }
}
