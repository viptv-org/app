package org.viptv.app.player

import kotlin.test.*

class PlaybackKeepAwakeStateTest {
    @Test fun onlyAPlayingSurfaceKeepsTheScreenAwake() {
        assertTrue(playbackKeepsScreenAwake(hasSurface = true, paused = false, ended = false, stopped = false))
    }

    @Test fun pauseEndErrorAndLeavingReleaseTheScreen() {
        assertFalse(playbackKeepsScreenAwake(hasSurface = false, paused = false, ended = false, stopped = false))
        assertFalse(playbackKeepsScreenAwake(hasSurface = true, paused = true, ended = false, stopped = false))
        assertFalse(playbackKeepsScreenAwake(hasSurface = true, paused = false, ended = true, stopped = false))
        assertFalse(playbackKeepsScreenAwake(hasSurface = true, paused = false, ended = false, stopped = true))
    }

    @Test fun keepAwakeHoldsUntilTheLastHolderReleases() {
        val writes = mutableListOf<Boolean>()
        val state = KeepAwakeState(original = false) { writes += it }
        state.acquire()
        state.acquire()
        state.release()
        state.release()
        assertEquals(listOf(true, false), writes)
    }

    @Test fun keepAwakeReleasesInBackgroundAndReappliesInForeground() {
        val writes = mutableListOf<Boolean>()
        val state = KeepAwakeState(original = false) { writes += it }
        state.acquire()
        state.foreground(false)
        state.foreground(true)
        state.release()
        assertEquals(listOf(true, false, true, false), writes)
    }

    @Test fun keepAwakeLeavesAPreviousDisableUntouched() {
        val writes = mutableListOf<Boolean>()
        val state = KeepAwakeState(original = true) { writes += it }
        state.acquire()
        state.foreground(false)
        state.release()
        assertTrue(writes.isEmpty())
    }

    @Test fun releasingWithoutAHoldChangesNothing() {
        val writes = mutableListOf<Boolean>()
        val state = KeepAwakeState(original = false) { writes += it }
        state.release()
        assertTrue(writes.isEmpty())
    }
}
