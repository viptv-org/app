@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import platform.AVFAudio.*
import platform.AVFoundation.AVPlayerItemPlaybackStalledNotification
import platform.AVFoundation.AVPlayerRateDidChangeNotification
import platform.AVFoundation.AVPlayerRateDidChangeReasonAppBackgrounded
import platform.AVFoundation.AVPlayerRateDidChangeReasonAudioSessionInterrupted
import platform.AVFoundation.AVPlayerRateDidChangeReasonKey
import platform.AVFoundation.AVPlayerRateDidChangeReasonSetRateFailed
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSThread
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

// Audio session and player notifications can arrive on any thread.
internal fun onMainThread(block: () -> Unit) {
    if (NSThread.isMainThread) block() else dispatch_async(dispatch_get_main_queue()) { block() }
}

internal object IosPlayback {
    private var nowPlaying: IosNowPlayingSession? = null
    val owner = PlaybackOwner(publish = { nowPlaying?.update(it) }, reactivateAudio = IosPlaybackAudioSession::reactivate)
    private val events = IosPlaybackEvents(owner)

    fun start(session: IosNowPlayingSession, controls: PlaybackControls) {
        nowPlaying = session
        owner.attach(controls)
        session.start { command, positionMillis, phase -> owner.command(command, positionMillis, phase) }
        events.start()
    }

    fun stop(session: IosNowPlayingSession) {
        if (nowPlaying === session) {
            events.stop()
            owner.release()
            nowPlaying = null
        }
        session.release()
    }
}

internal class IosPlaybackEvents(private val owner: PlaybackOwner, private val center: NSNotificationCenter = NSNotificationCenter.defaultCenter) {
    private var tokens = emptyList<Any>()

    fun start() {
        if (tokens.isNotEmpty()) return
        tokens = listOf(
            on(UIApplicationDidEnterBackgroundNotification) { owner.enteredBackground() },
            on(UIApplicationWillEnterForegroundNotification) { owner.enteringForeground() },
            on(AVAudioSessionInterruptionNotification, ::interrupted),
            on(AVAudioSessionRouteChangeNotification) { notification ->
                if (notification.number(AVAudioSessionRouteChangeReasonKey) == AVAudioSessionRouteChangeReasonOldDeviceUnavailable) owner.audioRouteLost()
            },
            on(AVPlayerRateDidChangeNotification, ::rateChanged),
            on(AVPlayerItemPlaybackStalledNotification) { owner.refresh() },
        )
    }

    fun stop() {
        tokens.forEach(center::removeObserver)
        tokens = emptyList()
    }

    private fun on(name: String?, handle: (NSNotification) -> Unit): Any =
        center.addObserverForName(name, `object` = null, queue = null) { notification -> notification?.let { onMainThread { handle(it) } } }

    private fun interrupted(notification: NSNotification) {
        when (notification.number(AVAudioSessionInterruptionTypeKey)) {
            AVAudioSessionInterruptionTypeBegan ->
                owner.interruptionBegan(notification.number(AVAudioSessionInterruptionReasonKey) == AVAudioSessionInterruptionReasonAppWasSuspended)
            AVAudioSessionInterruptionTypeEnded ->
                owner.interruptionEnded((notification.number(AVAudioSessionInterruptionOptionKey) ?: 0uL) and AVAudioSessionInterruptionOptionShouldResume != 0uL)
        }
    }

    private fun rateChanged(notification: NSNotification) {
        when (notification.userInfo?.get(AVPlayerRateDidChangeReasonKey)) {
            AVPlayerRateDidChangeReasonAudioSessionInterrupted -> owner.interruptionBegan()
            AVPlayerRateDidChangeReasonSetRateFailed, AVPlayerRateDidChangeReasonAppBackgrounded -> owner.playerStoppedByItself()
            else -> owner.refresh()
        }
    }

    private fun NSNotification.number(key: String?): ULong? = (userInfo?.get(key) as? NSNumber)?.unsignedLongValue
}
