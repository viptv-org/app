package org.viptv.app.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidedValue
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
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner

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

// A popup or dialog is its own window: the root never sees its input or Back, so every one goes through these.
@Composable
internal fun InputPopup(onDismissRequest: () -> Unit, properties: PopupProperties = PopupProperties(focusable = true),
    alignment: Alignment = Alignment.TopStart, offset: IntOffset = IntOffset.Zero, content: @Composable () -> Unit) {
    TakesInput(properties.focusable) {
        Popup(alignment = alignment, offset = offset, onDismissRequest = onDismissRequest, properties = properties) {
            PopupContent(onDismissRequest, properties.focusable, content)
        }
    }
}

@Composable
internal fun InputPopup(popupPositionProvider: PopupPositionProvider, onDismissRequest: () -> Unit,
    properties: PopupProperties = PopupProperties(focusable = true), content: @Composable () -> Unit) {
    TakesInput(properties.focusable) {
        Popup(popupPositionProvider = popupPositionProvider, onDismissRequest = onDismissRequest, properties = properties) {
            PopupContent(onDismissRequest, properties.focusable, content)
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
private fun PopupContent(dismiss: () -> Unit, focusable: Boolean, content: @Composable () -> Unit) {
    WindowInUse(focusable)
    PopupTouches(dismiss.takeIf { focusable })
    WindowContent(Modifier.closesOnBack(focusable, close = dismiss), content)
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
    shape: Shape = AlertDialogDefaults.shape, containerColor: Color = AlertDialogDefaults.containerColor, textScrolls: Boolean = false) {
    val focusVisibility = LocalKeyboardFocusVisible.current
    WindowInUse()
    TakesDialogInput {
        AlertDialog(onDismissRequest, confirmButton,
            modifier.closesOnBack(close = onDismissRequest).reportsUserInput().observeKeyboardFocusVisibility(focusVisibility),
            dismissButton, title = title.takeIf { text == null }, text = text?.let { body -> { DialogText(title, textScrolls, body) } },
            shape = shape, containerColor = containerColor)
    }
}

@Composable
private fun DialogText(title: @Composable (() -> Unit)?, textScrolls: Boolean, body: @Composable () -> Unit) = BoxWithConstraints {
    val room = minOf(constraints.maxHeight, DialogTextMaxHeight)
    val density = LocalDensity.current
    val titleDensity = if (maxHeight < LowDialogText && density.fontScale > LowDialogTitleScale) Density(density.density, LowDialogTitleScale) else density
    Layout(content = {
        Box {
            CompositionLocalProvider(LocalDensity provides titleDensity, LocalContentColor provides AlertDialogDefaults.titleContentColor,
                LocalTextStyle provides LocalTextStyle.current.merge(MaterialTheme.typography.headlineSmall)) { title?.invoke() }
        }
        Box(if (textScrolls) Modifier else Modifier.verticalScroll(rememberScrollState()).boundedHeight()) { body() }
    }, modifier = Modifier.verticalScroll(rememberScrollState())) { (heading, text), constraints ->
        val top = heading.measure(constraints.copy(minWidth = 0, minHeight = 0))
        val textTop = if (title == null) 0 else top.height + DialogTitleGap.roundToPx()
        val left = room - textTop
        val shown = text.measure(constraints.copy(minWidth = 0, minHeight = 0, maxHeight = if (left >= room / 3) left else DialogTextMaxHeight))
        layout(maxOf(top.width, shown.width), textTop + shown.height) {
            top.placeRelative(0, 0)
            shown.placeRelative(0, textTop)
        }
    }
}

private val DialogTitleGap = 16.dp
private val LowDialogText = 240.dp
private const val LowDialogTitleScale = 1.3f
private const val DialogTextMaxHeight = 30_000

// A body that scrolls itself crashes when it is measured without a height limit.
private fun Modifier.boundedHeight() = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(maxHeight = minOf(constraints.maxHeight, DialogTextMaxHeight)))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

@Composable
private fun WindowContent(modifier: Modifier, content: @Composable () -> Unit) {
    Box(modifier.reportsInput(LocalUserInput.current).observeKeyboardFocusVisibility(LocalKeyboardFocusVisible.current),
        propagateMinConstraints = true) { content() }
}
