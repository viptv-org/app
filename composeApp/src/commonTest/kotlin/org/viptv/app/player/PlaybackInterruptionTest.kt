package org.viptv.app.player

import kotlin.test.Test
import kotlin.test.assertEquals

class PlaybackInterruptionTest {
    private class Harness {
        val calls = mutableListOf<String>()
        val handler = PlaybackInterruptionHandler(
            play = { calls += "play" },
            pause = { calls += "pause" },
            reactivate = { calls += "reactivate" },
        )
    }

    @Test fun aCallWhilePlayingPausesAndResumesOnlyWithShouldResume() {
        val on = Harness()
        on.handler.began(playing = true)
        assertEquals(listOf("pause"), on.calls)
        on.handler.ended(shouldResume = false)
        assertEquals(listOf("pause"), on.calls)
        on.calls.clear()
        on.handler.began(playing = true)
        on.handler.ended(shouldResume = true)
        assertEquals(listOf("pause", "reactivate", "play"), on.calls)
    }

    @Test fun anInterruptionWhilePausedNeverStartsPlayback() {
        val on = Harness()
        on.handler.began(playing = false)
        on.handler.ended(shouldResume = true)
        assertEquals(emptyList(), on.calls)
    }

    @Test fun anEndedInterruptionWithoutABeginDoesNotResume() {
        val on = Harness()
        on.handler.ended(shouldResume = true)
        assertEquals(emptyList(), on.calls)
    }

    @Test fun unpluggingHeadphonesPausesOnlyWhilePlaying() {
        val on = Harness()
        on.handler.routeLost(playing = false)
        assertEquals(emptyList(), on.calls)
        on.handler.routeLost(playing = true)
        assertEquals(listOf("pause"), on.calls)
    }

    @Test fun unpluggingHeadphonesDuringAnInterruptionCancelsTheResume() {
        val on = Harness()
        on.handler.began(playing = true)
        on.handler.routeLost(playing = false)
        on.handler.ended(shouldResume = true)
        assertEquals(listOf("pause"), on.calls)
    }
}
