package org.viptv.app

import org.viptv.app.features.player.SegmentAutoSkip
import org.viptv.app.features.player.SkipRun
import org.viptv.app.features.player.TvSkipKind
import org.viptv.app.features.player.TvSkipRange
import org.viptv.app.features.player.endCreditsReached
import org.viptv.app.features.player.skipRuns
import org.viptv.app.features.player.skipsItself
import org.viptv.app.features.player.within
import org.viptv.app.player.PlaybackInput
import kotlin.test.*

class SegmentAutoSkipTest {
    private val intro = TvSkipRange(60_000, 150_000, TvSkipKind.Intro)
    private val openingIntro = TvSkipRange(0, 90_000, TvSkipKind.Intro)
    private val recap = TvSkipRange(0, 60_000, TvSkipKind.Recap)
    private val credits = TvSkipRange(1_290_000, 1_380_000, TvSkipKind.Credits)
    private fun input(position: Long = 0, chosen: Boolean = false) = PlaybackInput("p", "https://media.invalid/v", positionMillis = position, startChosen = chosen)
    private fun only(range: TvSkipRange) = SkipRun(listOf(range))
    private val all: (TvSkipRange) -> Boolean = { true }

    @Test fun naturalPlaybackIntoTheSegmentSkipsIt() {
        val skip = SegmentAutoSkip(); val opened = input(30_000)
        assertNull(skip.due(opened, 59_000, listOf(intro), all))
        assertEquals(only(intro), skip.due(opened, 60_400, listOf(intro), all))
    }

    @Test fun aSeekIntoTheSegmentPlaysIt() {
        val skip = SegmentAutoSkip(); val opened = input(30_000)
        skip.due(opened, 50_000, listOf(intro), all)
        skip.seeked(70_000)
        assertNull(skip.due(opened, 70_000, listOf(intro), all))
        assertNull(skip.due(opened, 120_000, listOf(intro), all), "It keeps playing to its end")
    }

    @Test fun aSeekToTheSegmentStartPlaysIt() {
        val skip = SegmentAutoSkip(); val opened = input(30_000)
        skip.due(opened, 31_000, listOf(intro), all)
        skip.seeked(60_000)
        assertNull(skip.due(opened, 61_000, listOf(intro), all))
    }

    @Test fun aSeekBeforeTheSegmentSkipsItWhenPlaybackReachesIt() {
        val skip = SegmentAutoSkip(); val opened = input(30_000)
        skip.seeked(70_000)
        skip.seeked(40_000)
        assertNull(skip.due(opened, 40_000, listOf(intro), all))
        assertEquals(only(intro), skip.due(opened, 60_100, listOf(intro), all))
    }

    @Test fun resumingInsideTheSegmentPlaysIt() {
        val skip = SegmentAutoSkip(); val opened = input(100_000)
        assertNull(skip.due(opened, 101_000, listOf(intro), all))
    }

    @Test fun nothingSkipsUntilThePlayerReachesTheSavedPlace() {
        val skip = SegmentAutoSkip(); val opened = input(681_796)
        assertNull(skip.due(opened, 0, listOf(openingIntro), all))
        assertNull(skip.due(opened, 70_000, listOf(intro), all))
        assertNull(skip.due(opened, 681_796, listOf(openingIntro, credits), all))
        assertEquals(only(credits), skip.due(opened, 1_290_100, listOf(openingIntro, credits), all))
    }

    @Test fun aViewerWhoGoesBackBeforeTheIntroStillSkipsIt() {
        val skip = SegmentAutoSkip(); val opened = input(681_796)
        opened.place.sought(30_000, chosen = true); skip.seeked(30_000)
        assertNull(skip.due(opened, 30_000, listOf(intro), all))
        assertEquals(only(intro), skip.due(opened, 60_100, listOf(intro), all))
    }

    @Test fun aFreshEpisodeSkipsAnIntroAtZeroEvenWhenTheMarkersArriveLate() {
        val skip = SegmentAutoSkip(); val opened = input()
        assertNull(skip.due(opened, 6_000, emptyList(), all))
        assertEquals(only(openingIntro), skip.due(opened, 8_000, listOf(openingIntro), all))
    }

