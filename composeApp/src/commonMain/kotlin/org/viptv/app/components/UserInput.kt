package org.viptv.app.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MenuDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner

val LocalUserInput = staticCompositionLocalOf<() -> Unit> { {} }

@Composable
internal fun Modifier.reportsInput(report: () -> Unit): Modifier {
    val release = LocalTvHoldRelease.current
    return onPreviewKeyEvent {
        if (it.type == KeyEventType.KeyDown) report()
        release?.consumes(it) == true
    }
        .pointerInput(report) {
            awaitPointerEventScope {
                while (true) {
                    val type = awaitPointerEvent(PointerEventPass.Initial).type
                    if (type == PointerEventType.Press || type == PointerEventType.Scroll) report()
                }
            }
        }
}

internal fun Modifier.reportsUserInput(): Modifier = composed { reportsInput(LocalUserInput.current) }

@Composable
fun UserInputRoot(report: () -> Unit, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalUserInput provides report, LocalTvHoldRelease provides remember { TvHoldRelease() }) {
        Box(Modifier.fillMaxSize().reportsInput(report), propagateMinConstraints = true) { content() }
    }
}

// A popup or dialog is its own window: the root never sees its input or Back, so every one goes through these.
@Composable
internal fun InputPopup(onDismissRequest: () -> Unit, properties: PopupProperties = PopupProperties(focusable = true),
    alignment: Alignment = Alignment.TopStart, offset: IntOffset = IntOffset.Zero, dismissOnKeyUp: Boolean = false, content: @Composable () -> Unit) {
    TakesInput(properties.focusable) {
        Popup(alignment = alignment, offset = offset, onDismissRequest = onDismissRequest, properties = properties) {
            PopupContent(onDismissRequest, properties.focusable, dismissOnKeyUp, content)
        }
    }
}

@Composable
internal fun InputPopup(popupPositionProvider: PopupPositionProvider, onDismissRequest: () -> Unit,
    properties: PopupProperties = PopupProperties(focusable = true), dismissOnKeyUp: Boolean = false, content: @Composable () -> Unit) {
    TakesInput(properties.focusable) {
        Popup(popupPositionProvider = popupPositionProvider, onDismissRequest = onDismissRequest, properties = properties) {
            PopupContent(onDismissRequest, properties.focusable, dismissOnKeyUp, content)
        }
    }
}

@Composable
private fun TakesInput(takesInput: Boolean, window: @Composable () -> Unit) =
    TakesRemote(takesInput) { TakesBack(takesInput) { ClosesSafely(window) } }

@Composable
private fun TakesDialogInput(window: @Composable () -> Unit) = TakesRemote { ClosesSafely(window) }

// Off Android, Compose gives Back to every popup on screen: a label, or a menu that is already closing, would swallow it.
@Composable
private fun TakesBack(takesBack: Boolean, window: @Composable () -> Unit) {
    val nowhere = rememberNavigationEventDispatcherOwner(parent = null)
    CompositionLocalProvider(*(if (takesBack) emptyArray<ProvidedValue<*>>() else arrayOf<ProvidedValue<*>>(LocalNavigationEventDispatcherOwner provides nowhere)), content = window)
}

@Composable
private fun PopupContent(dismiss: () -> Unit, focusable: Boolean, dismissOnKeyUp: Boolean, content: @Composable () -> Unit) {
    WindowInUse(focusable)
    PopupTouches(dismiss.takeIf { focusable })
    WindowContent(Modifier.closesOnBack(focusable, dismissOnKeyUp = dismissOnKeyUp, close = dismiss), content)
}

@Composable
internal fun InputMenu(expanded: Boolean, onDismissRequest: () -> Unit, modifier: Modifier = Modifier,
    shape: Shape = MenuDefaults.shape, containerColor: Color = MenuDefaults.containerColor, content: @Composable ColumnScope.() -> Unit) {
    val focusVisibility = LocalKeyboardFocusVisible.current
    WindowInUse(expanded)
    TakesInput(expanded) {
        DropdownMenu(expanded, onDismissRequest,
            modifier.closesOnBack(expanded, close = onDismissRequest).reportsUserInput().observeKeyboardFocusVisibility(focusVisibility),
            shape = shape, containerColor = containerColor) {
            PopupTouches(onDismissRequest)
            content()
        }
    }
}

@Composable
internal fun InputDialog(onDismissRequest: () -> Unit, properties: DialogProperties = DialogProperties(), isPage: Boolean = false,
    content: @Composable () -> Unit) {
    WindowInUse()
    TakesDialogInput {
        Dialog(onDismissRequest = onDismissRequest, properties = properties) {
            WindowContent(Modifier.closesOnBack(properties.dismissOnBackPress, isPage, close = onDismissRequest), content)
        }
    }
}

@Composable
internal fun InputAlertDialog(onDismissRequest: () -> Unit, confirmButton: @Composable () -> Unit, modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null, title: @Composable (() -> Unit)? = null, text: @Composable (() -> Unit)? = null,
    shape: Shape = AlertDialogDefaults.shape, containerColor: Color = AlertDialogDefaults.containerColor) {
    val focusVisibility = LocalKeyboardFocusVisible.current
    WindowInUse()
    TakesDialogInput {
        AlertDialog(onDismissRequest, confirmButton,
            modifier.closesOnBack(close = onDismissRequest).reportsUserInput().observeKeyboardFocusVisibility(focusVisibility),
            dismissButton, title = title, text = text, shape = shape, containerColor = containerColor)
    }
}

@Composable
private fun WindowContent(modifier: Modifier, content: @Composable () -> Unit) {
    Box(modifier.reportsInput(LocalUserInput.current).observeKeyboardFocusVisibility(LocalKeyboardFocusVisible.current),
        propagateMinConstraints = true) { content() }
}
