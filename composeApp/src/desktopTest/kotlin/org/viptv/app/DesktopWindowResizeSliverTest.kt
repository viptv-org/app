package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jetbrains.skiko.SkiaLayer
import org.junit.Assume.assumeTrue
import org.viptv.app.theme.Palette
import java.awt.Component
import java.awt.Container
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Robot
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopWindowResizeSliverTest {
    @Test fun applyDesktopWindowBackgroundPaintsEntireContainerHierarchy() {
        val expected = java.awt.Color(Palette.background.toArgb(), false)
        val root = javax.swing.JPanel()
        val layered = javax.swing.JLayeredPane()
        val canvas = java.awt.Canvas()
        layered.add(canvas)
        root.add(layered)

        applyDesktopWindowBackground(root)

        assertEquals(expected, root.background)
        assertEquals(expected, layered.background)
        assertEquals(expected, canvas.background)
    }

    private fun collectComponents(root: Component): List<Component> {
        val out = mutableListOf<Component>()
        fun walk(c: Component) {
            out += c
            if (c is Container) c.components.forEach(::walk)
        }
        walk(root)
        return out
    }

    @Test fun resizingDesktopWindowShowsNoWhiteSliverAndUsesDarkBackingSurface() {
        assumeTrue(
            "set VIPTV_DESKTOP_WINDOW_TEST=1 with a display",
            System.getenv("VIPTV_DESKTOP_WINDOW_TEST") == "1" && !GraphicsEnvironment.isHeadless(),
        )
        val expectedAwt = java.awt.Color(Palette.background.toArgb(), false)
        val robot = Robot()
        val started = AtomicBoolean()
        val mismatches = mutableListOf<String>()
        val brightPixels = mutableListOf<String>()
        var skiaCount = 0

        application(exitProcessOnExit = false) {
            val state = rememberWindowState(position = WindowPosition(40.dp, 40.dp), size = DpSize(500.dp, 360.dp))
            DesktopAppWindow(::exitApplication, "app#1582 resize sliver", state, framed = true) {
                Box(Modifier.fillMaxSize().background(Palette.background))
                LaunchedEffect(Unit) {
                    if (!started.compareAndSet(false, true)) return@LaunchedEffect
                    while (!window.isShowing || window.width == 0) delay(50)
                    delay(400)

                    val components = collectComponents(window)
                    skiaCount = components.count { it is SkiaLayer }
                    for (c in components) {
                        val bg = c.background
                        if (bg != expectedAwt) {
                            mismatches += "${c.javaClass.name} bg=$bg bounds=${c.bounds} opaque=${c.isOpaque}"
                        }
                    }

                    // Sweep odd and even window sizes (live resize steps) and capture right after each resize + settled
                    val sizes = listOf(
                        501 to 361,
                        563 to 415,
                        640 to 480,
                        719 to 537,
                        811 to 603,
                        900 to 650,
                    )
                    for ((w, h) in sizes) {
                        withContext(Dispatchers.IO) {
                            SwingUtilities.invokeAndWait { window.setSize(w, h) }
                            // Capture immediately during resize AND after settle
                            for (phase in listOf("immediate" to 15L, "settled" to 250L)) {
                                Thread.sleep(phase.second)
                                var rect: Rectangle? = null
                                SwingUtilities.invokeAndWait { rect = Rectangle(window.locationOnScreen, window.size) }
                                val bounds = rect!!
                                val capture = robot.createScreenCapture(bounds)
                                // Sample inner-to-edge pixels (excluding the 1px 9% white border at very edge if framed)
                                var maxLuma = 0
                                var brightCount = 0
                                var sampleCoord = ""
                                for (y in 0 until capture.height) {
                                    for (x in 0 until capture.width) {
                                        val rgb = capture.getRGB(x, y)
                                        val r = (rgb shr 16) and 0xFF
                                        val g = (rgb shr 8) and 0xFF
                                        val b = rgb and 0xFF
                                        val luma = maxOf(r, g, b)
                                        if (luma > 80) {
                                            brightCount++
                                            if (luma > maxLuma) {
                                                maxLuma = luma
                                                sampleCoord = "($x,$y)=#${"%06X".format(rgb and 0xFFFFFF)}"
                                            }
                                        }
                                    }
                                }
                                if (brightCount > 0) {
                                    brightPixels += "${w}x${h}[${phase.first}]: count=$brightCount maxLuma=$maxLuma at $sampleCoord"
                                }
                            }
                        }
                    }
                    exitApplication()
                }
            }
        }
        assertEquals(1, skiaCount, "expected one SkiaLayer inside DesktopAppWindow")
        assertEquals(
            emptyList(),
            mismatches + brightPixels,
            "Desktop window exposed bright/non-dark backing surfaces:\n" +
                "Component mismatches:\n${mismatches.joinToString("\n")}\n" +
                "Bright captured pixels:\n${brightPixels.joinToString("\n")}",
        )
    }
}
