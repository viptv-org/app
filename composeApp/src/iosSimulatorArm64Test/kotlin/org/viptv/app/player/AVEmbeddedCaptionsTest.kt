@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package org.viptv.app.player

import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemLegibleOutput
import platform.AVFoundation.outputs
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSAttributedString
import platform.Foundation.NSURL
import platform.Foundation.create
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_queue_get_label
import kotlinx.cinterop.toKString
import kotlin.test.*

class AVEmbeddedCaptionsTest {
    private fun attributed(text: String): NSAttributedString = NSAttributedString.create(string = text)

    private fun item(name: String): AVPlayerItem = AVPlayerItem(uRL = NSURL.fileURLWithPath("/nonexistent/$name.m3u8"))

    private fun AVEmbeddedCaptions.deliver(output: AVPlayerItemLegibleOutput, vararg cues: String) =
        legibleOutput(output, cues.map(::attributed), emptyList<Any>(), CMTimeMakeWithSeconds(0.0, 600))

    @Test fun earlyCallbacksRespectTheAdjustedPlayheadEvenWhilePaused() {
        val layer = AVCaptionLayer()
        val captions = AVEmbeddedCaptions(layer)
        val item = item("delayed")
        captions.attach(item)
        val output = item.outputs.single() as AVPlayerItemLegibleOutput
        layer.showEmbedded()
        captions.render(-0.1)
        captions.deliver(output, "First")
        assertEquals("", layer.text)
        captions.render(0.0)
        assertEquals("First", layer.text)
        captions.legibleOutput(output, listOf(attributed("Second")), emptyList<Any>(), CMTimeMakeWithSeconds(2.0, 600))
        assertEquals("First", layer.text)
        captions.render(2.0)
        assertEquals("Second", layer.text)
        captions.legibleOutput(output, listOf(attributed("Replacement")), emptyList<Any>(), CMTimeMakeWithSeconds(2.0, 600))
        assertEquals("Replacement", layer.text)
        captions.render(1.9)
        assertEquals("First", layer.text)
        captions.outputSequenceWasFlushed(output)
        captions.render(2.1)
        assertEquals("", layer.text)
        captions.close()
    }

    @Test fun manualOffsetAppliesBeforeTheFirstTickAfterAFlushOrScreenReturn() {
        val layer = AVCaptionLayer()
        val captions = AVEmbeddedCaptions(layer) { 2_000_000L }
        val item = item("manual")
        captions.attach(item)
        val phone = item.outputs.single() as AVPlayerItemLegibleOutput
        captions.outputSequenceWasFlushed(phone)
        captions.deliver(phone, "Delayed")
        assertEquals("", layer.text)
        captions.follow(true)
        val tv = item.outputs.single() as AVPlayerItemLegibleOutput
        captions.deliver(tv, "During")
        captions.follow(false)
        assertEquals("", layer.text)
        captions.render(1.9)
        assertEquals("", layer.text)
        captions.render(2.0)
        assertEquals("During", layer.text)
        captions.close()
    }

    @Test fun aScreenChangeKeepsOnlyTheDisplayedCueAndRejectsLateCallbacks() {
        val layer = AVCaptionLayer()
        val captions = AVEmbeddedCaptions(layer)
        val item = item("handoff")
        captions.attach(item)
        val phone = item.outputs.single() as AVPlayerItemLegibleOutput
        captions.deliver(phone, "Visible")
        captions.legibleOutput(phone, listOf(attributed("Queued")), emptyList<Any>(), CMTimeMakeWithSeconds(1.0, 600))
        assertEquals("Visible", layer.text)
        captions.follow(true)
        val external = item.outputs.single() as AVPlayerItemLegibleOutput
        captions.deliver(phone, "Stale")
        assertEquals("", layer.text)
        captions.follow(false)
        captions.render(1.0)
        assertEquals("Visible", layer.text)
        captions.deliver(external, "Too late")
        assertEquals("Visible", layer.text)
        val current = item.outputs.single() as AVPlayerItemLegibleOutput
        captions.legibleOutput(current, emptyList<Any>(), emptyList<Any>(), CMTimeMakeWithSeconds(1.0, 600))
        assertEquals("", layer.text)
        captions.close()
    }

    @Test fun aCueDeliveredBeforeTheFirstSelectionShowsAndSelectionKeepsIt() {
        val captions = AVCaptionLayer()
        captions.deliverEmbedded(listOf("Early cue"))
        assertEquals("Early cue", captions.text)
        captions.showEmbedded()
        assertEquals("Early cue", captions.text)
    }

    @Test fun aCueIsShownAndAnEmptyDeliveryClearsIt() {
        val captions = AVCaptionLayer()
        captions.showEmbedded()
        captions.deliverEmbedded(listOf("First cue"))
        assertEquals("First cue", captions.text)
        captions.deliverEmbedded(emptyList())
        assertEquals("", captions.text)
        captions.deliverEmbedded(listOf("Second cue"))
        captions.deliverEmbedded(listOf(""))
        assertEquals("", captions.text)
    }

