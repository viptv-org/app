package org.viptv.app

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.ptr.IntByReference
import java.awt.Cursor
import java.awt.GraphicsEnvironment
import java.awt.MouseInfo
import java.awt.Toolkit
import java.awt.Window
import java.util.prefs.Preferences
import org.viptv.app.components.UserInputRoot
import org.viptv.app.features.player.*
import org.viptv.app.features.settings.DisplaySettings
import org.viptv.app.player.mpv.LocalMpvStage
import org.viptv.app.player.mpv.MpvStage
import org.viptv.app.player.mpv.MpvWindow
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.Screen
import org.viptv.app.state.collectOwnState
import org.viptv.app.state.viewerInput
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme

internal const val PipWindowName = "Picture in picture"
private val PipBand = 44.dp
private val PipSmallBand = 36.dp
private val PipEdge = 6.dp
private val PipCorner = 14.dp

// No flush: it writes to disk on the event thread, which holds up the picture.
@Stable
internal class PipMemory(private val node: Preferences = Preferences.userRoot().node("org/viptv/app/picture-in-picture")) {
    var onTop by mutableStateOf(node.getBoolean("on-top", true)); private set

    var place: PipRect?
        get() = node.get("place", null)?.split(',')?.mapNotNull(String::toIntOrNull)
            ?.takeIf { it.size == 4 && it[2] > 0 && it[3] > 0 }?.let { (x, y, width, height) -> PipRect(x, y, width, height) }
        set(value) { if (value != null) node.put("place", with(value) { "$x,$y,$width,$height" }) }

    fun toggleOnTop() { onTop = !onTop; node.putBoolean("on-top", onTop) }
}