    @Test fun markersThatArriveAfterTheSegmentLeavePlaybackWhereItIs() {
        val skip = SegmentAutoSkip(); val opened = input(30_000)
        assertNull(skip.due(opened, intro.endMillis - 1, emptyList(), all))
        assertNull(skip.due(opened, intro.endMillis, listOf(intro), all))
        assertNull(skip.due(opened, intro.endMillis + 60_000, listOf(intro), all))
    }

    @Test fun watchFromTheBeginningPlaysAnIntroAtZero() {
        val skip = SegmentAutoSkip(); val opened = input(0, chosen = true)
        assertNull(skip.due(opened, 2_000, listOf(openingIntro), all))
    }

    @Test fun anUndoneSegmentNeverSkipsAgainThisPlayback() {
        val skip = SegmentAutoSkip(); val opened = input(30_000)
        val due = assertNotNull(skip.due(opened, 60_400, listOf(intro), all))
        skip.skipped(due)
        assertEquals(only(intro), skip.notice)
        skip.undo(only(intro)); skip.seeked(intro.startMillis)
        assertNull(skip.notice)
        assertNull(skip.due(opened, 61_000, listOf(intro), all))
        skip.seeked(30_000)
        assertNull(skip.due(opened, 60_400, listOf(intro), all), "Running into it again still plays it")
    }

    @Test fun anUndoneSegmentStaysUndoneWhenItsEndMoves() {
        val skip = SegmentAutoSkip(); val opened = input(1_200_000)
        val due = assertNotNull(skip.due(opened, 1_290_100, listOf(credits), all))
        skip.skipped(due); skip.undo(only(credits)); skip.seeked(1_200_000)
        skip.due(opened, 1_200_100, listOf(credits), all)
        assertNull(skip.due(opened, 1_290_100, listOf(credits).within(1_350_000), all))
    }

    @Test fun aRecapAndAnIntroThatTouchSkipAsOne() {
        val skip = SegmentAutoSkip(); val opened = input()
        val due = assertNotNull(skip.due(opened, 500, listOf(recap, intro), all))
        assertEquals(SkipRun(listOf(recap, intro)), due)
        assertEquals(0L to 150_000L, due.startMillis to due.endMillis)
        skip.skipped(due)
        assertNull(skip.due(opened, 149_000, listOf(recap, intro), all), "Landing short of the end skips nothing again")
        assertNull(skip.due(opened, 150_000, listOf(recap, intro), all))
    }

    @Test fun onlyRangesUpToThreeSecondsApartJoin() {
        fun after(gap: Long) = listOf(recap, TvSkipRange(60_000 + gap, 150_000, TvSkipKind.Intro)).skipRuns().size
        assertEquals(listOf(1, 1, 1, 2), listOf(-20_000L, 0L, 3_000L, 3_001L).map(::after))
    }

    @Test fun storyAndCreditsNeverJoinASkip() {
        val story = intro.copy(mixed = true)
        assertEquals(listOf(only(recap), only(story)), listOf(recap, story).skipRuns())
        val lateRecap = TvSkipRange(1_280_000, 1_290_000, TvSkipKind.Recap)
        assertEquals(listOf(only(lateRecap), only(credits)), listOf(credits, lateRecap).skipRuns())
    }

    @Test fun anIntroReachedFromARecapTheViewerChoseSkipsAlone() {
        val skip = SegmentAutoSkip(); val opened = input(30_000)
        assertNull(skip.due(opened, 31_000, listOf(recap, intro), all))
        assertEquals(only(intro), skip.due(opened, 60_100, listOf(recap, intro), all))
    }

    @Test fun markersThatArriveInTheSecondRangeSkipTheRestOfIt() {
        val skip = SegmentAutoSkip(); val opened = input()
        assertNull(skip.due(opened, 70_000, emptyList(), all))
        assertEquals(only(intro), skip.due(opened, 70_000, listOf(recap, intro), all))
    }

    @Test fun undoingASkipOfBothPlaysBoth() {
        val skip = SegmentAutoSkip(); val opened = input()
        val due = assertNotNull(skip.due(opened, 500, listOf(recap, intro), all))
        skip.skipped(due); skip.undo(due); skip.seeked(due.startMillis)
        for (position in listOf(0L, 59_000L, 60_100L, 149_000L)) assertNull(skip.due(opened, position, listOf(recap, intro), all), "at $position")
    }

