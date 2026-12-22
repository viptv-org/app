package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope

@Composable
internal fun Modifier.secondaryClickMenu(enabled: Boolean, onMenu: (IntOffset) -> Unit): Modifier {
    val current = rememberUpdatedState(onMenu)
    if (!enabled) return this
    return pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                if (event.type != PointerEventType.Press || !event.buttons.isSecondaryPressed) continue
                val change = event.changes.firstOrNull() ?: continue
                current.value(IntOffset(change.position.x.roundToInt(), change.position.y.roundToInt()))
                change.consume()
            }
        }
    }
}

// Inner to the click, so the hold sees the press first and consumes the release it belongs to.
@Composable
internal fun Modifier.holdMenu(enabled: Boolean, onHold: (IntOffset) -> Unit): Modifier {
    val current = rememberUpdatedState(onHold)
    if (!enabled) return this
    return pointerInput(Unit) {
        val slop = viewConfiguration.touchSlop
        val timeout = viewConfiguration.longPressTimeoutMillis
        coroutineScope {
            val stream = PointerHoldStream()
            launchPointerEvents(this, PointerEventPass.Main, stream)
            while (true) {
                val down = stream.awaitDown()
                stream.consumeAll = false
                val at = down.position
                val held = stream.awaitHold(down, timeout) { (it.position - at).getDistance() > slop }
                if (held) {
                    stream.consumeAll = true
                    current.value(IntOffset(at.x.roundToInt(), at.y.roundToInt()))
                }
                stream.awaitUp()
                stream.consumeAll = false
            }
        }
    }
}