    @Test fun twoSimultaneousCuesKeepTheirOrderAndLineBreaks() {
        val captions = AVCaptionLayer()
        captions.showEmbedded()
        captions.deliverEmbedded(listOf("First line\nSecond line", "Another cue"))
        assertEquals("First line\nSecond line\nAnother cue", captions.text)
    }

    @Test fun aFlushClearsTheOldCueAndTheCurrentOneComesBack() {
        val captions = AVCaptionLayer()
        captions.showEmbedded()
        captions.deliverEmbedded(listOf("Old cue"))
        captions.flushEmbedded()
        assertEquals("", captions.text)
        captions.deliverEmbedded(listOf("Current cue"))
        assertEquals("Current cue", captions.text)
        captions.deliverEmbedded(listOf("Current cue"))
        assertEquals("Current cue", captions.text)
    }

    @Test fun subtitlesOffHidesTheCueAndIgnoresLaterEmbeddedDeliveries() {
        val captions = AVCaptionLayer()
        captions.showEmbedded()
        captions.deliverEmbedded(listOf("Cue"))
        captions.hide()
        assertEquals("", captions.text)
        captions.deliverEmbedded(listOf("Late delivery"))
        assertEquals("", captions.text)
    }

    @Test fun switchingBetweenEmbeddedAndExternalNeverShowsBoth() {
        val captions = AVCaptionLayer()
        captions.showEmbedded()
        captions.deliverEmbedded(listOf("Embedded cue"))
        assertEquals("Embedded cue", captions.text)
        captions.showExternal()
        assertEquals("", captions.text)
        captions.setExternal("External cue")
        assertEquals("External cue", captions.text)
        captions.deliverEmbedded(listOf("Late embedded cue"))
        assertEquals("External cue", captions.text)
        captions.showEmbedded()
        assertEquals("", captions.text)
        captions.setExternal("Late external cue")
        assertEquals("", captions.text)
        captions.deliverEmbedded(listOf("Embedded cue again"))
        assertEquals("Embedded cue again", captions.text)
    }

    @Test fun theNextItemReplacesTheOutputAndClearsTheOldCue() {
        val layer = AVCaptionLayer()
        val captions = AVEmbeddedCaptions(layer)
        val firstItem = item("first")
        captions.attach(firstItem)
        val firstOutput = firstItem.outputs.single() as AVPlayerItemLegibleOutput
        assertTrue(firstOutput.suppressesPlayerRendering)
        assertEquals("com.apple.main-thread", dispatch_queue_get_label(dispatch_get_main_queue())?.toKString())
        assertEquals("com.apple.main-thread", dispatch_queue_get_label(firstOutput.delegateQueue)?.toKString())
        assertNotNull(firstOutput.delegate)

        layer.showEmbedded()
        captions.deliver(firstOutput, "Old cue")
        assertEquals("Old cue", layer.text)
        captions.legibleOutput(firstOutput, emptyList<Any>(), emptyList<Any>(), CMTimeMakeWithSeconds(0.0, 600))
        assertEquals("", layer.text)
        captions.deliver(firstOutput, "Old cue")
        captions.outputSequenceWasFlushed(firstOutput)
        assertEquals("", layer.text)
        captions.deliver(firstOutput, "Old cue")
        assertEquals("Old cue", layer.text)

        val secondItem = item("second")
        captions.attach(secondItem)
        assertEquals("", layer.text)
        assertTrue(firstItem.outputs.isEmpty())
        assertNull(firstOutput.delegate)
        val secondOutput = secondItem.outputs.single() as AVPlayerItemLegibleOutput
        assertNotSame(firstOutput, secondOutput)
        assertTrue(secondOutput.suppressesPlayerRendering)

        layer.showEmbedded()
        captions.deliver(firstOutput, "Late old cue")
        assertEquals("", layer.text)
        captions.deliver(secondOutput, "Next cue")
        assertEquals("Next cue", layer.text)
    }

    @Test fun closingThePlayerDetachesTheOutputAndIgnoresLateDeliveries() {
        val layer = AVCaptionLayer()
        val captions = AVEmbeddedCaptions(layer)
        val item = item("closing")
        captions.attach(item)
        val output = item.outputs.single() as AVPlayerItemLegibleOutput
        layer.showEmbedded()
        captions.deliver(output, "Cue")
        assertEquals("Cue", layer.text)

        captions.close()
        assertEquals("", layer.text)
        assertTrue(item.outputs.isEmpty())
        assertNull(output.delegate)
        captions.deliver(output, "Late cue")
        assertEquals("", layer.text)

        val other = item("after-close")
        captions.attach(other)
        assertTrue(other.outputs.isEmpty())
    }
}
