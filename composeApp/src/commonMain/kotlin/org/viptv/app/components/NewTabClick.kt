package org.viptv.app.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import org.viptv.engine.wire.Card

val LocalOpenTitleInNewTab = staticCompositionLocalOf<((Card) -> Unit)?> { null }

internal fun PointerEvent.asksForNewTab(): Boolean = buttons.isTertiaryPressed ||
    (buttons.isPrimaryPressed && (keyboardModifiers.isCtrlPressed || keyboardModifiers.isMetaPressed))

// Outer to the click, so a new-tab press never also opens the title in place.
@Composable
internal fun Modifier.titleNewTabClick(card: Card): Modifier {
    val open = LocalOpenTitleInNewTab.current ?: return this
    val target = rememberUpdatedState(card)
    return pointerInput(open) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!currentEvent.asksForNewTab()) return@awaitEachGesture
            down.consume()
            val up = waitForUpOrCancellation(PointerEventPass.Initial) ?: return@awaitEachGesture
            up.consume()
            open(target.value)
        }
    }
}
