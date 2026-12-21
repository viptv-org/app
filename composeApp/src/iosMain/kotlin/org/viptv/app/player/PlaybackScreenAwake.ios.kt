package org.viptv.app.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillResignActiveNotification

@Composable
internal actual fun PlaybackScreenAwake(active: Boolean) {
    IosKeepScreenAwake(active)
}

@Composable
internal fun IosKeepScreenAwake(active: Boolean) {
    DisposableEffect(active) {
        if (active) IdleTimer.acquire()
        onDispose { if (active) IdleTimer.release() }
    }
}

private object IdleTimer {
    private var state: KeepAwakeState? = null
    private var observers: List<Any> = emptyList()

    fun acquire() {
        val existing = state ?: create().also { state = it }
        existing.acquire()
    }

    fun release() {
        val existing = state ?: return
        existing.release()
        if (existing.held) return
        observers.forEach(NSNotificationCenter.defaultCenter::removeObserver)
        observers = emptyList()
        state = null
    }

    private fun create(): KeepAwakeState {
        val application = UIApplication.sharedApplication
        val created = KeepAwakeState(application.idleTimerDisabled) { application.idleTimerDisabled = it }
        created.foreground(application.applicationState == UIApplicationState.UIApplicationStateActive)
        val center = NSNotificationCenter.defaultCenter
        observers = listOf(
            center.addObserverForName(UIApplicationWillResignActiveNotification, null, null) { _ -> created.foreground(false) },
            center.addObserverForName(UIApplicationDidBecomeActiveNotification, null, null) { _ -> created.foreground(true) },
        )
        return created
    }
}
