@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package org.viptv.app.player

import kotlinx.cinterop.ObjCClass
import kotlinx.cinterop.readValue
import platform.AVFoundation.AVPlayerLayer
import platform.AVKit.AVPictureInPictureController
import platform.AVKit.AVPictureInPictureControllerDelegateProtocol
import platform.CoreGraphics.CGRectZero
import platform.Foundation.NSError
import platform.UIKit.UIColor
import platform.UIKit.UIView
import platform.UIKit.UIViewMeta
import platform.darwin.NSObject

internal class AVPictureView : UIView(frame = CGRectZero.readValue()) {
    companion object : UIViewMeta() {
        override fun layerClass(): ObjCClass = AVPlayerLayer
    }

    val video: AVPlayerLayer get() = layer as AVPlayerLayer

    init { backgroundColor = UIColor.blackColor }

    fun fill(fill: Boolean) { video.videoGravity = fillVideoGravity(fill) }
}

internal class AVPictureWindowDelegate(private val events: PictureWindowEvents) : NSObject(), AVPictureInPictureControllerDelegateProtocol {
    override fun pictureInPictureControllerWillStartPictureInPicture(pictureInPictureController: AVPictureInPictureController) = events.opening()

    override fun pictureInPictureControllerDidStartPictureInPicture(pictureInPictureController: AVPictureInPictureController) = events.opened()

    override fun pictureInPictureController(pictureInPictureController: AVPictureInPictureController, failedToStartPictureInPictureWithError: NSError) = events.failed()

    override fun pictureInPictureController(pictureInPictureController: AVPictureInPictureController,
        restoreUserInterfaceForPictureInPictureStopWithCompletionHandler: (Boolean) -> Unit) =
        restoreUserInterfaceForPictureInPictureStopWithCompletionHandler(events.restoring())

    override fun pictureInPictureControllerDidStopPictureInPicture(pictureInPictureController: AVPictureInPictureController) = events.closed()
}

internal class AVPictureWindow(private val controller: AVPictureInPictureController) : PictureWindow {
    // The controller holds its delegate weakly.
    private var delegate: AVPictureWindowDelegate? = null
    private var possibility: KeyValueObservation? = null

    override val possible: Boolean get() = controller.pictureInPicturePossible

    override fun observe(events: PictureWindowEvents) {
        delegate = AVPictureWindowDelegate(events).also { controller.delegate = it }
        possibility?.stop()
        possibility = KeyValueObservation(controller, "pictureInPicturePossible") { onMainThread(events::changed) }
    }

    override fun start() = controller.startPictureInPicture()

    override fun stop() = controller.stopPictureInPicture()

    override fun arrange(opensOnLeaving: Boolean, skips: Boolean) {
        controller.canStartPictureInPictureAutomaticallyFromInline = opensOnLeaving
        controller.requiresLinearPlayback = !skips
    }

    companion object {
        fun of(video: AVPlayerLayer): AVPictureWindow? =
            if (AVPictureInPictureController.isPictureInPictureSupported()) AVPictureWindow(AVPictureInPictureController(playerLayer = video)) else null
    }
}
