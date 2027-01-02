package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowScope
import androidx.compose.ui.window.WindowState
import java.awt.Component
import java.awt.Container
import java.awt.Desktop
import java.awt.Window as AwtWindow
import org.viptv.app.theme.Palette

@Composable
internal fun DesktopAppWindow(onCloseRequest: () -> Unit, title: String, state: WindowState, framed: Boolean,
    visible: Boolean = true,
    onPreviewKeyEvent: (KeyEvent) -> Boolean = { false },
    onKeyEvent: (KeyEvent) -> Boolean = { false },
    content: @Composable FrameWindowScope.() -> Unit) {
    val decoration = remember { desktopWindowDecoration(desktopIsMac()) }
    val transitions = remember(state) { if (desktopIsMac()) FullscreenTransitions(state) else null }
    Window(onCloseRequest = onCloseRequest, title = title, state = transitions ?: state, visible = visible, undecorated = decoration.undecorated,
        icon = painterResource("viptv-app-icon.png"),
        onPreviewKeyEvent = onPreviewKeyEvent,
        onKeyEvent = onKeyEvent) {
        DisposableEffect(window) {
            decoration.applyTo(window)
            val restoreDrag = if (desktopIsMac()) disableNativeTitleBarDrag(window) else ({})
            val disposeBacking = installDesktopWindowResizeBacking(
                window = window,
                color = java.awt.Color(Palette.background.toArgb(), false),
            )
            onDispose { restoreDrag(); disposeBacking() }
        }
        if (transitions != null) LaunchedEffect(window, transitions) {
            val stop = MacFullscreenEvents.watch(window, transitions)
            try { transitions.follow(ComposeWindowFullscreen(window)) } finally { stop() }
        }
        // A supporting window sits behind the pointer until it is activated; the activating press is consumed before Compose sees it.
        LaunchedEffect(window) { window.toFront(); window.requestFocus() }
        DesktopWindowFrame(framed) { content() }
    }
}

internal fun desktopIsMac(): Boolean = System.getProperty("os.name").orEmpty().startsWith("Mac")

internal class DesktopWindowDecoration(val undecorated: Boolean, val rootPaneProperties: Map<String, Boolean>) {
    fun applyTo(window: ComposeWindow) {
        rootPaneProperties.forEach { (key, value) -> window.rootPane.putClientProperty(key, value) }
    }
}

// A borderless NSWindow is not resizable, so macOS fullscreen opens a black Space without resizing it.
internal fun desktopWindowDecoration(mac: Boolean): DesktopWindowDecoration =
    if (mac) DesktopWindowDecoration(undecorated = false, rootPaneProperties = mapOf(
        "apple.awt.fullscreenable" to true,
        "apple.awt.fullWindowContent" to true,
        "apple.awt.transparentTitleBar" to true,
        "apple.awt.windowTitleVisible" to false,
    ))
    else DesktopWindowDecoration(undecorated = true, rootPaneProperties = emptyMap())

internal fun applyDesktopWindowBackground(
    root: Component,
    color: java.awt.Color = java.awt.Color(Palette.background.toArgb(), false),
) {
    if (!root.isBackgroundSet || root.background != color) {
        root.background = color
    }
    if (root is Container) {
        root.components.forEach { applyDesktopWindowBackground(it, color) }
    }
}

@Composable
internal fun DesktopWindowFrame(framed: Boolean, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    val frame = if (!framed) Modifier else Modifier
        .clip(shape)
        .background(Palette.background)
        .border(1.dp, Color.White.copy(alpha = 0.09f), shape)
    // Paint the window's own surface underneath, or an X11 host without a compositor shows black pixels.
    Box(Modifier.fillMaxSize().background(Palette.background)) {
        Box(Modifier.fillMaxSize().then(frame)) { content() }
    }
}

internal fun bringWindowToFront(window: AwtWindow) {
    bringWindowToFront(
        isFocused = { window.isFocused },
        requestForeground = ::requestDesktopForeground,
        toFront = window::toFront,
        requestFocus = window::requestFocus,
    )
}

internal fun bringWindowToFront(
    isFocused: () -> Boolean,
    requestForeground: () -> Unit,
    toFront: () -> Unit,
    requestFocus: () -> Unit,
) {
    if (!isFocused()) requestForeground()
    toFront()
    if (!isFocused()) requestFocus()
}

// On Linux, AWT loads GTK on the event thread to answer a question only macOS says yes to.
private fun requestDesktopForeground() {
    if (!desktopIsMac() || !Desktop.isDesktopSupported()) return
    val desktop = Desktop.getDesktop()
    if (desktop.isSupported(Desktop.Action.APP_REQUEST_FOREGROUND)) {
        desktop.requestForeground(false)
    }
}

@Composable
internal fun WindowScope.DesktopWindowDraggableArea(
    modifier: Modifier = Modifier,
    onDragPress: () -> Unit = { bringWindowToFront(window) },
    content: @Composable () -> Unit,
) {
    // Nested inside WindowDraggableArea so Main-pass bottom-up dispatch raises the window before the move grab starts.
    WindowDraggableArea(modifier) {
        DesktopDragPressRegion(onDragPress = onDragPress, content = content)
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun DesktopDragPressRegion(
    onDragPress: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val currentOnDragPress by rememberUpdatedState(onDragPress)
    Box(
        modifier.onPointerEvent(PointerEventType.Press, PointerEventPass.Main) { event ->
            if ((event.button == null || event.button == PointerButton.Primary) &&
                event.changes.isNotEmpty() &&
                event.changes.all { it.changedToDown() }
            ) {
                currentOnDragPress()
            }
        },
        propagateMinConstraints = true,
    ) {
        content()
    }
}
