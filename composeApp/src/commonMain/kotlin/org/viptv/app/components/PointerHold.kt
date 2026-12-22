package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.coroutineScope

internal const val PointerHoldMillis = 220L

private class HoldGate { var held = false }

@Composable
fun Modifier.pointerHoldable(
    onClickLabel: String,
    shape: Shape,
    hover: Color? = HoverFill.wash,
    holdMillis: Long = PointerHoldMillis,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit,
    onClick: () -> Unit,
): Modifier {
    val gate = remember { HoldGate() }
    val start by rememberUpdatedState(onHoldStart)
    val end by rememberUpdatedState(onHoldEnd)
    return pointerInput(gate, holdMillis) {
        val outOfBounds: (PointerInputChange) -> Boolean = { it.isOutOfBounds(size, extendedTouchPadding) }
        coroutineScope {
            val stream = PointerHoldStream()
            launchPointerEvents(this, PointerEventPass.Final, stream)
            while (true) {
                val down = stream.awaitDown()
                gate.held = false
                val held = stream.awaitHold(down, holdMillis) { it.isConsumed || outOfBounds(it) }
                if (!held) {
                    stream.awaitUp()
                    continue
                }
                gate.held = true
                start()
                var releasedInside = false
                try {
                    var inside = true
                    stream.awaitUp { event ->
                        if (event.changes.any(outOfBounds)) inside = false
                    }
                    releasedInside = inside
                } finally {
                    if (!releasedInside) gate.held = false
                    end()
                }
            }
        }
    }.pointerClickable(onClickLabel = onClickLabel, role = Role.Button, shape = shape, hover = hover) {
        if (gate.held) gate.held = false else onClick()
    }
}
