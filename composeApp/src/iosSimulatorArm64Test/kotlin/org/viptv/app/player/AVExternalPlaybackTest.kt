@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package org.viptv.app.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemLegibleOutput
import platform.AVFoundation.AVPlayerLayer
import platform.AVFoundation.currentItem
import platform.AVFoundation.outputs
import platform.AVFoundation.rate
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSAttributedString
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.create
import kotlin.test.*

class AVExternalPlaybackTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val window = FakePictureWindow()
    private val external = PlayerPicture(window)
    private val video = AVPlayerLayer()
    private val input = PlaybackInput("id", "file:///nonexistent/movie.m3u8")
    private val player = AVPlayer()
    private val signal = FakeExternalSignal()
    private val item get() = assertNotNull(player.currentItem)
    private val AVPlayerItem.legible get() = outputs.single() as AVPlayerItemLegibleOutput

    private fun open(signal: FakeExternalSignal = this.signal) = AVSessionPlayer(input, player, video, external, signal, scope) { }.apply { start() }

    private fun captions(): Pair<AVCaptionLayer, AVEmbeddedCaptions> = AVCaptionLayer().let { it to AVEmbeddedCaptions(it) }

    private fun AVEmbeddedCaptions.deliver(item: AVPlayerItem, seconds: Double, vararg cues: String) =
        legibleOutput(item.legible, cues.map { NSAttributedString.create(string = it) }, emptyList<Any>(), CMTimeMakeWithSeconds(seconds, 600))

    @Test fun theTvDrawsTheCaptionsWhileThePictureIsThereAndThePhoneDrawsThemAgainAfterwards() {
        val playing = open()
        external.sourceReady()
        val onPhone = item.legible
        assertTrue(onPhone.suppressesPlayerRendering)

        signal.change(true)
        assertEquals(ExternalScreen("Living Room"), external.screen)
        assertFalse(item.legible.suppressesPlayerRendering)
        assertNotSame(onPhone, item.legible)
        assertNull(onPhone.delegate)

        signal.change(false)
        assertNull(external.screen)
        assertTrue(item.legible.suppressesPlayerRendering)
        playing.close()
        assertFalse(signal.observed)
    }

    @Test fun thePhoneShowsTheCurrentCueAgainWhenThePictureComesBack() {
        val (layer, captions) = captions()
        val item = AVPlayerItem(uRL = NSURL.fileURLWithPath("/nonexistent/cue.m3u8"))
        captions.attach(item)
        layer.showEmbedded()
        captions.deliver(item, 0.0, "Before")
        captions.follow(true)
        assertEquals("", layer.text)
        captions.follow(false)
        assertEquals("Before", layer.text)

        captions.follow(true)
        captions.deliver(item, 0.0, "During")
        assertEquals("", layer.text)
        captions.follow(false)
        assertEquals("During", layer.text)
    }

    @Test fun aCueThatEndedOnTheTvStaysAway() {
        val layer = AVCaptionLayer()
        layer.showEmbedded()
        layer.deliverEmbedded(listOf("Old"), seconds = 5.0)
        layer.leavePhone()
        layer.returnToPhone(seconds = 600.0)
        assertEquals("", layer.text)
    }

    @Test fun aProviderSubtitleComesBackWithTheCueOfThatMoment() {
        val layer = AVCaptionLayer()
        layer.showExternal()
        layer.setExternal("Before")
        layer.leavePhone()
        assertEquals("", layer.text)
        layer.setExternal("Now")
        assertEquals("", layer.text)
        layer.returnToPhone(seconds = 600.0)
        assertEquals("Now", layer.text)
    }

    @Test fun theNextSourceStartsWithTheCaptionsOfTheTv() {
        val first = open()
        external.sourceReady()
        signal.change(true)
        first.close()
        assertEquals(ExternalScreen("Living Room"), external.screen)

        val nextSignal = FakeExternalSignal()
        val next = open(nextSignal)
        assertFalse(item.legible.suppressesPlayerRendering)
        external.sourceReady()
        assertNull(external.screen)
        assertTrue(item.legible.suppressesPlayerRendering)
        next.close()
        assertFalse(nextSignal.observed)
    }

    @Test fun onePlayerServesEverySourceElsewhereAndEachSourceGetsItsOwnInThePlayer() {
        var elsewhere = false
        val players = AVPlayerSupply { elsewhere }
        val first = players.next()
        val second = players.next()
        assertNotSame(first, second)
        elsewhere = true
        assertSame(second, players.next())
        second.replaceCurrentItemWithPlayerItem(AVPlayerItem(uRL = NSURL.fileURLWithPath("/nonexistent/old.m3u8")))
        elsewhere = false
        assertNotSame(second, players.next())
        assertNull(second.currentItem, "A player that is no longer used stops loading")
        players.release()
    }

    @Test fun theNextSourceTakesOverTheWindowsPlayerWithoutAGap() {
        val first = open()
        val owner = PlaybackOwner(publish = { }, keepsVideoInBackground = { true })
        val firstOwned = OwnedPlayback(first) { }
        owner.open(firstOwned)
        external.sourceReady()
        window.opens()
        val old = item
        assertFalse(old.legible.suppressesPlayerRendering, "The window shows the captions inside the file")

        owner.close(firstOwned)
        first.close()
        assertEquals(old, player.currentItem, "The window needs an item until the next one is there")
        assertEquals(player, video.player)
        assertEquals(0f, player.rate)

        val next = open(FakeExternalSignal())
        assertNotEquals(old, player.currentItem)
        assertEquals(player, video.player)
        assertFalse(item.legible.suppressesPlayerRendering)

        window.system.restoring()
        window.closes()
        assertTrue(item.legible.suppressesPlayerRendering)
        next.close()
        assertNull(player.currentItem)
        assertNull(video.player)
    }

    @Test fun theVideoStaysAttachedInTheBackgroundOnlyWhileTheTvPlays() {
        var onTv = true
        val owner = PlaybackOwner(publish = { }, keepsVideoInBackground = { onTv })
        owner.open(OwnedPlayback(AVOwnedPlayer(player, input, video)) { })
        owner.enteredBackground()
        assertEquals(player, video.player)
        onTv = false
        owner.placeVideo()
        assertNull(video.player)
        owner.enteringForeground()
        assertEquals(player, video.player)
    }

    @Test fun aKeyValueObservationReportsEachChangeUntilItStops() {
        val queue = NSOperationQueue()
        var changes = 0
        val observation = KeyValueObservation(queue, "maxConcurrentOperationCount") { changes++ }
        queue.maxConcurrentOperationCount = 2
        val first = changes
        assertTrue(first > 0)
        queue.maxConcurrentOperationCount = 3
        val second = changes
        assertTrue(second > first)
        observation.stop()
        observation.stop()
        queue.maxConcurrentOperationCount = 4
        assertEquals(second, changes)
    }

    @Test fun thePlayersOwnSignalStartsAndStopsCleanly() {
        val signal = AVExternalPlaybackSignal(player)
        assertFalse(signal.active)
        signal.start { }
        signal.start { }
        signal.stop()
        signal.stop()
        assertNull(signal.screenName)
    }
}
