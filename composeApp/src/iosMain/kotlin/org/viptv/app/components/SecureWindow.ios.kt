@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import org.viptv.app.theme.Palette
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSNotificationCenter
import platform.UIKit.*

internal class SecureCoverView(backgroundColor: UIColor) : UIView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)) {
    init {
        this.backgroundColor = backgroundColor
        autoresizingMask = UIViewAutoresizingFlexibleWidth or UIViewAutoresizingFlexibleHeight
    }
}

internal class SecureWindowGuard(
    private val window: () -> UIWindow?,
    private val center: NSNotificationCenter = NSNotificationCenter.defaultCenter,
    private val isActive: () -> Boolean = { UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive },
    private val isCaptured: () -> Boolean = { UIScreen.mainScreen.captured },
    private val coverColor: UIColor = backgroundColor(),
) {
    private var holders = 0
    private var sceneActive = true
    private var observers: List<Any> = emptyList()
    private var cover: SecureCoverView? = null
    private var coveredWindow: UIWindow? = null

    fun hold() {
        if (holders == 0) {
            sceneActive = isActive()
            observe()
        }
        holders++
        update()
    }

    fun leave() {
        if (holders == 0) return
        holders--
        if (holders == 0) unobserve()
        update()
    }

    private fun observe() {
        if (observers.isNotEmpty()) return
        observers = listOf(
            center.addObserverForName(UIApplicationWillResignActiveNotification, null, null) { _ ->
                sceneActive = false
                update()
            },
            center.addObserverForName(UIApplicationDidBecomeActiveNotification, null, null) { _ ->
                sceneActive = true
                update()
            },
            center.addObserverForName(UIScreenCapturedDidChangeNotification, null, null) { _ -> update() },
        )
    }

    private fun unobserve() {
        observers.forEach(center::removeObserver)
        observers = emptyList()
    }

    private fun update() {
        val target = window()
        if (holders == 0 || (sceneActive && !isCaptured()) || target == null) {
            removeCover()
            return
        }
        val existing = cover
        if (coveredWindow === target && existing != null) {
            existing.setFrame(target.bounds)
            if (existing.superview == null) target.addSubview(existing)
            return
        }
        removeCover()
        val created = SecureCoverView(coverColor)
        created.setFrame(target.bounds)
        target.addSubview(created)
        cover = created
        coveredWindow = target
    }

    private fun removeCover() {
        cover?.removeFromSuperview()
        cover = null
        coveredWindow = null
    }
}

private fun backgroundColor(): UIColor {
    val background = Palette.background
    return UIColor(red = background.red.toDouble(), green = background.green.toDouble(), blue = background.blue.toDouble(), alpha = 1.0)
}

private fun appWindow(): UIWindow? {
    val application = UIApplication.sharedApplication
    val windows = application.connectedScenes.filterIsInstance<UIWindowScene>().flatMap { it.windows.filterIsInstance<UIWindow>() }
    return windows.firstOrNull { it.keyWindow } ?: windows.firstOrNull { !it.hidden } ?: application.keyWindow
}

private val iosSecureWindow = SecureWindowGuard(window = ::appWindow)

@Composable
internal actual fun SecureWindow(secure: Boolean, dialog: Boolean) {
    DisposableEffect(secure) {
        if (secure) iosSecureWindow.hold()
        onDispose { if (secure) iosSecureWindow.leave() }
    }
}
