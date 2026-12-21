package org.viptv.app.player

import kotlin.test.*

class PlaybackKeepAwakeTest {
    private class RecordingBackend : PlaybackAwakeBackend {
        val calls = mutableListOf<String>()
        var acquireFailure: Throwable? = null
        var releaseFailure: Throwable? = null

        override fun acquire() {
            acquireFailure?.let { throw it }
            calls += "acquire"
        }

        override fun release() {
            releaseFailure?.let { throw it }
            calls += "release"
        }
    }

    @Test fun holdsOnceWhilePlayingAndReleasesOnPause() {
        val backend = RecordingBackend()
        val keepAwake = PlaybackKeepAwake(backend)
        val player = Any()

        repeat(3) { keepAwake.hold(player) }
        assertEquals(listOf("acquire"), backend.calls)
        assertEquals(0, backend.calls.count { it == "release" })

        keepAwake.release(player)
        assertEquals(listOf("acquire", "release"), backend.calls)

        repeat(3) { keepAwake.release(player) }
        assertEquals(listOf("acquire", "release"), backend.calls)
    }

    @Test fun reacquiresAfterPauseOrStop() {
        val backend = RecordingBackend()
        val keepAwake = PlaybackKeepAwake(backend)
        val player = Any()

        keepAwake.hold(player)
        keepAwake.release(player)
        keepAwake.hold(player)
        keepAwake.release(player)

        assertEquals(listOf("acquire", "release", "acquire", "release"), backend.calls)
    }

    @Test fun releaseWithoutHoldDoesNothing() {
        val backend = RecordingBackend()
        val keepAwake = PlaybackKeepAwake(backend)

        keepAwake.release(Any())
        keepAwake.releaseAll()

        assertEquals(emptyList(), backend.calls)
    }

    @Test fun staysHeldWhileAnotherPlayerHolderIsActive() {
        val backend = RecordingBackend()
        val keepAwake = PlaybackKeepAwake(backend)
        val first = Any()
        val second = Any()

        keepAwake.hold(first)
        keepAwake.hold(second)
        keepAwake.release(first)

        assertEquals(listOf("acquire"), backend.calls)

        keepAwake.release(second)
        assertEquals(listOf("acquire", "release"), backend.calls)
    }

    @Test fun releaseAllReleasesOnceAndClearsEveryHolder() {
        val backend = RecordingBackend()
        val keepAwake = PlaybackKeepAwake(backend)
        val first = Any()
        val second = Any()

        keepAwake.hold(first)
        keepAwake.hold(second)
        keepAwake.releaseAll()
        assertEquals(listOf("acquire", "release"), backend.calls)

        keepAwake.releaseAll()
        keepAwake.release(first)
        keepAwake.release(second)
        assertEquals(listOf("acquire", "release"), backend.calls)

        keepAwake.hold(first)
        assertEquals(listOf("acquire", "release", "acquire"), backend.calls)
    }

    @Test fun backendFailureNeverBreaksPlaybackOrSticksHeld() {
        val backend = RecordingBackend().apply {
            acquireFailure = IllegalStateException("no screen saver")
        }
        val keepAwake = PlaybackKeepAwake(backend)
        val player = Any()

        keepAwake.hold(player)
        keepAwake.release(player)

        assertEquals(listOf("release"), backend.calls)

        backend.acquireFailure = null
        backend.releaseFailure = IllegalStateException("bus gone")
        keepAwake.hold(player)
        keepAwake.release(player)
        backend.releaseFailure = null
        keepAwake.hold(player)
        keepAwake.release(player)

        assertEquals(listOf("release", "acquire", "acquire", "release"), backend.calls)
    }

    @Test fun followsPauseEndErrorAndBuffering() {
        val backend = RecordingBackend()
        val keepAwake = PlaybackKeepAwake(backend)
        val player = Any()
        fun update(paused: Boolean, status: String) {
            if (playbackKeepsDisplayAwake(paused, status)) keepAwake.hold(player) else keepAwake.release(player)
        }

        update(false, "Opening")
        update(false, "Playing")
        update(false, "Paused")
        update(false, "Playing")
        update(false, "Buffering")
        update(true, "Playing")
        update(false, "Playing")
        update(false, "Ended")
        update(false, "Playing")
        update(false, "Failed")

        assertEquals(
            listOf("acquire", "release", "acquire", "release", "acquire", "release", "acquire", "release"),
            backend.calls,
        )
    }

    @Test fun playingStatusDecisionCoversEveryExitPath() {
        assertFalse(playbackKeepsDisplayAwake(false, "Opening"))
        assertTrue(playbackKeepsDisplayAwake(false, "Playing"))
        assertTrue(playbackKeepsDisplayAwake(false, "Buffering"))
        assertFalse(playbackKeepsDisplayAwake(true, "Playing"))
        assertFalse(playbackKeepsDisplayAwake(false, "Paused"))
        assertFalse(playbackKeepsDisplayAwake(false, "Ended"))
        assertFalse(playbackKeepsDisplayAwake(false, "Failed"))
    }
}
