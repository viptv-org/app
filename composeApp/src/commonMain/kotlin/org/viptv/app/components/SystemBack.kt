package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventHistory
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState

internal class OpenPanel : NavigationEventInfo()
internal data object OpenPage : NavigationEventInfo()

// Compose's own dialogs and menus register here with an info of their own, so only a page is named.
internal fun NavigationEventHistory.openPanel(): NavigationEventInfo? = mergedHistory.getOrNull(currentIndex).takeIf { it != OpenPage }

// Keys go through the dispatcher too: an outer panel sees them first, and only the dispatcher knows which panel is on top.
internal fun Modifier.closesOnBack(enabled: Boolean = true, isPage: Boolean = false, dismissOnKeyUp: Boolean = false, close: () -> Unit): Modifier = composed {
    // An Android popup that gives up focus while it leaves has no dispatcher.
    val dispatcher = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
    if (dispatcher == null && !dismissOnKeyUp) return@composed this
    if (dispatcher != null) TakesSystemBack(remember(isPage) { if (isPage) OpenPage else OpenPanel() }, enabled, close)
    onPreviewKeyEvent { event ->
        if (!enabled || event.key != Key.Back && event.key != Key.Escape) false
        else {
            val closeOn = if (dismissOnKeyUp) KeyEventType.KeyUp else KeyEventType.KeyDown
            if (event.type == closeOn) if (dispatcher != null) dispatcher.back() else close()
            true
        }
    }
}

@Composable
internal fun TakesSystemBack(info: NavigationEventInfo, enabled: Boolean, back: () -> Unit) {
    val keyboardShown by rememberUpdatedState(keyboardShown())
    val keyboard = LocalSoftwareKeyboardController.current
    NavigationBackHandler(rememberNavigationEventState(info), isBackEnabled = enabled,
        onBackCompleted = { if (keyboardShown && keyboard != null) keyboard.hide() else back() })
}

internal fun NavigationEventDispatcher.back() {
    val input = DirectNavigationEventInput()
    addInput(input)
    input.backCompleted()
    removeInput(input)
}
