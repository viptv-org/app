@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app

import org.viptv.app.components.SecureCoverView
import org.viptv.app.components.SecureWindowGuard
import platform.CoreGraphics.CGRectEqualToRect
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSNotificationCenter
import platform.UIKit.*
import kotlin.test.*

class SecureWindowIosTest {
    private class Harness {
        val host = UIWindow(frame = CGRectMake(0.0, 0.0, 390.0, 844.0))
        val center = NSNotificationCenter()
        var active = true
        var captured = false
        val guard = SecureWindowGuard(window = { host }, center = center, isActive = { active }, isCaptured = { captured })

        init {
            host.addSubview(UIView(frame = CGRectMake(0.0, 0.0, 390.0, 844.0)))
        }

        fun covers(): List<SecureCoverView> = host.subviews.filterIsInstance<SecureCoverView>()

        fun resign() {
            active = false
            center.postNotificationName(UIApplicationWillResignActiveNotification, null)
        }

        fun activate() {
            active = true
            center.postNotificationName(UIApplicationDidBecomeActiveNotification, null)
        }

        fun capture(on: Boolean) {
            captured = on
            center.postNotificationName(UIScreenCapturedDidChangeNotification, null)
        }
    }

    @Test fun noHolderNeverAddsACover() {
        val h = Harness()
        h.resign()
        assertTrue(h.covers().isEmpty())
        h.capture(true)
        assertTrue(h.covers().isEmpty())
        h.activate()
        assertTrue(h.covers().isEmpty())
    }

    @Test fun oneHolderCoversTheWholeWindowSynchronouslyWhenInactiveAndUncoversOnActive() {
        val h = Harness()
        h.guard.hold()
        assertTrue(h.covers().isEmpty())
        h.resign()
        val cover = h.covers().single()
        assertTrue(h.host.subviews.last() === cover, "the cover must be the topmost window subview")
        assertTrue(CGRectEqualToRect(cover.frame, h.host.bounds))
        assertEquals(UIViewAutoresizingFlexibleWidth or UIViewAutoresizingFlexibleHeight, cover.autoresizingMask)
        assertNotNull(cover.backgroundColor)
        h.activate()
        assertTrue(h.covers().isEmpty())
        h.guard.leave()
    }

    @Test fun twoHoldersKeepTheCoverUntilTheLastHolderLeaves() {
        val h = Harness()
        h.guard.hold()
        h.guard.hold()
        h.resign()
        assertEquals(1, h.covers().size)
        h.guard.leave()
        assertEquals(1, h.covers().size)
        h.guard.leave()
        assertTrue(h.covers().isEmpty())
    }

    @Test fun oneRemainingHolderStillCoversTheNextResign() {
        val h = Harness()
        h.guard.hold()
        h.guard.hold()
        h.guard.leave()
        h.resign()
        assertEquals(1, h.covers().size)
        h.activate()
        assertTrue(h.covers().isEmpty())
        h.guard.leave()
    }

    @Test fun aHolderLeavingWhileInactiveRemovesTheCover() {
        val h = Harness()
        h.guard.hold()
        h.resign()
        assertEquals(1, h.covers().size)
        h.guard.leave()
        assertTrue(h.covers().isEmpty())
        h.guard.hold()
        assertEquals(1, h.covers().size)
        h.activate()
        assertTrue(h.covers().isEmpty())
        h.guard.leave()
    }

    @Test fun recordingOrMirroringCoversTheActiveWindowUntilItEnds() {
        val h = Harness()
        h.guard.hold()
        assertTrue(h.covers().isEmpty())
        h.capture(true)
        assertEquals(1, h.covers().size)
        h.activate()
        assertEquals(1, h.covers().size)
        h.capture(false)
        assertTrue(h.covers().isEmpty())
        h.guard.leave()
    }
}
