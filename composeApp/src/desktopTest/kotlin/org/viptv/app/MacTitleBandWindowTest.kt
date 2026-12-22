package org.viptv.app

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeTrue
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.theme.ViptvTheme
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.Point
import java.awt.Robot
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

@TestTimeout(120)
class MacTitleBandWindowTest {
    @Test fun onlyTheAppHandlesTheNativeTitleBand() {
        assumeTrue("set VIPTV_DESKTOP_WINDOW_TEST=1 on macOS",
            System.getenv("VIPTV_DESKTOP_WINDOW_TEST") == "1" && desktopIsMac() && !GraphicsEnvironment.isHeadless())
        val doubles = AtomicInteger()
        val backs = AtomicInteger()
        val fullscreens = AtomicInteger()
        val keys = CopyOnWriteArrayList<String>()
        val shortcut = DesktopFullscreenShortcut().apply { toggle = { fullscreens.incrementAndGet() } }
        val keyLog = KeyEventDispatcher { event -> keys += event.paramString(); false }
        var failure: Throwable? = null
        application(exitProcessOnExit = false) {
            val state = rememberWindowState(position = WindowPosition(60.dp, 60.dp), size = DpSize(860.dp, 400.dp))
            DesktopAppWindow(::exitApplication, "Title band", state, framed = false,
                onPreviewKeyEvent = { shortcut.handle(it, mac = true) }) {
                ViptvTheme(pointer = true) {
                    DesktopWindowDraggableArea {
                        DesktopTitleBar(ApplicationState(screen = Screen.Home), true, {}, {}, {}, {}, {}, {}, Modifier,
                            back = { backs.incrementAndGet() }, onDoubleClick = { doubles.incrementAndGet() })
                    }
                }
                LaunchedEffect(window) {
                    try {
                        awaitState { window.isShowing && window.isFocused }
                        withContext(Dispatchers.IO) {
                            val robot = Robot().apply { autoDelay = 40 }
                            fun settle() { robot.waitForIdle(); Thread.sleep(800) }
                            fun press(x: Int, y: Int, clicks: Int = 1) {
                                robot.mouseMove(window.x + x, window.y + y)
                                repeat(clicks) { robot.mousePress(InputEvent.BUTTON1_DOWN_MASK); robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK) }
                                settle()
                            }
                            fun drag(x: Int, y: Int): Point {
                                val from = window.location
                                robot.mouseMove(from.x + x, from.y + y)
                                robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
                                for (step in 1..8) robot.mouseMove(from.x + x + step * 5, from.y + y + step * 5)
                                robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
                                settle()
                                return Point(window.x - from.x, window.y - from.y)
                            }
                            settle()
                            for (y in listOf(12, 40)) assertEquals(Point(40, 40), drag(220, y), "an empty part of the bar drags the window at y=$y")
                            assertEquals(Point(0, 0), drag(430, 14), "a drag in the search field selects text and leaves the window")
                            press(100, 16)
                            assertEquals(1, backs.get(), "Back is clickable inside the native band")
                            for ((index, y) in listOf(12, 40).withIndex()) {
                                val before = window.bounds
                                press(220, y, clicks = 2)
                                assertEquals(index + 1, doubles.get(), "one double-click reaches the app once at y=$y")
                                assertEquals(before, window.bounds, "macOS leaves the double-click at y=$y to the app")
                                assertEquals(Frame.NORMAL, window.extendedState)
                            }
                            KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(keyLog)
                            val chord = listOf(KeyEvent.VK_CONTROL, KeyEvent.VK_META, KeyEvent.VK_F)
                            chord.forEach(robot::keyPress)
                            chord.reversed().forEach(robot::keyRelease)
                            settle()
                            assertEquals(1, fullscreens.get(), "a typed Ctrl-Cmd-F reaches the shortcut once; focused=${window.isFocused} keys=$keys")
                            keys.clear()
                            chord.forEach(robot::keyPress)
                            repeat(4) { robot.keyPress(KeyEvent.VK_F) }
                            chord.reversed().forEach(robot::keyRelease)
                            settle()
                            assertEquals(2, fullscreens.get(), "a held Ctrl-Cmd-F toggles once more; keys=$keys")
                        }
                    } catch (error: Throwable) { failure = error }
                    finally {
                        KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keyLog)
                        exitApplication()
                    }
                }
            }
        }
        failure?.let { throw it }
    }
}
