package org.viptv.app.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.withTimeoutOrNull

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
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            gate.held = false
            val ended = withTimeoutOrNull(holdMillis) { waitForUpOrCancellation(PointerEventPass.Initial); true }
            if (ended != null) return@awaitEachGesture
            gate.held = true
            start()
            var releasedInside = false
            try {
                var inside = true
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.any { it.isOutOfBounds(size, extendedTouchPadding) }) inside = false
                } while (event.changes.any { it.pressed })
                releasedInside = inside
            } finally {
                if (!releasedInside) gate.held = false
                end()
            }
        }
    }.pointerClickable(onClickLabel = onClickLabel, role = Role.Button, shape = shape, hover = hover) {
        if (gate.held) gate.held = false else onClick()
    }
}
