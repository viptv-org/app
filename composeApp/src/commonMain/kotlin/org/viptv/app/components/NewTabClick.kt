package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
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
        awaitPointerEventScope {
            while (true) {
                val press = awaitPointerEvent(PointerEventPass.Initial)
                if (press.type != PointerEventType.Press || !press.asksForNewTab()) continue
                press.changes.forEach { it.consume() }
                do {
                    val next = awaitPointerEvent(PointerEventPass.Initial)
                    next.changes.forEach { it.consume() }
                } while (next.type != PointerEventType.Release)
                open(target.value)
            }
        }
    }
}
