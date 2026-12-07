package org.viptv.app.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

val LocalUserInput = staticCompositionLocalOf<() -> Unit> { {} }

internal fun Modifier.reportsInput(report: () -> Unit): Modifier =
    onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) report(); false }
        .pointerInput(report) {
            awaitPointerEventScope {
                while (true) {
                    val type = awaitPointerEvent(PointerEventPass.Initial).type
                    if (type == PointerEventType.Press || type == PointerEventType.Scroll) report()
                }
            }
        }

internal fun Modifier.reportsUserInput(): Modifier = composed { reportsInput(LocalUserInput.current) }

@Composable
fun UserInputRoot(report: () -> Unit, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalUserInput provides report) {
        Box(Modifier.fillMaxSize().reportsInput(report), propagateMinConstraints = true) { content() }
    }
}

// A popup or dialog is its own window: the root never sees its events, so every one goes through these.
@Composable
internal fun InputPopup(onDismissRequest: () -> Unit, properties: PopupProperties = PopupProperties(focusable = true),
    alignment: Alignment = Alignment.TopStart, content: @Composable () -> Unit) {
    val report = LocalUserInput.current
    val focusVisibility = LocalKeyboardFocusVisible.current
    Popup(alignment = alignment, onDismissRequest = onDismissRequest, properties = properties) {
        Box(Modifier.reportsInput(report).observeKeyboardFocusVisibility(focusVisibility), propagateMinConstraints = true) { content() }
    }
}

@Composable
internal fun InputPopup(popupPositionProvider: PopupPositionProvider, onDismissRequest: () -> Unit,
    properties: PopupProperties = PopupProperties(focusable = true), content: @Composable () -> Unit) {
    val report = LocalUserInput.current
    val focusVisibility = LocalKeyboardFocusVisible.current
    Popup(popupPositionProvider = popupPositionProvider, onDismissRequest = onDismissRequest, properties = properties) {
        Box(Modifier.reportsInput(report).observeKeyboardFocusVisibility(focusVisibility), propagateMinConstraints = true) { content() }
    }
}

@Composable
internal fun InputDialog(onDismissRequest: () -> Unit, properties: DialogProperties = DialogProperties(), content: @Composable () -> Unit) {
    val report = LocalUserInput.current
    val focusVisibility = LocalKeyboardFocusVisible.current
    Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        Box(Modifier.reportsInput(report).observeKeyboardFocusVisibility(focusVisibility), propagateMinConstraints = true) { content() }
    }
}
