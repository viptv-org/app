package org.viptv.app.player

import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillResignActiveNotification

internal actual fun playbackAwakeKeeper(): PlaybackKeepAwake = IosPlaybackAwakeKeeper

private val IosPlaybackAwakeKeeper = PlaybackKeepAwake(IosPlaybackAwakeBackend())

private class IosPlaybackAwakeBackend : PlaybackAwakeBackend {
    private var state: KeepAwakeState? = null
    private var observers: List<Any> = emptyList()

    override fun acquire() {
        val current = state ?: create().also { state = it }
        current.acquire()
    }

    override fun release() {
        val current = state ?: return
        current.release()
        if (current.held) return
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
