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
import com.sun.jna.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jetbrains.skiko.SkiaLayer
import org.junit.Assume.assumeTrue
import org.viptv.app.player.mpv.MpvWindow
import org.viptv.app.theme.Palette
import java.awt.Component
import java.awt.Container
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Robot
import java.awt.event.InputEvent
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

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
        assertTrue(root.isBackgroundSet)
        assertTrue(layered.isBackgroundSet)
        assertTrue(canvas.isBackgroundSet)
    }

    @Test fun x11BackgroundPixelEncodesPaletteBackgroundPerDepth() {
        val bg = java.awt.Color(Palette.background.toArgb(), false)
        val rgb24 = (Palette.background.toArgb() and 0xFFFFFF).toLong()
        assertEquals(rgb24, x11BackgroundPixel(bg, depth = 24))
        assertEquals(0xFF000000L or rgb24, x11BackgroundPixel(bg, depth = 32))

        val dark = java.awt.Color(0x0D, 0x0D, 0x11)
        assertEquals(0x000D0D11L, x11BackgroundPixel(dark, depth = 24))
        assertEquals(0xFF0D0D11L, x11BackgroundPixel(dark, depth = 32))
        // RGB565: r=0x0D>>3=1, g=0x0D>>2=3, b=0x11>>3=2 -> (1<<11)|(3<<5)|2 = 0x0862
        assertEquals(0x0862L, x11BackgroundPixel(dark, depth = 16))
        // RGB555: r=1, g=1, b=2 -> (1<<10)|(1<<5)|2 = 0x0422
        assertEquals(0x0422L, x11BackgroundPixel(dark, depth = 15))
    }

    @Test fun applyX11WindowBackgroundConfiguresShellContentAndHardwareLayerOnce() {
        val bg = java.awt.Color(Palette.background.toArgb(), false)
        val rgb24 = (Palette.background.toArgb() and 0xFFFFFF).toLong()
        val argb32 = 0xFF000000L or rgb24
        val rootId = 0x100L
        val shellId = 0x200L
        val contentId = 0x201L
        val canvasId = 0x202L
        val lateChildId = 0x203L

        val childrenMap = mutableMapOf(
            shellId to listOf(contentId),
            contentId to listOf(canvasId),
            canvasId to emptyList(),
        )
        val depths = mapOf(
            shellId to 24,
            contentId to 24,
            canvasId to 32,
            lateChildId to 32,
        )
        val appliedCalls = RecordedList<Pair<Long, Long>>()
        var flushCount = 0

        val kept = mutableListOf<Long>()
        val ops = object : X11BackingOps {
            override fun defaultRootWindow(): Long = rootId
            override fun queryChildren(window: Long): List<Long> = childrenMap[window].orEmpty()
            override fun windowDepth(window: Long): Int? = depths[window]
            override fun setWindowBackground(window: Long, pixel: Long) {
                appliedCalls += window to pixel
            }
            override fun keepContentOnResize(window: Long) {
                kept += window
            }
            override fun flush() {
                flushCount++
            }
        }

        val configured = LinkedHashSet<Long>()
        val first = applyX11WindowBackground(listOf(0L, rootId, shellId), bg, configured, ops)
        assertEquals(setOf(shellId, contentId, canvasId), first)
        assertEquals(
            listOf(
                shellId to rgb24,
                contentId to rgb24,
                canvasId to argb32,
            ),
            appliedCalls,
        )
        assertEquals(1, flushCount)
        assertEquals(listOf(shellId, contentId, canvasId), kept)

        // Repeating with no new windows does not re-set or flush.
        val second = applyX11WindowBackground(listOf(shellId, canvasId), bg, configured, ops)
        assertEquals(emptySet(), second)
        assertEquals(1, flushCount)

        // A newly added child X11 window is discovered and configured without repeating earlier ones.
        childrenMap[contentId] = listOf(canvasId, lateChildId)
        val third = applyX11WindowBackground(listOf(shellId), bg, configured, ops)
        assertEquals(setOf(lateChildId), third)
        assertEquals(lateChildId to argb32, appliedCalls.last())
        assertEquals(2, flushCount)
    }

    @Test fun resizeSynchronizerValidatesSyncsAndRendersImmediatelyOnResize() {
        val events = mutableListOf<String>()
        val sync = DesktopWindowResizeSynchronizer(
            syncBackgrounds = { force -> events += "sync(force=$force)" },
            validateLayout = { events += "validate" },
            canRenderImmediately = { true },
            renderImmediately = { events += "render" },
        )

        sync.onHierarchyOrVisibilityChanged()
        assertEquals(listOf("sync(force=true)"), events)

        events.clear()
        sync.onResized()
        assertEquals(listOf("validate", "sync(force=false)", "render"), events)
    }

    @Test fun resizeSynchronizerGuardsAgainstReentrancyAndSkipsWhenNotReady() {
        var renderCalls = 0
        var ready = false
        var throwOnRender = false
        lateinit var sync: DesktopWindowResizeSynchronizer
        sync = DesktopWindowResizeSynchronizer(
            syncBackgrounds = {},
            validateLayout = {},
            canRenderImmediately = { ready },
            renderImmediately = {
                renderCalls++
                // Attempt nested resize during immediate render; must be ignored.
                sync.onResized()
                if (throwOnRender) throw IllegalStateException("disposed mid-resize")
            },
        )

        sync.onResized()
        assertEquals(0, renderCalls)

        ready = true
        sync.onResized()
        assertEquals(1, renderCalls)

        throwOnRender = true
        assertFailsWith<IllegalStateException> { sync.onResized() }
        assertEquals(2, renderCalls)

        // Guard must have been released after the exception.
        throwOnRender = false
        sync.onResized()
        assertEquals(3, renderCalls)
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

    private fun checkCaptureForBrightPixels(
        robot: Robot,
        bounds: Rectangle,
        label: String,
        brightPixels: MutableList<String>,
    ) {
        val capture = robot.createScreenCapture(bounds)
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
            brightPixels += "$label: count=$brightCount maxLuma=$maxLuma at $sampleCoord"
        }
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
        var x11AppliedHandles = emptySet<Long>()
        var widthBeforeDrag = 0
        var widthAfterDrag = 0

        application(exitProcessOnExit = false) {
            val state = rememberWindowState(position = WindowPosition(40.dp, 40.dp), size = DpSize(500.dp, 360.dp))
            DesktopAppWindow(::exitApplication, "app#1590 live resize sliver", state, framed = true) {
                MpvWindow(window) {
                    Box(Modifier.fillMaxSize().background(Palette.background))
                    LaunchedEffect(Unit) {
                        if (!started.compareAndSet(false, true)) return@LaunchedEffect
                        while (!window.isShowing || window.width == 0) delay(50)
                        delay(400)

                        val components = collectComponents(window)
                        skiaCount = components.count { it is SkiaLayer }
                        for (c in components) {
                            val bg = c.background
                            if (!c.isBackgroundSet || bg != expectedAwt) {
                                mismatches += "${c.javaClass.name} set=${c.isBackgroundSet} bg=$bg bounds=${c.bounds} opaque=${c.isOpaque}"
                            }
                        }

                        if (Platform.isLinux()) {
                            val probeConfigured = LinkedHashSet<Long>()
                            x11AppliedHandles = applyLinuxX11WindowBackground(window, expectedAwt, probeConfigured)
                        }

                        // 1. Rapid incremental setBounds steps (right, bottom, left/top edges) like live drag-resize
                        val boundsSteps = listOf(
                            Rectangle(40, 40, 521, 361),
                            Rectangle(40, 40, 563, 415),
                            Rectangle(40, 40, 640, 480),
                            Rectangle(28, 32, 719, 537),
                            Rectangle(20, 24, 811, 603),
                            Rectangle(20, 24, 900, 650),
                        )
                        for (target in boundsSteps) {
                            withContext(Dispatchers.IO) {
                                SwingUtilities.invokeAndWait { window.bounds = target }
                                for (phase in listOf("immediate" to 15L, "settled" to 150L)) {
                                    Thread.sleep(phase.second)
                                    var rect: Rectangle? = null
                                    SwingUtilities.invokeAndWait { rect = Rectangle(window.locationOnScreen, window.size) }
                                    checkCaptureForBrightPixels(
                                        robot,
                                        rect!!,
                                        "bounds-${target.width}x${target.height}[${phase.first}]",
                                        brightPixels,
                                    )
                                }
                            }
                        }

                        // 2. Live Robot mouse drag along the right edge (exercises UndecoratedWindowResizer directly)
                        withContext(Dispatchers.IO) {
                            var startRect = Rectangle()
                            SwingUtilities.invokeAndWait {
                                window.bounds = Rectangle(40, 40, 500, 360)
                                startRect = Rectangle(window.locationOnScreen, window.size)
                            }
                            Thread.sleep(150)
                            SwingUtilities.invokeAndWait {
                                startRect = Rectangle(window.locationOnScreen, window.size)
                                widthBeforeDrag = startRect.width
                            }
                            val startX = startRect.x + startRect.width - 2
                            val dragY = startRect.y + startRect.height / 2
                            robot.mouseMove(startX, dragY)
                            Thread.sleep(50)
                            robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
                            try {
                                for (step in 1..10) {
                                    robot.mouseMove(startX + step * 24, dragY)
                                    Thread.sleep(16)
                                    var currentRect = Rectangle()
                                    SwingUtilities.invokeAndWait {
                                        currentRect = Rectangle(window.locationOnScreen, window.size)
                                    }
                                    checkCaptureForBrightPixels(
                                        robot,
                                        currentRect,
                                        "drag-step-$step(${currentRect.width}x${currentRect.height})",
                                        brightPixels,
                                    )
                                }
                            } finally {
                                robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
                            }
                            Thread.sleep(150)
                            SwingUtilities.invokeAndWait {
                                widthAfterDrag = window.width
                            }
                        }

                        exitApplication()
                    }
                }
            }
        }
        assertEquals(1, skiaCount, "expected one SkiaLayer inside DesktopAppWindow")
        if (Platform.isLinux()) {
            assertTrue(
                x11AppliedHandles.isNotEmpty(),
                "expected Linux X11 window handles to be configured with dark background pixel",
            )
        }
        assertTrue(
            widthAfterDrag > widthBeforeDrag,
            "expected right-edge drag to enlarge window (before=$widthBeforeDrag, after=$widthAfterDrag)",
        )
        assertEquals(
            emptyList(),
            mismatches + brightPixels,
            "Desktop window exposed bright/non-dark backing surfaces:\n" +
                "Component mismatches:\n${mismatches.joinToString("\n")}\n" +
                "Bright captured pixels:\n${brightPixels.joinToString("\n")}",
        )
    }
}
