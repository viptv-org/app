@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import platform.AVFoundation.AVRouteDetector
import platform.AVFoundation.AVRouteDetectorMultipleRoutesDetectedDidChangeNotification
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSNotificationCenter
import kotlin.test.*

class AVScreenPickerTest {
    private val center = NSNotificationCenter()
    private val detector = AVRouteDetector()
    private val search = AVReceiverSearch(detector, center)

    private fun report() = center.postNotificationName(AVRouteDetectorMultipleRoutesDetectedDidChangeNotification, detector)

    @Test fun theDetectorRunsOnlyDuringTheSearch() {
        var changes = 0
        assertFalse(detector.routeDetectionEnabled)
        search.start { changes++ }
        assertTrue(detector.routeDetectionEnabled)
        report()
        assertEquals(1, changes)
        search.stop()
        assertFalse(detector.routeDetectionEnabled)
        report()
        assertEquals(1, changes)
    }

    @Test fun theWholeTargetBelongsToTheSystemButton() {
        val view = routePickerView(RoutePickerPresentation { })
        view.setFrame(CGRectMake(0.0, 0.0, 44.0, 44.0))
        view.layoutIfNeeded()
        assertTrue(view.prioritizesVideoDevices)
        for ((x, y) in listOf(1.0 to 1.0, 43.0 to 1.0, 1.0 to 43.0, 43.0 to 43.0, 22.0 to 22.0))
            assertNotNull(view.hitTest(CGPointMake(x, y), withEvent = null), "$x, $y")
    }

    @Test fun theControlsKnowWhileTheSystemPickerIsOpen() {
        val changes = mutableListOf<Boolean>()
        val presentation = RoutePickerPresentation { changes += it }
        val view = routePickerView(presentation)
        presentation.routePickerViewWillBeginPresentingRoutes(view)
        presentation.routePickerViewDidEndPresentingRoutes(view)
        assertEquals(listOf(true, false), changes)
    }
}
