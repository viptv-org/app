package org.viptv.app.features.player

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val InitialRepeatMillis = 400L
private const val RepeatMillis = 100L

internal suspend fun repeatPlayerInput(action: (heldMillis: Long) -> Unit) {
    val started = withFrameNanos { it }
    var next = InitialRepeatMillis
    while (currentCoroutineContext().isActive) {
        val elapsed = (withFrameNanos { it } - started) / 1_000_000
        if (elapsed >= next) {
            action(elapsed)
            next = InitialRepeatMillis + ((elapsed - InitialRepeatMillis) / RepeatMillis + 1) * RepeatMillis
        }
    }
}

@Composable
internal fun Modifier.repeatPlayerRows(bubbleAtBoundary: Boolean = false): Modifier {
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var held by remember { mutableStateOf<Key?>(null) }
    var repeat by remember { mutableStateOf<Job?>(null) }
    fun stop() {
        held = null
        repeat?.cancel()
        repeat = null
    }
    return onFocusChanged { if (!it.hasFocus) stop() }.onPreviewKeyEvent { event ->
        val direction = when (event.key) {
            Key.DirectionUp -> FocusDirection.Up
            Key.DirectionDown -> FocusDirection.Down
            else -> return@onPreviewKeyEvent false
        }
        if (event.type == KeyEventType.KeyUp) {
            if (event.key == held) stop()
        } else if (event.type == KeyEventType.KeyDown && held != event.key) {
            stop()
            held = event.key
            val moved = focus.moveFocus(direction)
            if (!moved && bubbleAtBoundary) return@onPreviewKeyEvent false
            if (held == event.key) repeat = scope.launch { repeatPlayerInput { focus.moveFocus(direction) } }
        }
        true
    }
}
