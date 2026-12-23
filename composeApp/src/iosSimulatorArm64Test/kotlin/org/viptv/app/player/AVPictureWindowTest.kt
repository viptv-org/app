@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import kotlinx.cinterop.useContents
import platform.AVFoundation.AVLayerVideoGravityResizeAspect
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerLayer
import platform.AVKit.AVPictureInPictureController
import platform.CoreGraphics.CGRectMake
import platform.Foundation.CFBridgingRetain
import kotlin.test.*

class AVPictureWindowTest {
    // Every initializer throws or returns nil without picture in picture support, and freeing one that was never set up isn't safe.
    @Suppress("DEPRECATION")
    private fun anyController(): AVPictureInPictureController = requireNotNull(AVPictureInPictureController.alloc()).also { CFBridgingRetain(it) }

    @Test fun theVideoIsTheViewsOwnLayerAndFollowsItsSizeAndFill() {
        val view = AVPictureView()
        view.setFrame(CGRectMake(0.0, 0.0, 390.0, 844.0))
        assertEquals(view.layer, view.video)
        assertEquals(844.0, view.video.bounds.useContents { size.height })
        view.fill(false)
        assertEquals(AVLayerVideoGravityResizeAspect, view.video.videoGravity)
        view.fill(true)
        assertEquals(AVLayerVideoGravityResizeAspectFill, view.video.videoGravity)
    }

    @Test fun thePlayerOffersTheButtonOnlyWhereTheDeviceSupportsIt() {
        assertEquals(AVPictureInPictureController.isPictureInPictureSupported(), IosPlayback.picture.offered)
        assertEquals(AVPictureInPictureController.isPictureInPictureSupported(), AVPictureWindow.of(AVPlayerLayer()) != null)
        assertFalse(IosPlayback.picture.enabled, "Nothing plays")
    }

    @Test fun theWindowFollowsThePlayerWhereTheDeviceSupportsIt() {
        val video = AVPlayerLayer().apply { player = AVPlayer() }
        val window = AVPictureWindow.of(video) ?: return
        val picture = PlayerPicture(window)
        assertFalse(picture.enabled)
        picture.open(FakeExternalSignal(), skips = false) { }
        picture.leave()
    }

    @Test fun avKitsEventsMoveThePicture() {
        val controller = anyController()
        var closedByViewer = 0
        val window = FakePictureWindow()
        val picture = PlayerPicture(window, closedByViewer = { closedByViewer++ })
        picture.open(FakeExternalSignal()) { }
        val delegate = AVPictureWindowDelegate(window.system)

        delegate.pictureInPictureControllerWillStartPictureInPicture(controller)
        delegate.pictureInPictureControllerDidStartPictureInPicture(controller)
        assertEquals(PicturePlace.Window, picture.place)
        var restored: Boolean? = null
        delegate.pictureInPictureController(controller, restoreUserInterfaceForPictureInPictureStopWithCompletionHandler = { restored = it })
        delegate.pictureInPictureControllerDidStopPictureInPicture(controller)
        assertEquals(true, restored)
        assertEquals(PicturePlace.Player, picture.place)
        assertEquals(0, closedByViewer)

        delegate.pictureInPictureControllerWillStartPictureInPicture(controller)
        delegate.pictureInPictureControllerDidStopPictureInPicture(controller)
        assertEquals(1, closedByViewer)
    }
}
