package org.viptv.app.features.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class UpNextTest {
    private val parent = MediaIdentity("show", "series", emptyList())
    private fun episode(number: Long, title: String = "Episode $number") = Card(
        MediaIdentity("show-$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        provider_id = "fixture", title = title, badges = emptyList(), parent_identity = parent)

    private val terms = UpNextTerms(next = episode(2), autoplays = true, stillWatchingEpisodes = 3)

    private fun UpNext.offer(terms: UpNextTerms) { this.terms = terms; offer() }
    private fun UpNext.end(terms: UpNextTerms) { status(true); offer(terms) }

    private fun TestScope.count(upNext: UpNext, played: MutableList<Card>) = launch {
        upNext.count({ delay(16); currentTime }) { played += it }
    }

    @Test fun theEndOpensThePanelAndTheCountdownPlaysTheNextEpisodeOnce() = runTest {
        val upNext = UpNext(); val played = mutableListOf<Card>()
        upNext.offer(terms)
        assertNull(upNext.episode)
        upNext.end(terms)
        assertEquals(episode(2), upNext.episode)
        val counting = count(upNext, played)
        advanceTimeBy(2_900)
        assertTrue(upNext.countdown.running)
        assertEquals(emptyList(), played)
        advanceTimeBy(300)
        assertEquals(listOf(episode(2)), played)
        assertNull(upNext.episode)
        assertTrue(counting.isCompleted)
        upNext.offer(terms)
        assertNull(upNext.episode, "The end that was used does not open again")
    }

    @Test fun nothingOpensWithoutANextEpisodeOrAfterAFailure() {
        val upNext = UpNext()
        upNext.end(terms.copy(next = null))
        assertNull(upNext.episode)
        upNext.offer(terms.copy(stopped = true))
        assertNull(upNext.episode)
        upNext.offer(terms)
        assertNotNull(upNext.episode, "A next episode that resolves after the end still opens the panel")
    }

    @Test fun aHeldPanelOpensOnceItIsReleased() {
        val upNext = UpNext()
        upNext.status(true)
        upNext.held = true
        upNext.offer(terms)
        assertNull(upNext.episode)
        upNext.held = false
        upNext.offer()
        assertNotNull(upNext.episode)
    }

    @Test fun withoutAutoplayThePanelWaitsForTheViewer() = runTest {
        val upNext = UpNext(); val played = mutableListOf<Card>()
        upNext.end(terms.copy(autoplays = false))
        count(upNext, played)
        advanceTimeBy(10_000)
        assertNotNull(upNext.episode)
        assertFalse(upNext.countdown.running)
        assertEquals(emptyList(), played)
        assertEquals(episode(2), upNext.take())
        assertNull(upNext.take(), "One panel starts one episode")
    }

    @Test fun switchingAutoplayOffStopsARunningCountdown() = runTest {
        val upNext = UpNext(); val played = mutableListOf<Card>()
        upNext.end(terms)
        count(upNext, played)
        advanceTimeBy(1_000)
        upNext.offer(terms.copy(autoplays = false))
        upNext.offer(terms)
        advanceTimeBy(10_000)
        assertNotNull(upNext.episode)
        assertEquals(emptyList(), played)
    }

    @Test fun aWithdrawnNextEpisodeClosesThePanelAndPlaysNothing() = runTest {
        val upNext = UpNext(); val played = mutableListOf<Card>()
        var withdrawals = 0
        upNext.withdrawn = { withdrawals++ }
        upNext.end(terms)
        count(upNext, played)
        advanceTimeBy(1_000)
        upNext.offer(terms.copy(next = null))
        advanceTimeBy(10_000)
        assertNull(upNext.episode)
        assertEquals(1, withdrawals)
        assertEquals(emptyList(), played)
    }

    @Test fun aNextEpisodeWithdrawnBeforeTheLastTickDoesNotPlay() {
        val upNext = UpNext()
        upNext.end(terms)
        upNext.terms = terms.copy(next = null)
        assertNull(upNext.take())
        upNext.terms = terms.copy(next = episode(3))
        assertNull(upNext.take())
    }

    @Test fun aChangedNextEpisodeGetsItsOwnCountdown() = runTest {
        val upNext = UpNext(); val played = mutableListOf<Card>()
        upNext.end(terms)
        count(upNext, played)
        advanceTimeBy(2_000)
        val first = upNext.countdown
        upNext.offer(terms.copy(next = episode(3)))
        assertEquals(episode(3), upNext.episode)
        assertTrue(first !== upNext.countdown)
        count(upNext, played)
        advanceTimeBy(2_000)
        assertEquals(emptyList(), played)
        advanceTimeBy(1_200)
        assertEquals(listOf(episode(3)), played)
    }

    @Test fun newDetailsOfTheSameEpisodeKeepTheCountdown() {
        val upNext = UpNext()
        upNext.end(terms)
        val countdown = upNext.countdown
        upNext.offer(terms.copy(next = episode(2, title = "Renamed")))
        assertTrue(countdown === upNext.countdown)
        assertEquals("Renamed", upNext.take()?.title)
    }

    @Test fun pausingDuringTheCreditsCancelsButThePauseAtTheEndDoesNot() = runTest {
        val credits = terms.copy(creditsStart = 90_000, creditsReached = true)
        val paused = UpNext(); val played = mutableListOf<Card>()
        paused.paused(false)
        paused.offer(credits)
        count(paused, played)
        advanceTimeBy(1_000)
        paused.paused(true)
        advanceTimeBy(10_000)
        assertNotNull(paused.episode)
        assertEquals(emptyList(), played)

        val ended = UpNext()
        ended.paused(false)
        ended.end(terms)
        count(ended, played)
        runCurrent()
        ended.paused(true)
        advanceTimeBy(3_200)
        assertEquals(listOf(episode(2)), played)
    }

    @Test fun seekingAwayFromTheEndCancelsAndTheNextEndCountsAgain() = runTest {
        val upNext = UpNext(); val played = mutableListOf<Card>()
        upNext.end(terms)
        count(upNext, played)
        advanceTimeBy(1_000)
        upNext.status(false)
        advanceTimeBy(10_000)
        assertEquals(emptyList(), played)
        upNext.dismiss()
        upNext.end(terms)
        assertNotNull(upNext.episode)
        count(upNext, played)
        advanceTimeBy(3_200)
        assertEquals(listOf(episode(2)), played)
    }

    @Test fun aPanelDismissedInTheCreditsReturnsAtTheEndOrAfterSeekingBack() {
        val credits = terms.copy(creditsStart = 90_000, creditsReached = true)
        val upNext = UpNext()
        upNext.offer(credits)
        upNext.dismiss()
        upNext.offer(credits)
        assertNull(upNext.episode)
        upNext.seeked(95_000)
        assertFalse(upNext.due(credits))
        upNext.seeked(10_000)
        assertTrue(upNext.due(credits))
        upNext.dismiss()
        upNext.end(credits)
        assertNotNull(upNext.episode)
        upNext.dismiss()
        upNext.offer(credits)
        assertNull(upNext.episode)
    }

    @Test fun stoppingWithoutACardStillOffersItAtTheCredits() {
        val credits = terms.copy(creditsStart = 90_000, creditsReached = false)
        val upNext = UpNext()
        upNext.offer(credits)
        assertNull(upNext.episode)
        upNext.stop()
        upNext.offer(credits.copy(creditsReached = true))
        assertEquals(episode(2), upNext.episode, "A stop with no card puts nothing away")
    }

    @Test fun stoppingWithAnOpenCreditsCardPutsItAwayUntilTheEnd() {
        val credits = terms.copy(creditsStart = 90_000, creditsReached = true)
        val upNext = UpNext()
        upNext.offer(credits)
        assertEquals(episode(2), upNext.episode)
        upNext.stop()
        assertNull(upNext.episode)
        upNext.offer(credits)
        assertNull(upNext.episode, "The credits card stays away after a stop")
        upNext.end(credits)
        assertEquals(episode(2), upNext.episode, "The end offers it again")
    }

    @Test fun stoppingWithTheEndedEpisodesCardWaitsForTheNextEnd() {
        val upNext = UpNext()
        upNext.end(terms)
        assertEquals(episode(2), upNext.episode)
        upNext.stop()
        assertNull(upNext.episode)
        upNext.offer(terms)
        assertNull(upNext.episode, "The ended card stays away while the episode is still ended")
        upNext.status(false)
        upNext.end(terms)
        assertEquals(episode(2), upNext.episode, "Playing on and ending again offers it again")
    }

    @Test fun theCreditsOpenThePanelUnlessTheySkipThemselvesBeforeMoreScenes() {
        val credits = listOf(TvSkipRange(90_000, 95_000, TvSkipKind.Credits))
        fun terms(position: Long?, skip: Boolean, duration: Long) =
            upNextTerms(episode(2), credits, skip, position, duration, stopped = false, autoplays = true, stillWatchingEpisodes = 3)
        assertTrue(terms(90_000, skip = false, duration = 120_000).creditsReached)
        assertFalse(terms(89_999, skip = false, duration = 120_000).creditsReached)
        assertFalse(terms(null, skip = false, duration = 120_000).creditsReached)
        assertFalse(terms(90_000, skip = true, duration = 120_000).creditsReached)
        assertTrue(terms(90_000, skip = true, duration = 100_000).creditsReached)
    }

    @Test fun threeUntouchedEpisodesAutoplayAndTheFourthAsks() = runTest {
        val stillWatching = StillWatching { 0 }; val played = mutableListOf<Card>()
        stillWatching.playing(episode(1))
        for (number in 2L..4L) {
            val upNext = UpNext(stillWatching)
            upNext.end(terms.copy(next = episode(number)))
            assertFalse(upNext.asking)
            count(upNext, played)
            advanceTimeBy(3_200)
            stillWatching.playing(episode(number))
        }
        assertEquals(listOf(episode(2), episode(3), episode(4)), played)
        val fourth = UpNext(stillWatching)
        fourth.end(terms.copy(next = episode(5)))
        assertTrue(fourth.asking)
        count(fourth, played)
        advanceTimeBy(60_000)
        assertEquals(3, played.size)
        assertEquals(episode(5), fourth.take())
        assertFalse(fourth.asking)
    }

    @Test fun ninetyIdleMinutesAskAndAnInputStartsANewRun() {
        var now = 0L
        val stillWatching = StillWatching { now }
        now = StillWatchingIdleMillis
        val idle = UpNext(stillWatching)
        idle.end(terms)
        assertTrue(idle.asking)
        val off = UpNext(stillWatching)
        off.end(terms.copy(stillWatchingEpisodes = 0))
        assertFalse(off.asking)
        stillWatching.input()
        val touched = UpNext(stillWatching)
        touched.end(terms)
        assertFalse(touched.asking)
    }
}