@Composable
internal fun DesktopPipWindow(desktop: DesktopPictureInPicture, controller: ApplicationController, stage: MpvStage, memory: PipMemory, keys: DesktopPlayerKeyHost,
    mainWindow: Window?, visible: Boolean, onPreviewKeyEvent: (KeyEvent) -> Boolean, opened: (Window?) -> Unit) {
    val pip = desktop.pip
    val state by controller.state.collectOwnState()
    val shape = pipShape(stage.latest?.session?.state?.collectOwnState()?.value?.aspect)
    val start = remember { placePip(memory.place, shape, desktopScreens(mainWindow)) }
    val windowState = rememberWindowState(position = WindowPosition(start.x.dp, start.y.dp), size = DpSize(start.width.dp, start.height.dp))
    val title = state.sourceTitle?.title
    Window(pip::close, windowState, visible, listOfNotNull(PipWindowName, title).joinToString(" · "), painterResource("viptv-app-icon.png"),
        undecorated = true, resizable = false, alwaysOnTop = memory.onTop && Toolkit.getDefaultToolkit().isAlwaysOnTopSupported,
        onPreviewKeyEvent = onPreviewKeyEvent, onKeyEvent = keys::dispatchFallback) {
        DisposableEffect(window) {
            val disposeBacking = installDesktopWindowResizeBacking(window, java.awt.Color(Palette.background.toArgb(), false))
            roundWindowCorners(window)
            opened(window)
            onDispose { memory.place = window.place(); opened(null); disposeBacking() }
        }
        LaunchedEffect(window) { bringWindowToFront(window) }
        LaunchedEffect(window, shape) {
            val now = window.place()
            val next = reshapePip(now, shape, screenOf(now, desktopScreens(window)))
            if (next != now) window.place(next)
        }
        val currentShape = rememberUpdatedState(shape)
        val mini = remember(window) { DesktopMiniPlayer(pip, window, memory) { currentShape.value } }
        desktop.Shared(controller) {
            MpvWindow(window) {
                CompositionLocalProvider(LocalDesktopPlayerKeyHost provides keys) {
                    DisplaySettings {
                        ViptvTheme(pointer = true) {
                            UserInputRoot(controller::viewerInput) {
                                if (state.screen == Screen.Player) PlayerRoute(state, controller, television = false, phone = false, browser = false, backChanged = {}, mini = mini)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Stable
private class DesktopMiniPlayer(private val pip: DesktopPip, private val window: Window, private val memory: PipMemory, private val shape: () -> Double) : MiniPlayer {
    override val onTop: Boolean? get() = memory.onTop.takeIf { window.isAlwaysOnTopSupported }
    override var held by mutableStateOf(false)
    override fun toggleOnTop() = memory.toggleOnTop()
    override fun openPlayer() = pip.openPlayer()
    override fun close() = pip.close()
    override fun backToShow() = pip.backToShow()
    override fun ended() = pip.openPlayer(forward = false)

    @Composable
    override fun BoxScope.Grips() = BoxWithConstraints(Modifier.matchParentSize()) {
        val small = miniSize(maxWidth) == MiniSize.Small
        Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(if (small) PipSmallBand else PipBand).drags { start, dx, dy ->
            window.setLocation(start.x + dx, start.y + dy)
        })
        PipGrip.entries.forEach { grip ->
            val corner = grip.horizontal != 0 && grip.vertical != 0
            val zone = when {
                corner -> Modifier.size(PipCorner)
                grip.horizontal == 0 -> Modifier.fillMaxWidth().height(PipEdge)
                else -> Modifier.fillMaxHeight().width(PipEdge)
            }
            Box(Modifier.align(grip.place).then(zone).pointerHoverIcon(PointerIcon(Cursor(grip.cursor))).drags { start, dx, dy ->
                window.place(resizePip(start, grip, dx, dy, shape(), screenOf(start, desktopScreens(window))))
            })
        }
    }

    private fun Modifier.drags(move: (PipRect, Int, Int) -> Unit) = pointerInput(window) {
        awaitEachGesture {
            awaitFirstDown().consume()
            if (!currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
            val from = currentEvent.awtEventOrNull?.locationOnScreen ?: return@awaitEachGesture
            val start = window.place()
            held = true
            try {
                while (true) {
                    val event = awaitPointerEvent()
                    event.changes.forEach { it.consume() }
                    val at = MouseInfo.getPointerInfo()?.location ?: break
                    move(start, at.x - from.x, at.y - from.y)
                    if (event.changes.none { it.pressed }) break
                }
            } finally {
                held = false
                memory.place = window.place()
            }
        }
    }
}

// AWT tells the window under the mouse about a button that went down in the other window, and Compose reads that as a press.
internal fun Modifier.ignoresPressFromOtherWindow() = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type != PointerEventType.Press) event.changes.forEach { if (it.changedToDown()) it.consume() }
        }
    }
}

private val PipGrip.place get() = when (this) {
    PipGrip.Top -> Alignment.TopCenter
    PipGrip.Bottom -> Alignment.BottomCenter
    PipGrip.Left -> Alignment.CenterStart
    PipGrip.Right -> Alignment.CenterEnd
    PipGrip.TopLeft -> Alignment.TopStart
    PipGrip.TopRight -> Alignment.TopEnd
    PipGrip.BottomLeft -> Alignment.BottomStart
    PipGrip.BottomRight -> Alignment.BottomEnd
}

private val PipGrip.cursor get() = when (this) {
    PipGrip.Top -> Cursor.N_RESIZE_CURSOR
    PipGrip.Bottom -> Cursor.S_RESIZE_CURSOR
    PipGrip.Left -> Cursor.W_RESIZE_CURSOR
    PipGrip.Right -> Cursor.E_RESIZE_CURSOR
    PipGrip.TopLeft -> Cursor.NW_RESIZE_CURSOR
    PipGrip.TopRight -> Cursor.NE_RESIZE_CURSOR
    PipGrip.BottomLeft -> Cursor.SW_RESIZE_CURSOR
    PipGrip.BottomRight -> Cursor.SE_RESIZE_CURSOR
}

internal fun Window.place() = PipRect(x, y, width, height)
private fun Window.place(rect: PipRect) = setBounds(rect.x, rect.y, rect.width, rect.height)

internal fun desktopScreens(near: Window?): List<PipRect> {
    val own = near?.graphicsConfiguration?.device
    return GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.sortedByDescending { it == own }.map { device ->
        val area = device.defaultConfiguration.bounds
        val taken = Toolkit.getDefaultToolkit().getScreenInsets(device.defaultConfiguration)
        PipRect(area.x + taken.left, area.y + taken.top, area.width - taken.left - taken.right, area.height - taken.top - taken.bottom)
    }
}

private const val DWMWA_WINDOW_CORNER_PREFERENCE = 33
private const val DWMWCP_ROUND = 2

private fun roundWindowCorners(window: Window) {
    if (!System.getProperty("os.name").startsWith("Windows")) return
    runCatching {
        NativeLibrary.getInstance("dwmapi").getFunction("DwmSetWindowAttribute")
            .invokeInt(arrayOf(Native.getWindowPointer(window), DWMWA_WINDOW_CORNER_PREFERENCE, IntByReference(DWMWCP_ROUND), Int.SIZE_BYTES))
    }
}
