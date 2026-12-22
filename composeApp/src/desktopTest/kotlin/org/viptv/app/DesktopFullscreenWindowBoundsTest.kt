package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.sun.jna.Pointer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.skia.Canvas
import org.jetbrains.skiko.SkikoRenderDelegate
import org.junit.Assume.assumeTrue
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.player.MacObjectiveC
import org.viptv.app.theme.Palette
import java.awt.Component
import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager
import java.awt.event.InputEvent
import java.awt.Rectangle
import java.awt.Robot
import java.awt.event.KeyEvent
import java.io.File
import javax.imageio.ImageIO
import javax.swing.RootPaneContainer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.*

@TestTimeout(180)
class DesktopFullscreenWindowBoundsTest {
    private class Sample(
        val step: String,
        val placement: WindowPlacement,
        val window: Rectangle,
        val screen: Rectangle,
        val contentPane: IntSize,
        val scale: Double,
        val compose: IntSize,
        val rendered: IntSize,
    ) {
        val panePx get() = IntSize((contentPane.width * scale).roundToInt(), (contentPane.height * scale).roundToInt())
        fun fillsWindow() = contentPane == IntSize(window.width, window.height) && close(panePx, compose)

        override fun toString() =
            "$step: placement=$placement window=$window screen=$screen pane=$contentPane scale=$scale compose=$compose rendered=$rendered"
    }

