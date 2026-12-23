@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import platform.AVFAudio.*
import platform.AVFoundation.*
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import kotlin.test.*

class IosPlaybackEventsTest {
    private val center = NSNotificationCenter()
    private val player = AVPlayer()
    private val video = AVPlayerLayer()
    private val window = FakePictureWindow(possible = false)
    private val facts = mutableListOf<PlayerFact>()
    private val picture: PlayerPicture = PlayerPicture(window, playing = { owner.playing }, moved = { owner.placeVideo() }, closedByViewer = { owner.windowClosed() })
    private val owner: PlaybackOwner = PlaybackOwner(publish = { }, keepsVideoInBackground = { picture.place != PicturePlace.SoundOnly })
    private val playback = OwnedPlayback(AVOwnedPlayer(player, PlaybackInput("id", "https://media.example/movie.mp4"), video)) { facts += it }
    private val events = IosPlaybackEvents(owner, picture, center)

    @BeforeTest fun open() {
        events.start()
        picture.open(FakeExternalSignal()) { }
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

    @Test fun theVideoStaysAttachedWhileTheWindowMayStillOpenAndReturnsToThePlayer() {
        window.allow(true)
        post(UIApplicationDidEnterBackgroundNotification)
        assertEquals(player, video.player)
        window.opens()
        assertEquals(player, video.player)
        post(UIApplicationWillEnterForegroundNotification)
        assertEquals(0, window.stops)
        post(UIApplicationDidBecomeActiveNotification)
        assertEquals(1, window.stops)
        window.closes()
        assertEquals(1f, player.rate)
        assertEquals(player, video.player)
    }

    @Test fun closingTheWindowOutsideTheAppPausesAndDetachesTheVideo() {
        window.allow(true)
        post(UIApplicationDidEnterBackgroundNotification)
        window.opens()
        window.closes()
        assertEquals(0f, player.rate)
        assertNull(video.player)
        assertEquals(listOf<PlayerFact>(PlayerFact.Status("Paused")), facts)
    }

    @Test fun aRateTheSystemSetsReachesTheApp() {
        val setRate = mapOf<Any?, Any>(AVPlayerRateDidChangeReasonKey to requireNotNull(AVPlayerRateDidChangeReasonSetRateCalled))
        player.pause()
        post(AVPlayerRateDidChangeNotification, setRate)
        player.play()
        post(AVPlayerRateDidChangeNotification, setRate)
        assertEquals(listOf<PlayerFact>(PlayerFact.Status("Paused"), PlayerFact.Status("Playing")), facts)
    }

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
