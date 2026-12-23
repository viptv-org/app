@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import platform.AVFAudio.*
import platform.AVFoundation.*
import platform.AVKit.AVPlayerViewController
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import kotlin.test.*

class IosPlaybackEventsTest {
    private val center = NSNotificationCenter()
    private val player = AVPlayer()
    private val video = AVPlayerViewController()
    private val facts = mutableListOf<PlayerFact>()
    private val owner = PlaybackOwner(publish = { })
    private val playback = OwnedPlayback(AVOwnedPlayer(player, PlaybackInput("id", "https://media.example/movie.mp4"), video)) { facts += it }
    private val events = IosPlaybackEvents(owner, center)

    @BeforeTest fun open() {
        events.start()
        owner.open(playback)
        owner.compose(playback, paused = false)
        facts.clear()
    }

    @AfterTest fun close() {
        events.stop()
        owner.close(playback)
        player.pause()
    }

    private fun post(name: String?, info: Map<Any?, Any>? = null) = center.postNotificationName(requireNotNull(name), null, info)

    @Test fun theVideoIsDetachedBeforeTheBackgroundNotificationReturns() {
        assertEquals(player, video.player)
        post(UIApplicationDidEnterBackgroundNotification)
        assertNull(video.player)
        post(UIApplicationWillEnterForegroundNotification)
        assertEquals(player, video.player)
    }

    @Test fun avKitLeavesNowPlayingToTheApp() = assertFalse(video.updatesNowPlayingInfoCenter)

    @Test fun aCallPausesThePlayerBeforeItsNotificationReturns() {
        post(AVAudioSessionInterruptionNotification,
            mapOf(AVAudioSessionInterruptionTypeKey to NSNumber(unsignedLong = AVAudioSessionInterruptionTypeBegan)))
        assertEquals(0f, player.rate)
        assertEquals(listOf<PlayerFact>(PlayerFact.Status("Paused")), facts)
    }

    @Test fun aSeekBeforeTheItemIsReadyDoesNotThrow() {
        player.replaceCurrentItemWithPlayerItem(AVPlayerItem(uRL = NSURL.fileURLWithPath("/missing.mp4")))
        owner.seekTo(5_000)
        owner.seekTo(5_000)
        assertEquals(emptyList(), facts)
    }

    @Test fun theSystemResumesAtTheChosenSpeed() {
        owner.changeSpeed(1.5)
        assertEquals(1.5f, player.rate)
        player.pause()
        owner.changeSpeed(1.25)
        assertEquals(0f, player.rate)
        player.play()
        assertEquals(1.25f, player.rate)
    }

    @Test fun stoppedEventsNoLongerReachThePlayer() {
        events.stop()
        post(UIApplicationDidEnterBackgroundNotification)
        assertEquals(player, video.player)
    }
}