    @Test fun everyFullscreenRouteResizesTheContentAndTheRenderSurface() {
        assumeTrue("set VIPTV_DESKTOP_WINDOW_TEST=1 with a display",
            System.getenv("VIPTV_DESKTOP_WINDOW_TEST") == "1" && !GraphicsEnvironment.isHeadless())
        val mac = desktopIsMac()
        val shots = File(System.getenv("VIPTV_WINDOW_SHOTS") ?: "build/reports/window-shots").apply { mkdirs() }
        val samples = mutableListOf<Sample>()
        val failures = mutableListOf<String>()
        application(exitProcessOnExit = false) {
            val state = rememberWindowState(position = WindowPosition(80.dp, 80.dp), size = DpSize(720.dp, 450.dp))
            val shortcut = remember { DesktopFullscreenShortcut() }
            DesktopAppWindow(::exitApplication, "Fullscreen bounds", state, framed = !mac,
                onPreviewKeyEvent = { shortcut.handle(it, mac) }) {
                var compose by remember { mutableStateOf(IntSize.Zero) }
                Box(Modifier.fillMaxSize().background(Palette.background).onSizeChanged { compose = it }) {
                    Box(Modifier.align(Alignment.Center).padding(24.dp).fillMaxSize().background(Color(0xFF1F6FEB)))
                    Box(Modifier.align(Alignment.TopStart).padding(4.dp).background(Color(0xFFE81123)).padding(12.dp))
                    Box(Modifier.align(Alignment.BottomEnd).padding(4.dp).background(Color(0xFFE81123)).padding(12.dp))
                }
                LaunchedEffect(Unit) {
                    val transitions = MacTransitions()
                    val stop = if (mac) MacFullscreenEvents.watch(window, transitions) else ({})
                    try {
                        while (!window.isShowing || window.width == 0) delay(50)
                        val layer = requireNotNull(findDesktopSkiaLayer(window))
                        var rendered = IntSize.Zero
                        val original = requireNotNull(layer.renderDelegate)
                        layer.renderDelegate = object : SkikoRenderDelegate {
                            override fun onRender(canvas: Canvas, width: Int, height: Int, nanoTime: Long) {
                                rendered = IntSize(width, height)
                                original.onRender(canvas, width, height, nanoTime)
                            }
                        }
                        shortcut.toggle = {
                            state.placement = if (state.placement == WindowPlacement.Fullscreen) WindowPlacement.Floating
                            else WindowPlacement.Fullscreen
                        }
                        fun sample(step: String): Sample {
                            val config = window.graphicsConfiguration
                            val pane = (window as RootPaneContainer).contentPane
                            return Sample(step, state.placement, window.bounds, config.bounds,
                                IntSize(pane.width, pane.height), config.defaultTransform.scaleX, compose, rendered)
                        }
                        suspend fun settle(step: String, done: () -> Boolean): Sample {
                            fun drawn() = compose != IntSize.Zero && compose == rendered && sample(step).fillsWindow()
                            val reached = withTimeoutOrNull(WAIT_TIMEOUT * 2) {
                                while (transitions.running || !done() || !drawn()) { layer.needRender(); delay(50) }
                                true
                            } == true
                            val taken = sample(step)
                            samples += taken
                            withContext(Dispatchers.IO) { capture(shots, step, taken.screen, mac) }
                            check(reached) { "$step never settled: $taken" }
                            return taken
                        }
                        fun fills(screen: Rectangle) = window.bounds == screen
                        val floating = settle("1-floating") { window.isShowing }.window
                        state.placement = WindowPlacement.Fullscreen
                        settle("2-fullscreen-app") { transitions.ends(true) && fills(window.graphicsConfiguration.bounds) }
                        state.placement = WindowPlacement.Floating
                        settle("3-floating-again") { transitions.ends(false) && window.bounds == floating }
                        layer.fullscreen = true
                        settle("4-fullscreen-native") {
                            transitions.ends(true) && fills(window.graphicsConfiguration.bounds) &&
                                state.placement == WindowPlacement.Fullscreen
                        }
                        layer.fullscreen = false
                        settle("5-floating-native") { transitions.ends(false) && window.bounds == floating && state.placement == WindowPlacement.Floating }
                        if (mac) {
                            state.placement = WindowPlacement.Fullscreen
                            transitions.awaitStart(true)
                            state.placement = WindowPlacement.Floating
                            settle("5a-floating-requested-while-entering") { transitions.ends(false) && window.bounds == floating }
                            state.placement = WindowPlacement.Fullscreen
                            settle("5b-fullscreen-app") { transitions.ends(true) && fills(window.graphicsConfiguration.bounds) }
                            state.placement = WindowPlacement.Floating
                            transitions.awaitStart(false)
                            state.placement = WindowPlacement.Fullscreen
                            settle("5c-fullscreen-requested-while-leaving") {
                                transitions.ends(true) && fills(window.graphicsConfiguration.bounds)
                            }
                            state.placement = WindowPlacement.Floating
                            transitions.awaitStart(false)
                            state.placement = WindowPlacement.Fullscreen
                            delay(50)
                            state.placement = WindowPlacement.Floating
                            settle("5d-floating-requested-last") { transitions.ends(false) && window.bounds == floating }
                            state.placement = WindowPlacement.Fullscreen
                            transitions.awaitStart(true)
                            clickGreenButton(window.windowHandle)
                            settle("5e-floating-green-button-while-entering") { transitions.ends(false) && window.bounds == floating }
                            allowFullscreen(window.windowHandle, false)
                            state.placement = WindowPlacement.Fullscreen
                            delay(100)
                            settle("5f-floating-refused") { state.placement == WindowPlacement.Floating && window.bounds == floating }
                            allowFullscreen(window.windowHandle, true)
                            window.toFront(); window.requestFocus()
                            withTimeoutOrNull(WAIT_TIMEOUT) { while (!window.isFocused) delay(50) }
                            val target = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
                                ?: window.mostRecentFocusOwner ?: layer.canvas
                            pressControlCommandF(target)
                            settle("6-fullscreen-shortcut") { transitions.ends(true) && fills(window.graphicsConfiguration.bounds) }
                            pressControlCommandF(target)
                            settle("7-floating-shortcut") { transitions.ends(false) && window.bounds == floating }
                            for (full in listOf(true, false)) {
                                awaitState { window.isFocused }
                                val before = transitions.starts.size
                                withContext(Dispatchers.IO) { holdControlCommandF() }
                                val step = if (full) "7a-fullscreen-shortcut-held" else "7b-floating-shortcut-held"
                                settle(step) {
                                    transitions.ends(full) && window.bounds == if (full) window.graphicsConfiguration.bounds else floating
                                }
                                assertEquals(listOf(full), transitions.starts.drop(before), "$step: a held shortcut is one transition")
                            }
                        }
                        state.size = DpSize(900.dp, 560.dp)
                        settle("8-resized") { window.width != floating.width }
                    } catch (failure: Throwable) {
                        failures += "window run failed: $failure"
                    } finally {
                        stop()
                        exitApplication()
                    }
                }
            }
        }
        val report = samples.joinToString("\n")
        println(report)
        File(shots, "samples.txt").writeText(report + "\n" + failures.joinToString("\n"))
        assertTrue(failures.isEmpty(), failures.joinToString("\n") + "\n" + report)
        assertTrue(samples.size >= 6, report)
        for (sample in samples) {
            assertClose(sample.panePx, sample.compose, "${sample.step}: Compose content fills the window's content pane\n$report")
            assertClose(sample.compose, sample.rendered, "${sample.step}: the render surface the video draws into matches the content\n$report")
            val full = sample.step.contains("fullscreen")
            assertEquals(full, sample.placement == WindowPlacement.Fullscreen, "${sample.step}: window state follows the window\n$report")
            if (full) {
                assertEquals(sample.screen, sample.window, "${sample.step}: the window covers the screen\n$report")
                val screenPx = IntSize((sample.screen.width * sample.scale).roundToInt(), (sample.screen.height * sample.scale).roundToInt())
                assertClose(screenPx, sample.compose, "${sample.step}: content covers the screen\n$report")
            }
        }
        val floating = samples.filter { it.step.contains("floating") }
        assertTrue(floating.all { it.window == floating.first().window }, "leaving fullscreen restores the floating bounds\n$report")
    }

