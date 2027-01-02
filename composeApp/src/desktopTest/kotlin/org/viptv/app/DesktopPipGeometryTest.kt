package org.viptv.app

import org.jetbrains.skia.Rect
import org.viptv.app.player.mpv.centredPart
import kotlin.math.abs
import kotlin.test.*

class DesktopPipGeometryTest {
    private val screen = PipRect(0, 0, 1920, 1040)
    private val second = PipRect(1920, 0, 2560, 1400)
    private val wide = 16.0 / 9

    private fun assertShape(rect: PipRect, shape: Double) = assertTrue(abs(rect.width / shape - rect.height) <= 1, "$rect is not $shape")

    @Test fun theFirstWindowSitsInTheBottomRightCornerInTheShapeOfTheVideo() {
        assertEquals(PipRect(1416, 746, 480, 270), firstPip(wide, screen))
        val tall = firstPip(9.0 / 16, screen)
        assertEquals(480, tall.height)
        assertEquals(1920 - 24, tall.right)
        assertEquals(1040 - 24, tall.bottom)
        assertEquals(480 to 200, firstPip(2.4, screen).let { it.width to it.height })
        assertEquals(4.0 / 3, firstPip(4.0 / 3, screen).let { it.width.toDouble() / it.height })
    }

    @Test fun anUnreadableShapeFallsBackToWidescreen() {
        for (unknown in listOf(null, 0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) assertEquals(wide, pipShape(unknown))
        assertEquals(5.0, pipShape(40.0))
    }

    @Test fun duringTheHandOverTheSmallWindowLeavesOutTheBarsOfTheMainWindow() {
        assertEquals(Rect.makeXYWH(0f, 15f, 960f, 540f), centredPart(960f, 570f, 16f / 9))
        assertEquals(Rect.makeXYWH(320f, 0f, 1920f, 1080f), centredPart(2560f, 1080f, 16f / 9))
        assertEquals(Rect.makeXYWH(0f, 0f, 480f, 270f), centredPart(480f, 270f, 16f / 9))
    }

    @Test fun everyEdgeAndCornerKeepsTheShapeAndTheOppositeSide() {
        val start = PipRect(600, 400, 480, 270)
        for (grip in PipGrip.entries) for (step in listOf(-700, -90, 90, 700)) {
            val now = resizePip(start, grip, step * (grip.horizontal.takeIf { it != 0 } ?: 1), step * (grip.vertical.takeIf { it != 0 } ?: 1), wide, screen)
            assertShape(now, wide)
            if (grip.horizontal < 0) assertEquals(start.right, now.right, "$grip $step") else assertEquals(start.x, now.x, "$grip $step")
            if (grip.vertical < 0) assertEquals(start.bottom, now.bottom, "$grip $step") else assertEquals(start.y, now.y, "$grip $step")
            assertEquals(step > 0, now.width > start.width, "$grip $step")
            assertTrue(now.width >= 240 && now.width <= 1849, "$grip $step $now")
        }
    }

    @Test fun anEdgeIgnoresTheMouseMovingAlongIt() {
        val start = PipRect(600, 400, 480, 270)
        assertEquals(start, resizePip(start, PipGrip.Right, 0, 300, wide, screen))
        assertEquals(start, resizePip(start, PipGrip.Top, 300, 0, wide, screen))
    }

    @Test fun theLimitsAreTheButtonsAndTheScreen() {
        assertEquals(240..1849, pipWidths(wide, screen))
        assertEquals(500, pipWidths(5.0, screen).first)
        assertEquals(1920, pipWidths(2.4, screen).last)
        assertEquals(100..100, pipWidths(wide, PipRect(0, 0, 100, 900)))
    }

    @Test fun aNewShapeKeepsTheWidthAndTheNearestCorner() {
        val lower = PipRect(1416, 746, 480, 270)
        assertEquals(PipRect(1416, 656, 480, 360), reshapePip(lower, 4.0 / 3, screen))
        val upper = PipRect(24, 24, 480, 270)
        assertEquals(PipRect(24, 24, 480, 360), reshapePip(upper, 4.0 / 3, screen))
    }

    @Test fun aRememberedPlaceComesBackAndAMissingScreenBringsItIntoView() {
        val there = PipRect(3000, 500, 640, 360)
        assertEquals(there, placePip(there, wide, listOf(screen, second)))
        assertEquals(PipRect(1280, 500, 640, 360), placePip(there, wide, listOf(screen)))
        assertEquals(PipRect(0, 0, 640, 360), placePip(PipRect(-900, -900, 640, 360), wide, listOf(screen)))
        assertEquals(firstPip(wide, screen), placePip(null, wide, listOf(screen, second)))
    }

    @Test fun aPlaceTheViewerLeftPartlyOffTheScreenStaysWhileItCanBeGrabbed() {
        val hanging = PipRect(1700, 900, 480, 270)
        assertEquals(hanging, placePip(hanging, wide, listOf(screen)))
        assertEquals(PipRect(1440, 770, 480, 270), placePip(PipRect(1880, 900, 480, 270), wide, listOf(screen)))
        assertEquals(PipRect(1440, 770, 480, 270), placePip(PipRect(1500, 1020, 480, 270), wide, listOf(screen)))
    }
}
