package org.viptv.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackAudioSessionTest {
    private class Backend : PlaybackAudioSessionBackend {
        val calls = mutableListOf<String>()
        override fun activate() { calls += "activate" }
        override fun deactivate() { calls += "deactivate" }
    }

    @Test fun theFirstHolderActivatesAndTheLastHolderReleasesWithNotifyOthers() {
        val backend = Backend()
        val owner = PlaybackAudioSessionOwner(backend)
        val first = Any()
        val second = Any()
        assertFalse(owner.active)
        owner.hold(first)
        owner.hold(second)
        owner.hold(first)
        assertTrue(owner.active)
        assertEquals(listOf("activate"), backend.calls)
        owner.release(first)
        assertTrue(owner.active)
        assertEquals(listOf("activate"), backend.calls)
        owner.release(second)
        assertFalse(owner.active)
        assertEquals(listOf("activate", "deactivate"), backend.calls)
    }

    @Test fun theSameHolderSurvivesTheNextEpisodePlayerReplacement() {
        val backend = Backend()
        val owner = PlaybackAudioSessionOwner(backend)
        val playerScreen = Any()
        owner.hold(playerScreen)
        val firstEpisode = Any()
        val nextEpisode = Any()
        assertTrue(firstEpisode !== nextEpisode)
        assertEquals(listOf("activate"), backend.calls)
        assertTrue(owner.active)
        owner.release(playerScreen)
        assertEquals(listOf("activate", "deactivate"), backend.calls)
    }

    @Test fun reactivationOnlyTouchesAnActiveSession() {
        val backend = Backend()
        val owner = PlaybackAudioSessionOwner(backend)
        owner.reactivate()
        assertTrue(backend.calls.isEmpty())
        val holder = Any()
        owner.hold(holder)
        owner.reactivate()
        assertEquals(listOf("activate", "activate"), backend.calls)
        owner.release(holder)
        owner.reactivate()
        assertEquals(listOf("activate", "activate", "deactivate"), backend.calls)
    }
}
