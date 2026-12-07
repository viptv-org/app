package org.viptv.app.components

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager

internal class KeyboardFocusVisibility(
    val alwaysVisible: Boolean = false,
    initialVisible: Boolean = true,
) {
    private var active by mutableStateOf(alwaysVisible || initialVisible)

    val visible: Boolean
        get() = alwaysVisible || active

    fun onPointerPress() {
        if (!alwaysVisible) active = false
    }

    fun onKeyboardNavigation() {
        if (!alwaysVisible) active = true
    }
}

private val AlwaysVisibleFocus = KeyboardFocusVisibility(alwaysVisible = true)

internal val LocalKeyboardFocusVisible = staticCompositionLocalOf<KeyboardFocusVisibility> { AlwaysVisibleFocus }

private val LocalKeyboardFocusRootProvided = staticCompositionLocalOf { false }

@Composable
internal fun isKeyboardFocusVisible(): Boolean = LocalKeyboardFocusVisible.current.visible

private fun isFocusNavigationKey(key: Key): Boolean = when (key) {
    Key.Tab,
    Key.DirectionUp,
    Key.DirectionDown,
    Key.DirectionLeft,
    Key.DirectionRight,
    Key.DirectionCenter,
    Key.MoveHome,
    Key.MoveEnd,
    Key.PageUp,
    Key.PageDown -> true
    else -> false
}

internal fun Modifier.observeKeyboardFocusVisibility(visibility: KeyboardFocusVisibility): Modifier =
    if (visibility.alwaysVisible) this
    else onPreviewKeyEvent { event ->
        if (isFocusNavigationKey(event.key)) visibility.onKeyboardNavigation()
        false
    }.pointerInput(visibility) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press) visibility.onPointerPress()
            }
        }
    }

@Composable
internal fun KeyboardFocusVisibilityRoot(alwaysVisible: Boolean, content: @Composable () -> Unit) {
    val existing = LocalKeyboardFocusVisible.current
    if (LocalKeyboardFocusRootProvided.current && existing.alwaysVisible == alwaysVisible) {
        content()
        return
    }
    if (alwaysVisible) {
        CompositionLocalProvider(
            LocalKeyboardFocusVisible provides AlwaysVisibleFocus,
            LocalKeyboardFocusRootProvided provides true,
            content = content,
        )
        return
    }
    val initial = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val visibility = remember { KeyboardFocusVisibility(alwaysVisible = false, initialVisible = initial) }
    CompositionLocalProvider(
        LocalKeyboardFocusVisible provides visibility,
        LocalKeyboardFocusRootProvided provides true,
    ) {
        Box(Modifier.observeKeyboardFocusVisibility(visibility), propagateMinConstraints = true) {
            content()
        }
    }
}