    private class MacTransitions : FullscreenListener {
        val starts = RecordedList<Boolean>()
        private var last: Boolean? = null
        var running = false
            private set

        override fun started(fullscreen: Boolean) { starts += fullscreen; running = true }
        override fun ended(fullscreen: Boolean) { last = fullscreen; running = false }
        fun ends(fullscreen: Boolean) = !desktopIsMac() || !running && last == fullscreen
        suspend fun awaitStart(fullscreen: Boolean) {
            val before = starts.size
            awaitState { fullscreen in starts.drop(before) }
        }
    }

    private fun assertClose(expected: IntSize, actual: IntSize, message: String) {
        assertTrue(close(expected, actual), "$message\nexpected $expected, was $actual")
    }

    private fun clickGreenButton(window: Long) = MacObjectiveC.onMain {
        MacObjectiveC.messageVoid(MacObjectiveC.message(Pointer(window), "standardWindowButton:", 2L), "performClick:", null as Pointer?)
    }

    private fun allowFullscreen(window: Long, allowed: Boolean) = MacObjectiveC.onMainSync {
        MacObjectiveC.messageVoid(Pointer(window), "setCollectionBehavior:", if (allowed) 1L shl 7 else 1L shl 9)
    }

    private fun pressControlCommandF(target: Component) {
        val modifiers = InputEvent.CTRL_DOWN_MASK or InputEvent.META_DOWN_MASK
        for (id in listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) {
            target.dispatchEvent(KeyEvent(target, id, System.currentTimeMillis(), modifiers, KeyEvent.VK_F, 'f'))
        }
    }

    private fun holdControlCommandF() {
        val robot = Robot().apply { autoDelay = 40 }
        val chord = listOf(KeyEvent.VK_CONTROL, KeyEvent.VK_META, KeyEvent.VK_F)
        chord.forEach(robot::keyPress)
        repeat(50) { robot.keyPress(KeyEvent.VK_F) }
        chord.reversed().forEach(robot::keyRelease)
    }

    private fun capture(dir: File, step: String, screen: Rectangle, mac: Boolean) {
        val file = File(dir, "$step.png")
        if (mac) {
            val done = runCatching {
                ProcessBuilder("screencapture", "-x", file.absolutePath).inheritIO().start().waitFor()
            }.getOrDefault(-1)
            if (done == 0 && file.length() > 0) return
        }
        runCatching { ImageIO.write(Robot().createScreenCapture(screen), "png", file) }
    }
}

private fun close(expected: IntSize, actual: IntSize) =
    abs(expected.width - actual.width) <= 2 && abs(expected.height - actual.height) <= 2
