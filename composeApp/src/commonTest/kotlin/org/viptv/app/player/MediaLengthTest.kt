package org.viptv.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class MediaLengthTest {
    private fun played(vararg positions: Long) = MediaLength().apply { positions.forEach { observe(PlayerFact.Progress(it, null)) } }
    private fun buffered(endMillis: Long) = MediaLength().apply { observe(PlayerFact.Buffered(listOf(BufferedRange(0, endMillis)))) }

    @Test fun mediaReadPastALengthDisprovesIt() {
        assertFalse(buffered(LENGTH + BUFFER_PAST_MILLIS).disproves(LENGTH))
        assertTrue(buffered(LENGTH + BUFFER_PAST_MILLIS + 1).disproves(LENGTH))
    }

    @Test fun aClockThatRunsPastALengthDisprovesIt() {
        assertFalse(played(LENGTH, LENGTH + 500, LENGTH + POSITION_PAST_MILLIS).disproves(LENGTH))
        assertFalse(played(LENGTH + POSITION_PAST_MILLIS - 500, LENGTH + POSITION_PAST_MILLIS).disproves(LENGTH))
        assertTrue(played(LENGTH + POSITION_PAST_MILLIS, LENGTH + POSITION_PAST_MILLIS + 500).disproves(LENGTH))
    }

    @Test fun aPositionThatIsOnlyAskedForDisprovesNothing() {
        assertFalse(played(LENGTH + 600_000).disproves(LENGTH))
        assertFalse(played(10_000, LENGTH + 600_000, LENGTH + 600_000).disproves(LENGTH))
        assertFalse(played(LENGTH + 600_000, 10_000).disproves(LENGTH))
    }

    @Test fun aDisprovedLengthStaysDisprovedAfterAJumpBack() {
        val length = buffered(LENGTH + 60_000)
        length.observe(PlayerFact.Buffered(listOf(BufferedRange(0, 20_000))))
        length.observe(PlayerFact.Progress(10_000, null))
        assertTrue(length.disproves(LENGTH))
        assertFalse(length.disproves(LENGTH + 60_000))
    }

    @Test fun aFinishIsTooEarlyOnceItsLengthIsDisproved() {
        val length = MediaLength()
        length.finished(LENGTH, before = false)
        assertFalse(length.finishedTooEarly)
        length.buffered(LENGTH + 60_000)
        assertTrue(length.finishedTooEarly)
        length.finishTakenBack()
        assertFalse(length.finishedTooEarly)
    }

    @Test fun aTitleThatWasFinishedBeforeStaysFinished() {
        val length = buffered(LENGTH + 60_000)
        length.finished(LENGTH, before = true)
        assertFalse(length.finishedTooEarly)
    }

    @Test fun aFinishAtTheRealEndReplacesTheEarlyOne() {
        val length = buffered(LENGTH + 60_000)
        length.finished(LENGTH, before = false)
        length.finished(LENGTH + 60_000, before = true)
        assertFalse(length.finishedTooEarly)
        length.finished(null, before = true)
        assertFalse(length.finishedTooEarly)
    }

    @Test fun aDisprovedLengthIsReportedAsUnknown() {
        val input = PlaybackInput("film", "https://media.example/film.mkv", durationMillis = LENGTH)
        val progress = PlayerFact.Progress(10_000, LENGTH)
        assertEquals(progress, input.observed(progress))
        assertEquals(LENGTH, input.believedMillis)
        input.observed(PlayerFact.Buffered(listOf(BufferedRange(0, LENGTH + 60_000))))
        assertEquals(PlayerFact.Progress(10_000, null), input.observed(progress))
        assertNull(input.believedMillis)
        assertEquals(PlayerFact.Progress(10_000, LENGTH * 2), input.observed(PlayerFact.Progress(10_000, LENGTH * 2)))
    }

    @Test fun aLiveWindowIsNoLength() {
        val input = PlaybackInput("channel", "https://media.example/live.m3u8", live = true)
        input.observed(PlayerFact.Buffered(listOf(BufferedRange(0, LENGTH + 60_000))))
        assertEquals(PlayerFact.Progress(10_000, LENGTH), input.observed(PlayerFact.Progress(10_000, LENGTH)))
    }

    @Test fun theSameTitleFromTheSameSourceKeepsWhatWasLearned() {
        val lengths = MediaLengths()
        fun of(profile: String?, owner: Any?) = lengths.of(PlaybackInput("film", "https://media.example/film.mkv", profileId = profile, owner = owner))
        val first = of("1", "film from a")
        assertSame(first, of("1", "film from a"))
        for (other in listOf(of("1", "film from b"), of("2", "film from a"), of("1", null))) assertNotSame(first, other)
        assertNotSame(of("1", null), of("1", null))
        repeat(60) { of("1", it) }
        assertNotSame(first, of("1", "film from a"))
    }

    private companion object { const val LENGTH = 2_400_000L }
}
