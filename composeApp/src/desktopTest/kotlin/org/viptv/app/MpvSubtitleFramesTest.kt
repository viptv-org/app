package org.viptv.app

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.viptv.app.player.SubtitleSyncSession
import org.viptv.app.player.mpv.MpvSubtitleFrames
import org.viptv.app.player.mpv.needsMpvFrame
import kotlin.test.*

class MpvSubtitleFramesTest {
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
}