    @Test fun aDisabledKindOnlyPlays() {
        val skip = SegmentAutoSkip(); val opened = input(1_200_000)
        assertNull(skip.due(opened, 1_291_000, listOf(credits)) { it.kind != TvSkipKind.Credits })
    }

    @Test fun aNewOpeningOfTheSamePlaybackStartsANewStretch() {
        val skip = SegmentAutoSkip()
        skip.due(input(30_000), 40_000, listOf(intro), all)
        assertNull(skip.due(input(90_000, chosen = true), 91_000, listOf(intro), all))
    }

    @Test fun eachKindFollowsItsSettingAndMixedNeverSkipsItself() {
        val length = 1_800_000L
        assertTrue(intro.skipsItself(intros = true, credits = false, durationMillis = length, nothingFollows = false))
        assertTrue(recap.skipsItself(intros = true, credits = false, durationMillis = length, nothingFollows = false))
        assertFalse(intro.skipsItself(intros = false, credits = true, durationMillis = length, nothingFollows = false))
        assertFalse(intro.copy(mixed = true).skipsItself(intros = true, credits = true, durationMillis = length, nothingFollows = false))
        assertFalse(credits.copy(mixed = true).skipsItself(intros = true, credits = true, durationMillis = length, nothingFollows = true))
        assertFalse(credits.skipsItself(intros = true, credits = false, durationMillis = length, nothingFollows = true))
    }

    @Test fun creditsSkipWhenAScenePlaysAfterThemOrNoEpisodeFollows() {
        assertTrue(credits.skipsItself(intros = false, credits = true, durationMillis = 1_390_001, nothingFollows = false))
        assertFalse(credits.skipsItself(intros = false, credits = true, durationMillis = 1_390_000, nothingFollows = false), "10 s or less is the end")
        assertFalse(credits.skipsItself(intros = false, credits = true, durationMillis = null, nothingFollows = false), "Unknown length is the end")
        assertTrue(credits.skipsItself(intros = false, credits = true, durationMillis = 1_390_000, nothingFollows = true))
        assertFalse(credits.skipsItself(intros = false, credits = true, durationMillis = null, nothingFollows = true), "The end to jump to is not known yet")
    }

    @Test fun openEndedCreditsAreTheEndHoweverFarTheirEstimateFallsShort() {
        val open = credits.copy(openEnded = true)
        assertFalse(open.skipsItself(intros = false, credits = true, durationMillis = 1_800_000, nothingFollows = false))
        assertTrue(open.skipsItself(intros = false, credits = true, durationMillis = 1_800_000, nothingFollows = true))
        assertTrue(listOf(open).endCreditsReached(1_300_000, credits = true, durationMillis = 1_800_000))
    }

    @Test fun segmentsStayWithinTheFile() {
        val open = credits.copy(openEnded = true)
        val ranges = listOf(intro, credits, open)
        assertEquals(ranges, ranges.within(null), "Unknown length")
        assertEquals(listOf(intro, credits.copy(endMillis = 1_350_000), open.copy(endMillis = 1_350_000)), ranges.within(1_350_000))
        assertEquals(listOf(intro, credits, open.copy(endMillis = 1_800_000)), ranges.within(1_800_000))
        assertEquals(ranges.within(1_800_000), ranges.within(1_800_000).within(1_800_000))
        assertEquals(listOf(intro), ranges.within(1_290_000), "Credits that start at the end have nothing to skip")
    }

    @Test fun upNextWaitsPastCreditsThatSkipToAScene() {
        assertFalse(listOf(credits).endCreditsReached(1_300_000, credits = true, durationMillis = 1_800_000))
        assertTrue(listOf(credits).endCreditsReached(1_300_000, credits = false, durationMillis = 1_800_000))
        assertTrue(listOf(credits).endCreditsReached(1_300_000, credits = true, durationMillis = 1_385_000))
        assertTrue(listOf(credits.copy(mixed = true)).endCreditsReached(1_300_000, credits = true, durationMillis = 1_800_000))
        assertFalse(listOf(credits).endCreditsReached(1_200_000, credits = false, durationMillis = 1_800_000))
    }
}
