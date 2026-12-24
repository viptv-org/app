@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app

import org.viptv.app.components.SecureCoverView
import org.viptv.app.components.SecureWindowGuard
import org.viptv.app.components.secureCoverMessage
import org.viptv.app.components.secureCoverTitle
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

    private fun assertPlainCover(cover: SecureCoverView) {
        assertTrue(cover.titleLabel.hidden)
        assertTrue(cover.messageLabel.hidden)
        assertFalse(cover.isAccessibilityElement)
        assertNull(cover.accessibilityLabel)
        assertTrue(cover.accessibilityViewIsModal)
    }

    private fun assertReadableCover(cover: SecureCoverView) {
        assertFalse(cover.titleLabel.hidden)
        assertFalse(cover.messageLabel.hidden)
        assertEquals(secureCoverTitle, cover.titleLabel.text)
        assertEquals(secureCoverMessage, cover.messageLabel.text)
        assertTrue(cover.isAccessibilityElement)
        assertTrue(cover.accessibilityLabel?.contains(secureCoverTitle) == true)
        assertTrue(cover.accessibilityLabel?.contains(secureCoverMessage) == true)
        assertTrue(cover.accessibilityViewIsModal)
        assertTrue(cover.titleLabel.adjustsFontForContentSizeCategory)
        assertTrue(cover.messageLabel.adjustsFontForContentSizeCategory)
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
        assertEquals<Any?>(cover, h.host.subviews.last(), "the cover must be the topmost window subview")
        assertTrue(CGRectEqualToRect(cover.frame, h.host.bounds))
        assertEquals(UIViewAutoresizingFlexibleWidth or UIViewAutoresizingFlexibleHeight, cover.autoresizingMask)
        assertNotNull(cover.backgroundColor)
        assertPlainCover(cover)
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

    @Test fun recordingOrMirroringDoesNotCoverAPinOrPasswordScreen() {
        val h = Harness()
        h.guard.hold()
        h.capture(true)
        assertTrue(h.covers().isEmpty())
        assertFalse(h.guard.hidesReadable)
        h.capture(false)
        h.guard.leave()
    }

    @Test fun recordingOrMirroringCoversAReadableSecretWithTheExplanation() {
        val h = Harness()
        h.guard.hold(readable = true)
        assertTrue(h.covers().isEmpty())
        assertFalse(h.guard.hidesReadable)
        h.capture(true)
        assertReadableCover(h.covers().single())
        assertTrue(h.guard.hidesReadable, "the page gives up its keyboard with the text")
        h.capture(false)
        assertTrue(h.covers().isEmpty())
        assertFalse(h.guard.hidesReadable)
        h.guard.leave(readable = true)
    }

    @Test fun leavingAReadableSecretWhileCapturedRemovesTheCover() {
        val h = Harness()
        h.guard.hold(readable = true)
        h.capture(true)
        assertEquals(1, h.covers().size)
        h.guard.leave(readable = true)
        assertTrue(h.covers().isEmpty())
        assertFalse(h.guard.hidesReadable)
    }

    @Test fun anInactiveSceneShowsThePlainCoverForBothKindsOfHolder() {
        val plain = Harness()
        plain.guard.hold()
        plain.resign()
        assertPlainCover(plain.covers().single())
        plain.activate()
        assertTrue(plain.covers().isEmpty())
        plain.guard.leave()

        val readable = Harness()
        readable.guard.hold(readable = true)
        readable.resign()
        assertPlainCover(readable.covers().single())
        assertFalse(readable.guard.hidesReadable, "AutoFill makes the app inactive and then types into the focused field")
        readable.activate()
        assertTrue(readable.covers().isEmpty())
        readable.guard.leave(readable = true)
    }

    @Test fun returningToActiveWhileCapturedRestoresTheExplanation() {
        val h = Harness()
        h.guard.hold(readable = true)
        h.capture(true)
        assertReadableCover(h.covers().single())
        h.resign()
        assertPlainCover(h.covers().single())
        assertTrue(h.guard.hidesReadable, "the keyboard stays closed until the recording ends")
        h.activate()
        assertReadableCover(h.covers().single())
        h.capture(false)
        assertTrue(h.covers().isEmpty())
        h.guard.leave(readable = true)
    }

    @Test fun theCoverStaysAboveASiblingAddedAfterIt() {
        val h = Harness()
        h.guard.hold()
        h.resign()
        val cover = h.covers().single()
        assertTrue(cover.layer.zPosition > 0.0)
        val sibling = UIView(frame = CGRectMake(0.0, 0.0, 100.0, 100.0))
        h.host.addSubview(sibling)
        assertEquals<Any?>(sibling, h.host.subviews.last())
        assertTrue(cover.layer.zPosition > sibling.layer.zPosition)
        h.center.postNotificationName(UIApplicationWillResignActiveNotification, null)
        assertEquals<Any?>(cover, h.host.subviews.last(), "every update brings the cover back to the front")
        h.activate()
        assertTrue(h.covers().isEmpty())
        h.guard.leave()
    }
}
