@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import platform.AVFoundation.AVRouteDetectorMultipleRoutesDetectedDidChangeNotification
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSNotificationCenter
import kotlin.test.*

class AVScreenPickerTest {
    @Test fun thePlayerOffersNoButtonInTheSimulator() {
        val picker = avScreenPicker()
        picker.controls(true)
        assertFalse(picker.offered)
        picker.controls(false)
        picker.leave()
    }

    @Test fun withoutADetectorNothingIsObserved() {
        val center = NSNotificationCenter()
        val search = AVReceiverSearch(detector = null, center = center)
        var changes = 0
        search.start { changes++ }
        center.postNotificationName(AVRouteDetectorMultipleRoutesDetectedDidChangeNotification, null)
        search.stop()
        assertEquals(0, changes)
        assertFalse(search.found)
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
