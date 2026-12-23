@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.viptv.app.player

import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import org.viptv.app.theme.Palette
import platform.AVFoundation.AVRouteDetector
import platform.AVFoundation.AVRouteDetectorMultipleRoutesDetectedDidChangeNotification
import platform.AVKit.AVRoutePickerView
import platform.AVKit.AVRoutePickerViewDelegateProtocol
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIColor
import platform.darwin.NSObject

// The simulator has no route detector, and its Kotlin constructor throws where new() returns null.
internal class AVReceiverSearch(private val detector: AVRouteDetector? = AVRouteDetector.new(),
    private val center: NSNotificationCenter = NSNotificationCenter.defaultCenter) : ReceiverSearch {
    private var token: Any? = null

    override val found: Boolean get() = detector?.multipleRoutesDetected == true

    override fun start(changed: () -> Unit) {
        stop()
        if (detector == null) return
        token = center.addObserverForName(AVRouteDetectorMultipleRoutesDetectedDidChangeNotification, `object` = detector, queue = null) { _ -> onMainThread(changed) }
        detector.routeDetectionEnabled = true
    }

    override fun stop() {
        detector?.routeDetectionEnabled = false
        token?.let(center::removeObserver)
        token = null
    }
}

internal class RoutePickerPresentation(private val changed: (Boolean) -> Unit) : NSObject(), AVRoutePickerViewDelegateProtocol {
    override fun routePickerViewWillBeginPresentingRoutes(routePickerView: AVRoutePickerView) = changed(true)
    override fun routePickerViewDidEndPresentingRoutes(routePickerView: AVRoutePickerView) = changed(false)
}

internal fun routePickerView(presentation: RoutePickerPresentation) = AVRoutePickerView().apply {
    backgroundColor = UIColor.clearColor
    tintColor = Palette.text.toUIColor()
    prioritizesVideoDevices = true
    delegate = presentation
}

internal fun avScreenPicker(search: ReceiverSearch = AVReceiverSearch()) = ExternalScreenPicker(search) { picker, opacity, modifier ->
    // The view holds its delegate weakly.
    val presentation = remember(picker) { RoutePickerPresentation { picker.choosing = it } }
    val accent = Palette.accent
    UIKitView(
        factory = { routePickerView(presentation) },
        modifier = modifier,
        update = {
            it.alpha = opacity().toDouble()
            it.activeTintColor = accent.toUIColor()
        },
        onRelease = { it.delegate = null },
        // Below the canvas the view would cut a hole into the shade behind the controls.
        properties = UIKitInteropProperties(interactionMode = UIKitInteropInteractionMode.NonCooperative, isNativeAccessibilityEnabled = true, placedAsOverlay = true),
    )
}

private fun Color.toUIColor() = UIColor(red = red.toDouble(), green = green.toDouble(), blue = blue.toDouble(), alpha = alpha.toDouble())
