package org.viptv.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.viptv.app.player.SubtitleSyncSession
import org.viptv.app.player.mpv.MpvSubtitleFrames
import org.viptv.app.player.mpv.mpvDelayMatches
import org.viptv.app.player.mpv.needsMpvFrame
import org.viptv.app.player.mpv.selectBufferedSubtitle
import kotlin.test.*

class MpvSubtitleFramesTest {
    @Test fun delayReadbackAllowsNativeFloatRoundingButRejectsAnUnappliedStep() {
        assertTrue(mpvDelayMatches(32.1, 32.099998))
        assertTrue(mpvDelayMatches(-119.9, -119.900002))
        assertFalse(mpvDelayMatches(-119.9, -119.8))
        assertFalse(mpvDelayMatches(0.1, 0.0))
        assertFalse(mpvDelayMatches(0.0, null))
    }

    @Test fun aPausedSelectionReadsOnlyBufferedCuesThenRestoresTheOffset() {
        val applied = mutableListOf<Pair<String, String>>()
        selectBufferedSubtitle(2, 3.5, "1.7") { name, value -> applied += name to value }
        assertEquals(listOf("sub-delay" to "-3.5", "sid" to "2", "sub-delay" to "1.7"), applied)
        applied.clear()
        selectBufferedSubtitle(1, null, "0.0") { name, value -> applied += name to value }
        assertEquals(listOf("sid" to "1"), applied)
    }

    @Test fun aRefusedSelectionRestoresTheOffsetEvenAtThePreviewLimit() {
        val applied = mutableListOf<Pair<String, String>>()
        assertFailsWith<IllegalStateException> {
            selectBufferedSubtitle(1, 90.0, "-0.1") { name, value ->
                if (name == "sid") error("refused")
                applied += name to value
            }
        }
        assertEquals(listOf("sub-delay" to "-10.0", "sub-delay" to "-0.1"), applied)
    }

    @Test fun changingOnlyTheOffsetRequiresOneRenderAtTheSameVideoPosition() {
        assertFalse(needsMpvFrame(videoChanged = false, surfaceChanged = false, requested = 1L, rendered = 1L))
        assertTrue(needsMpvFrame(videoChanged = false, surfaceChanged = false, requested = 2L, rendered = 1L))
        assertFalse(needsMpvFrame(videoChanged = false, surfaceChanged = false, requested = 2L, rendered = 2L))
        assertTrue(needsMpvFrame(videoChanged = true, surfaceChanged = false, requested = 2L, rendered = 2L))
        assertTrue(needsMpvFrame(videoChanged = false, surfaceChanged = true, requested = 2L, rendered = 2L))
    }

    @Test fun aResetIsNotConfirmedByThePreviousFrame() = runBlocking {
        var wakes = 0
        val frames = MpvSubtitleFrames { wakes++ }
        val sync = SubtitleSyncSession()
        sync.manualDelay(-1_700_000)
        sync.rendered(sync.requests.value, 12_100_000)
        val before = frames.requested
        sync.resetTiming()
        val reset = sync.requests.value
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            frames.refresh()
            sync.rendered(reset, 12_100_000)
        }
        assertEquals(1, wakes)
        frames.drawn(before)
        yield()
        assertFalse(waiting.isCompleted)
        assertTrue(sync.ui.value.applying)
        assertEquals(-1_700_000L, sync.ui.value.appliedUs)
        frames.drawn(frames.requested)
        waiting.await()
        assertFalse(sync.ui.value.applying)
        assertEquals(0L, sync.ui.value.appliedUs)
    }

    @Test fun aSupersededUploadCannotAcknowledgeTheNewerOffset() = runBlocking {
        val frames = MpvSubtitleFrames {}
        val first = async(start = CoroutineStart.UNDISPATCHED) { frames.refresh() }
        val queued = frames.requested
        first.cancelAndJoin()
        val second = async(start = CoroutineStart.UNDISPATCHED) { frames.refresh() }
        frames.drawn(queued)
        yield()
        assertFalse(second.isCompleted)
        frames.drawn(frames.requested)
        second.await()
    }

    @Test fun aQueuedImageIsOutOfDateAsSoonAsThePropertyWriteBegins() = runBlocking {
        val native = CompletableDeferred<Unit>()
        var redraws = 0
        val frames = MpvSubtitleFrames { redraws++ }
        val old = frames.requested
        val reset = async(start = CoroutineStart.UNDISPATCHED) {
            frames.refresh { native.await() }
        }
        assertTrue(frames.writing)
        assertNotEquals(old, frames.requested)
        frames.drawn(old)
        assertEquals(0, redraws)
        native.complete(Unit)
        yield()
        assertFalse(frames.writing)
        assertEquals(1, redraws)
        assertFalse(reset.isCompleted)
        frames.drawn(frames.requested)
        reset.await()
    }
}
