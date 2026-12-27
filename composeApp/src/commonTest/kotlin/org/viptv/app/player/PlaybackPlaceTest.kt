package org.viptv.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackPlaceTest {
    private val length = 1_440_000L
    private val half = 720_000L

    private fun at(positionMillis: Long, durationMillis: Long? = length) = PlayerFact.Progress(positionMillis, durationMillis)

    private fun PlaybackPlace.plays(vararg positions: Long): PlayerFact.Progress {
        positions.forEach { observe(at(it)) }
        return at(positions.last())
    }

    private fun PlaybackPlace.saves(vararg positions: Long): Long? = toSave(plays(*positions))?.positionMillis

    @Test fun aStartThatLandsFarBeforeItsTargetSavesNothing() {
        val place = PlaybackPlace(half)
        assertNull(place.saves(0, 500, 15_000))
        assertNull(place.saves(300_000, 689_999))
        assertEquals(half, place.toTrack(at(15_000)).positionMillis)
        assertEquals(half, place.toReopen(at(15_000)))
    }

    @Test fun thePositionReportedWhileOpeningIsNotALanding() {
        val place = PlaybackPlace(half)
        assertNull(place.saves(half, half, 0, 500, 15_000))
    }

    private fun PlaybackPlace.missedStarts(vararg positions: Long) = positions.toList().mapNotNull { observe(at(it)); missedStart(at(it)) }

    @Test fun aStartThatPlaysFromTheBeginningIsNamedOnceItMoves() {
        assertEquals(emptyList(), PlaybackPlace(half).missedStarts(half, half, 0, 0, 900))
        assertEquals(listOf(half), PlaybackPlace(half).missedStarts(half, half, 0, 500, 1_000, 1_500, 15_000, 35_000))
    }

    @Test fun aStartThatReachesItsPlaceMissedNothing() {
        assertEquals(emptyList(), PlaybackPlace(half).missedStarts(0, 0, half, half + 500, 0, 1_000, 2_000))
        assertEquals(emptyList(), PlaybackPlace(half).missedStarts(0, half - 4_000, half, half + 5_000))
        assertEquals(emptyList(), PlaybackPlace(half).missedStarts(600_000, 601_000, 602_000))
        assertEquals(emptyList(), PlaybackPlace(0).missedStarts(0, 1_000, 2_000))
        assertNull(PlaybackPlace(half).missedStart(at(5_000, durationMillis = 20_000)))
    }

    @Test fun theViewersOwnSeekEndsTheStart() {
        val place = PlaybackPlace(half)
        place.missedStarts(0, 500)
        place.sought(5_000, chosen = true)
        assertEquals(emptyList(), place.missedStarts(5_000, 6_000, 7_000))
    }

    @Test fun playingOnToTheTargetSavesAgain() {
        val place = PlaybackPlace(half)
        assertNull(place.saves(0, 500))
        assertEquals(695_000, place.saves(690_000, 695_000))
        assertEquals(695_500, place.saves(695_500))
    }

    @Test fun aStartThatLandsNearItsTargetSavesFromTheFirstReport() {
        val place = PlaybackPlace(half)
        assertEquals(half - 4_000, place.saves(half - 4_000))
        assertEquals(half - 3_000, place.saves(half - 3_000))
    }

    @Test fun aStartFromTheBeginningAlwaysSaves() {
        assertEquals(500, PlaybackPlace(0).saves(0, 500))
        assertEquals(500, PlaybackPlace(20_000).saves(500))
    }

    @Test fun theViewersOwnSeekMovesThePlaceEitherWay() {
        val place = PlaybackPlace(half)
        place.plays(half, half + 500)
        place.sought(60_000, chosen = true)
        assertEquals(60_500, place.saves(60_000, 60_500))
        place.sought(1_200_000, chosen = true)
        assertEquals(1_200_500, place.saves(1_200_000, 1_200_500))
    }

    @Test fun theViewersOwnSeekAfterAMissedStartSavesFromThere() {
        val place = PlaybackPlace(half)
        assertNull(place.saves(0, 500))
        place.sought(100_000, chosen = true)
        assertEquals(100_500, place.saves(100_000, 100_500))
    }

    @Test fun aSeekThatFallsBackKeepsTheLastPlaceReached() {
        val place = PlaybackPlace(half)
        place.plays(half, half + 500)
        place.sought(1_200_000, chosen = true)
        assertEquals(half + 500, place.saves(1_200_000, 0, 500, 15_000))
        assertEquals(half + 500, place.toTrack(at(15_000)).positionMillis)
        assertEquals(1_200_000, place.toReopen(at(15_000)))
    }

    @Test fun skippingTheIntroNeverStandsInForTheViewersChoice() {
        val place = PlaybackPlace(half)
        place.plays(0, 500)
        place.sought(90_000, chosen = false)
        assertNull(place.saves(90_000, 90_500, 120_000))
        assertEquals(half, place.toReopen(at(120_000)))
    }

    @Test fun skippingTheIntroOfATitlePlayedFromTheBeginningSaves() {
        val place = PlaybackPlace(0)
        place.plays(0, 500, 10_000)
        place.sought(90_000, chosen = false)
        assertEquals(90_500, place.saves(90_000, 90_500))
    }

    @Test fun startingOverAfterAMissedStartSaves() {
        val place = PlaybackPlace(half)
        assertNull(place.saves(0, 500))
        place.sought(0, chosen = true)
        assertEquals(1_000, place.saves(1_000))
    }

    @Test fun aFileShorterThanTheTargetIsReachedAtItsEnd() {
        val place = PlaybackPlace(half)
        val end = at(600_000, 600_000)
        assertFalse(place.missed(end))
        assertTrue(place.missed(at(500_000, 600_000)))
    }

    @Test fun anUnknownLengthStillMissesTheTarget() {
        val place = PlaybackPlace(half)
        assertTrue(place.missed(at(15_000, null)))
        assertFalse(place.missed(at(half, null)))
    }

    @Test fun aRefusedSeekLeavesThePlaceAsItWas() {
        val missed = PlaybackPlace(half)
        assertNull(missed.saves(0, 500))
        missed.sought(60_000, chosen = true)
        missed.sought(90_000, chosen = true)
        missed.refused()
        assertNull(missed.saves(1_000, 1_500))
        assertEquals(half, missed.toReopen(at(1_500)))
        val playing = PlaybackPlace(0)
        playing.plays(0, 500)
        playing.sought(60_000, chosen = true)
        playing.refused()
        assertEquals(1_500, playing.saves(1_000, 1_500))
    }

    @Test fun aCutIsThePlaceUnlessTheViewerWantedALaterOne() {
        val playing = PlaybackPlace(half)
        playing.plays(half, half + 500)
        assertEquals(750_000, playing.cutAt(750_000))
        playing.sought(1_000_000, chosen = true)
        assertEquals(1_000_000, playing.cutAt(750_000))
        assertEquals(1_000_000, PlaybackPlace(1_000_000).cutAt(750_000))
    }

    @Test fun aSeekThatLandedIsNotUndoneByALaterRefusal() {
        val place = PlaybackPlace(half)
        place.plays(half, half + 500)
        place.sought(60_000, chosen = true)
        place.plays(60_000, 60_500)
        place.sought(90_000, chosen = true)
        place.refused()
        assertEquals(61_000, place.saves(61_000))
    }

    @Test fun onlyTheViewersOwnSkipIsAChosenPlace() {
        val place = PlaybackPlace(half)
        assertNull(place.chosen)
        place.sought(90_000, chosen = false)
        assertNull(place.chosen)
        place.sought(0, chosen = true)
        assertEquals(0, place.chosen)
        place.sought(60_000, chosen = true)
        assertEquals(60_000, place.chosen)
        place.refused()
        assertEquals(half, place.chosen)
    }
}
