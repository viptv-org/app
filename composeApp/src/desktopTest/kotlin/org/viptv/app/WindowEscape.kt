package org.viptv.app

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.navigationevent.NavigationEventDispatcher
import org.viptv.app.components.back

/** A real window sends Escape on to its dispatcher when nothing in the scene took the key down. */
@OptIn(InternalComposeUiApi::class)
internal fun ImageComposeScene.pressEscapeInWindow(window: NavigationEventDispatcher, whileHeld: () -> Unit) {
    if (!sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyDown))) window.back()
    whileHeld()
    sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyUp))
}
