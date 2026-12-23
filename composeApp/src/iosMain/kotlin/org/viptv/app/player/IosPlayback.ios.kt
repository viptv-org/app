@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import coil3.PlatformContext
import kotlinx.coroutines.CoroutineScope
import org.viptv.app.features.player.PlayerSessionHost
import org.viptv.app.features.player.SessionPlayer
import org.viptv.app.features.settings.DevicePlaybackPreferences
import org.viptv.app.features.settings.DeviceRecord
import org.viptv.app.features.settings.decodeDevicePlayback
import org.viptv.app.features.settings.deviceRecordStore
import platform.AVFAudio.*
import platform.AVFoundation.AVPlayerItemPlaybackStalledNotification
import platform.AVFoundation.AVPlayerRateDidChangeNotification
import platform.AVFoundation.AVPlayerRateDidChangeReasonAppBackgrounded
import platform.AVFoundation.AVPlayerRateDidChangeReasonAudioSessionInterrupted
import platform.AVFoundation.AVPlayerRateDidChangeReasonKey
import platform.AVFoundation.AVPlayerRateDidChangeReasonSetRateCalled
import platform.AVFoundation.AVPlayerRateDidChangeReasonSetRateFailed
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSThread
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIBackgroundTaskInvalid
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time

// Audio session and player notifications can arrive on any thread.
internal fun onMainThread(block: () -> Unit) {
    if (NSThread.isMainThread) block() else dispatch_async(dispatch_get_main_queue()) { block() }
}

internal fun onMainThreadAfter(millis: Long, block: () -> Unit) =
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, millis * NSEC_PER_MSEC.toLong()), dispatch_get_main_queue()) { block() }

internal object IosPlayback : PlayerSessionHost {
    private var nowPlaying: IosNowPlayingSession? = null
    private var busy = false
    private var backgroundTask = UIBackgroundTaskInvalid
    val view = AVPictureView()
    override val picture: PlayerPicture = PlayerPicture(AVPictureWindow.of(view.video), playing = { owner.playing }, moved = { owner.placeVideo() },
        closedByViewer = { owner.windowClosed() }, later = ::onMainThreadAfter)
    private val players: AVPlayerSupply = AVPlayerSupply { picture.elsewhere }
    override val owner: PlaybackOwner = PlaybackOwner(publish = { nowPlaying?.update(it) }, reactivateAudio = IosPlaybackAudioSession::reactivate,
        keepsVideoInBackground = { picture.place != PicturePlace.SoundOnly }, silence = { players.silence() })
    override val externalScreen: ExternalScreen? get() = picture.screen
    override val screenPicker = avScreenPicker()
    private val events = IosPlaybackEvents(owner, picture, background = screenPicker::background).apply { start() }

    override fun settings(): DevicePlaybackPreferences =
        decodeDevicePlayback(deviceRecordStore(PlatformContext.INSTANCE, DeviceRecord.Playback).read())

    override fun player(input: PlaybackInput, scope: CoroutineScope, observe: (PlayerFact) -> Unit): SessionPlayer {
        IosPlaybackAudioSession.hold(this)
        val player = players.next()
        return AVSessionPlayer(input, player, view.video, picture, AVExternalPlaybackSignal(player), scope, observe)
    }

    override fun engage(command: (MediaRemoteCommand, Long?, MediaSeekPhase?) -> Boolean) {
        nowPlaying = IosNowPlayingSession().also { it.start(command) }
    }

    override fun disengage() {
        nowPlaying?.release()
        nowPlaying = null
        picture.leave()
        screenPicker.leave()
        view.video.player = null
        players.release()
        IosPlaybackAudioSession.release(this)
    }

    // iOS kills an app that outlives its background time, so an expired task is not renewed until the work has ended.
    override fun keepRunning(busy: Boolean) {
        if (this.busy == busy) return
        this.busy = busy
        if (busy) backgroundTask = UIApplication.sharedApplication.beginBackgroundTaskWithName("Playback", ::endBackgroundTask)
        else endBackgroundTask()
    }

    override suspend fun showArtwork(artwork: MediaSessionArtwork?) {
        val session = nowPlaying ?: return
        session.setArtwork(artwork, artwork?.url?.let { loadIosNowPlayingArtwork(PlatformContext.INSTANCE, it) })
    }

    private fun endBackgroundTask() {
        val ending = backgroundTask
        backgroundTask = UIBackgroundTaskInvalid
        if (ending != UIBackgroundTaskInvalid) UIApplication.sharedApplication.endBackgroundTask(ending)
    }
}

internal class IosPlaybackEvents(private val owner: PlaybackOwner, private val picture: PlayerPicture, private val center: NSNotificationCenter = NSNotificationCenter.defaultCenter,
    private val background: (Boolean) -> Unit = {}) {
    private var tokens = emptyList<Any>()

    fun start() {
        if (tokens.isNotEmpty()) return
        tokens = listOf(
            on(UIApplicationDidEnterBackgroundNotification) { picture.enteredBackground(); owner.enteredBackground(); background(true) },
            on(UIApplicationWillEnterForegroundNotification) { picture.enteringForeground(); owner.enteringForeground(); background(false) },
            on(UIApplicationDidBecomeActiveNotification) { picture.becameActive() },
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
            AVPlayerRateDidChangeReasonSetRateCalled -> owner.playerMoved()
            else -> owner.refresh()
        }
    }

    private fun NSNotification.number(key: String?): ULong? = (userInfo?.get(key) as? NSNumber)?.unsignedLongValue
}
