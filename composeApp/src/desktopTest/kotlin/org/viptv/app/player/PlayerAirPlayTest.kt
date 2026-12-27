package org.viptv.app.player

import kotlin.test.*

class PlayerAirPlayTest {
    private val safari = FakeSafari()
    private val airPlay = PlayerAirPlay { safari.clock }
    private val page = FakePage(safari, airPlay)
    private val reopened = mutableListOf<Long>()

    private fun film(id: String, atMillis: Long = 0, offsetMillis: Long = 0, gateway: Boolean = true, live: Boolean = false) =
        PlaybackInput(id, "https://media.example.test/$id.m3u8", positionMillis = atMillis, timelineOffsetMillis = offsetMillis,
            durationMillis = if (live) null else 7_200_000L, live = live, remoteSeek = if (gateway) { place -> reopened += place } else null)

    private fun playing(input: PlaybackInput = film("film", 1_800_000), page: FakePage = this.page): FakeVideoElement {
        page.show(input)
        safari.settle()
        return page.element!!
    }

    private fun onTv(input: PlaybackInput = film("film", 1_800_000)): FakeVideoElement = playing(input).also {
        page.pickTv()
        safari.settle()
        assertEquals(AirPlayPhase.OnTv, airPlay.phase, "the TV has the picture")
        page.reported.clear()
    }

    @Test fun choosingATvSwitchesTheSameElementToItsOwnPlaybackBeforeTheEventReturns() {
        val element = playing()
        element.play(5_000)
        safari.tvPicked = true
        var engineAfterTheEvent = FakeEngine.None
        element.onRoute = { airPlay.wirelessChanged(it); if (it && engineAfterTheEvent == FakeEngine.None) engineAfterTheEvent = element.engine }
        element.route(true)
        safari.settle()
        assertEquals(FakeEngine.Native, engineAfterTheEvent, "WebKit drops an incompatible player 500 ms later, so the switch can't wait")
        assertEquals(1_805_000, element.position, "the picture goes on where it was")
        assertFalse(element.paused, "it keeps playing")
        assertEquals(1, safari.elements.size)
    }

    @Test fun theFallThatEveryLoadOnATvBringsIsNotTheTvLeaving() {
        val element = playing()
        val route = mutableListOf<Boolean>()
        element.onRoute = { route += it; airPlay.wirelessChanged(it) }
        page.pickTv()
        safari.settle()
        page.pass(30_000)
        assertEquals(listOf(true, false, true), route, "the order WebKit sends")
        assertEquals(AirPlayPhase.OnTv, airPlay.phase)
        assertEquals(FakeEngine.Native, element.engine, "it stays on the TV")
        assertEquals(2, element.loads, "one load for the page and one for the TV")
        assertNull(airPlay.notice)
    }

    @Test fun noPlaceIsReportedUntilTheTvReachesTheCarriedPlace() {
        val element = playing()
        element.play(5_000)
        page.reported.clear()
        page.pickTv()
        safari.settle()
        element.play(1_000)
        page.leaveTv()
        page.pass(2_000)
        element.play(1_000)
        assertTrue(page.reported.isNotEmpty())
        assertTrue(page.reported.all { it >= 1_805_000 }, "a place before the carried one reached the app: ${page.reported}")
    }

    @Test fun aTvChosenWhileTheTitleStillOpensStartsAtTheTitlesPlace() {
        page.show(film("film", 1_800_000))
        safari.tvPicked = true
        page.element!!.routeBeforeOpening(true)
        safari.settle()
        assertEquals(FakeEngine.Native, page.element!!.engine)
        assertEquals(AirPlayPhase.OnTv, airPlay.phase)
        assertEquals(1_800_000, page.element!!.position)
        assertTrue(page.reported.all { it >= 1_800_000 }, "${page.reported}")
    }

    @Test fun pausedStaysPausedOnTheTvAndBack() {
        val element = playing()
        page.follow(true)
        page.pickTv()
        safari.settle()
        assertEquals(AirPlayPhase.OnTv, airPlay.phase)
        assertTrue(element.paused, "paused on the TV")
        safari.clock += AIRPLAY_EARLY_DROP_MILLIS
        page.leaveTv()
        safari.settle()
        page.pass(1_000)
        assertEquals(FakeEngine.Hls, element.engine)
        assertTrue(element.paused, "paused on the page")
        assertEquals(1_800_000, element.position)
        assertNull(airPlay.notice)
    }

    @Test fun leavingTheTvPlaysOnAtItsLastPlaceEvenWhenTheElementHasReset() {
        val element = onTv()
        element.play(60_000)
        page.pass(6_000)
        element.position = 0
        element.play(0)
        page.leaveTv()
        safari.settle()
        page.pass(1_000)
        assertEquals(AirPlayPhase.Off, airPlay.phase)
        assertEquals(FakeEngine.Hls, element.engine)
        assertEquals(1_860_000, element.position)
        assertFalse(element.paused)
        assertNull(airPlay.notice, "ending it on purpose says nothing")
        assertTrue(page.reported.all { it >= 1_800_000 }, "${page.reported}")
    }

    @Test fun aPlayerThatResetsAsTheTvGoesCostsNeitherThePlaceNorThePlayback() {
        val element = onTv()
        element.play(60_000)
        page.pass(6_000)
        page.reported.clear()
        page.leaveTv()
        element.reset()
        safari.settle()
        page.pass(1_000)
        assertEquals(FakeEngine.Hls, element.engine)
        assertEquals(1_860_000, element.position)
        assertFalse(page.paused, "the viewer never paused")
        assertFalse(element.paused)
        element.play(1_000)
        assertTrue(page.reported.isNotEmpty())
        assertTrue(page.reported.all { it >= 1_860_000 }, "the title's start reached the app: ${page.reported}")
    }

    @Test fun aPlayerThatResetsBeforeTheTvIsGoneKeepsThePlace() {
        val element = onTv()
        element.play(60_000)
        page.pass(6_000)
        page.reported.clear()
        element.reset()
        safari.settle()
        page.leaveTv()
        safari.settle()
        page.pass(1_000)
        assertEquals(1_860_000, element.position)
        assertTrue(page.reported.all { it >= 1_860_000 }, "${page.reported}")
    }

    @Test fun aPauseFromTheTvPausesThePageAndStaysAfterTheTv() {
        val element = onTv()
        page.pass(6_000)
        element.pause()
        assertTrue(page.paused, "the TV's own remote paused it")
        page.leaveTv()
        safari.settle()
        page.pass(1_000)
        assertEquals(FakeEngine.Hls, element.engine)
        assertTrue(element.paused)
    }

    @Test fun aSeekNextEpisodeAnotherSourceAndTryAgainKeepTheElementOnTheTv() {
        val element = onTv()
        val phases = mutableSetOf<Boolean>()
        for ((step, next) in listOf("reopened lease" to film("film-seek", 0, offsetMillis = 3_000_000), "another source" to film("film-other", 3_000_000))) {
            page.show(next)
            phases += airPlay.active
            safari.settle()
            assertSame(element, page.element, step)
            assertEquals(next.uri, element.uri, step)
            assertEquals(FakeEngine.Native, element.engine, step)
            assertEquals(AirPlayPhase.OnTv, airPlay.phase, step)
        }
        for ((step, next) in listOf("next episode" to film("episode-2"), "Try again" to film("episode-2-again", 40_000))) {
            page.leave()
            safari.settle()
            phases += airPlay.active
            assertFalse(element.released, "$step: the element waits for the next title")
            assertTrue(element.paused, "$step: the old title does not play on")
            page.show(next, paused = false)
            safari.settle()
            assertSame(element, page.element, step)
            assertEquals(AirPlayPhase.OnTv, airPlay.phase, step)
            assertFalse(element.paused, step)
        }
        assertEquals(setOf(true), phases, "the button stays lit throughout")
        assertEquals(1, safari.elements.size)
        assertNull(airPlay.notice)
        assertTrue(page.reported.none { it in 1..39_999 }, "${page.reported}")
    }

    @Test fun aNewTitleOnTheTvReportsItsFirstPicture() {
        onTv()
        val before = page.presented
        page.leave()
        page.show(film("episode-2", 600_000))
        assertEquals(before, page.presented)
        safari.settle()
        assertEquals(before + 1, page.presented)
    }

    @Test fun withoutATvEveryTitleGetsItsOwnElement() {
        val first = playing()
        page.show(film("film-seek", 0, offsetMillis = 3_000_000))
        safari.settle()
        assertNotSame(first, page.element)
        assertTrue(first.released)
        page.pickTv()
        safari.settle()
        safari.clock += AIRPLAY_EARLY_DROP_MILLIS
        page.leaveTv()
        safari.settle()
        page.pass(1_000)
        val second = page.element!!
        page.show(film("episode-2"))
        safari.settle()
        assertNotSame(second, page.element)
        assertTrue(second.released)
        assertEquals(FakeEngine.Hls, page.element!!.engine)
    }

    @Test fun aSeekInsideWhatTheTvCanReachOpensNoNewLease() {
        val element = onTv(film("film", 60_000, offsetMillis = 1_800_000))
        element.seekableMillis = 0L..600_000L
        page.seek(2_100_000)
        safari.settle()
        assertEquals(300_000, element.position)
        assertEquals(emptyList(), reopened)
        page.seek(3_600_000)
        assertEquals(listOf(3_600_000L), reopened, "past it the lease reopens")
        page.seek(1_000_000)
        assertEquals(listOf(3_600_000L, 1_000_000L), reopened, "before it too")
    }

    @Test fun onThePageASeekStillReopensTheLease() {
        playing()
        page.seek(1_900_000)
        assertEquals(listOf(1_900_000L), reopened)
    }

    @Test fun aTvThatGoesAwayWithinSecondsBringsThePictureBackWithTheNotice() {
        val element = onTv()
        page.pass(2_000)
        page.leaveTv()
        safari.settle()
        page.pass(1_000)
        assertEquals(FakeEngine.Hls, element.engine)
        assertEquals(1_800_000, element.position)
        assertFalse(element.paused)
        assertEquals("Couldn't play on the TV. Playing here.", airPlay.notice)
    }

    @Test fun aRouteThatOnlyFlickersKeepsTheTv() {
        val element = onTv()
        page.pass(10_000)
        element.route(false)
        safari.settle()
        element.pause()
        page.pass(500)
        element.route(true)
        safari.settle()
        assertFalse(page.paused)
        assertFalse(element.paused, "it plays on")
        page.pass(5_000)
        assertEquals(AirPlayPhase.OnTv, airPlay.phase)
        assertEquals(FakeEngine.Native, element.engine)
        assertEquals(2, element.loads)
    }

    @Test fun aFailedSwitchPlaysOnThePageAndDoesNotTryAgainByItself() {
        safari.nativePlays = false
        val element = playing()
        element.play(5_000)
        page.pickTv()
        safari.settle()
        page.pass(30_000)
        assertEquals(FakeEngine.Hls, element.engine)
        assertEquals(3, element.loads, "page, TV, page")
        assertEquals(1_805_000, element.position)
        assertFalse(element.paused, "it was playing, so it plays")
        assertEquals("Couldn't play on the TV. Playing here.", airPlay.notice)
        assertEquals(0, page.failures)
        assertFalse(airPlay.active)
        element.route(false)
        safari.settle()
        safari.nativePlays = true
        airPlay.choose()
        safari.settle()
        assertEquals(AirPlayPhase.OnTv, airPlay.phase, "the button tries again")
    }

    @Test fun aTvThatNeverTakesThePictureGivesItBack() {
        safari.tvTakesNative = false
        val element = playing()
        page.pickTv()
        safari.settle()
        assertEquals(AirPlayPhase.Starting, airPlay.phase)
        page.follow(true)
        page.pass(60_000)
        assertEquals(AirPlayPhase.Starting, airPlay.phase, "a paused picture has nothing to prove")
        page.follow(false)
        page.pass(AIRPLAY_PICKUP_MILLIS)
        assertEquals(FakeEngine.Hls, element.engine)
        assertEquals(1_800_000, element.position)
        assertEquals(AIRPLAY_NOTICE_TEXT, airPlay.notice)
    }

    @Test fun aPictureThatNeverOpensGoesBackToThePage() {
        val element = playing()
        safari.tvPicked = true
        airPlay.wirelessChanged(true)
        page.airPlay.tick(AIRPLAY_LANDING_MILLIS)
        safari.settle()
        assertEquals(FakeEngine.Hls, element.engine)
        assertEquals(1_800_000, element.position)
        assertEquals(AIRPLAY_NOTICE_TEXT, airPlay.notice)
    }

    @Test fun whereThePageAlreadyPlaysTheFileItselfNothingReloads() {
        val native = FakePage(safari, airPlay, viaHls = false)
        val element = playing(page = native)
        element.play(5_000)
        native.pickTv()
        safari.settle()
        assertEquals(AirPlayPhase.OnTv, airPlay.phase)
        element.play(60_000)
        native.pass(6_000)
        native.leaveTv()
        safari.settle()
        native.pass(1_000)
        assertEquals(AirPlayPhase.Off, airPlay.phase)
        assertEquals(1, element.loads)
        assertEquals(1_865_000, element.position)
        native.pickTv()
        safari.settle()
        native.show(film("episode-2"))
        safari.settle()
        assertSame(element, native.element)
        assertEquals(AirPlayPhase.OnTv, airPlay.phase)
    }

    @Test fun aFileThePagePlaysItselfGoesOnWhereTheTvWasWhenThePlayerResets() {
        val native = FakePage(safari, airPlay, viaHls = false)
        val element = playing(page = native)
        native.pickTv()
        safari.settle()
        element.play(60_000)
        native.pass(6_000)
        native.reported.clear()
        native.leaveTv()
        element.reset()
        safari.settle()
        native.pass(1_000)
        assertEquals(AirPlayPhase.Off, airPlay.phase)
        assertEquals(1, element.loads)
        assertEquals(1_860_000, element.position)
        assertFalse(element.paused)
        assertFalse(native.paused)
        assertTrue(native.reported.all { it >= 1_860_000 }, "${native.reported}")
    }

    @Test fun resumingAfterTheLeaseIdledOutReopensAtTheKeptPlaceInTheSameElement() {
        val element = onTv()
        element.play(60_000)
        page.follow(true)
        safari.clock += 60_000
        page.follow(false)
        assertEquals(emptyList(), reopened, "a short pause just plays on")
        page.follow(true)
        safari.clock += 121_000
        page.follow(false)
        assertEquals(listOf(1_860_000L), reopened)
        page.show(film("film-again", 0, offsetMillis = 1_860_000), paused = false)
        safari.settle()
        assertSame(element, page.element)
        assertEquals(AirPlayPhase.OnTv, airPlay.phase)
        assertFalse(element.paused)
    }

    @Test fun aLeaseLostWhilePausedReopensOnlyOnResume() {
        val element = onTv()
        element.play(60_000)
        page.follow(true)
        safari.clock += 30_000
        element.fail()
        assertEquals(emptyList(), reopened, "a paused player opens no sessions")
        assertEquals(0, page.failures)
        page.follow(false)
        assertEquals(listOf(1_860_000L), reopened)
    }

    @Test fun aLeaseLostWhilePlayingReopensOnceAndThenGoesBackToThePage() {
        val element = onTv()
        element.play(60_000)
        element.fail()
        assertEquals(listOf(1_860_000L), reopened)
        page.show(film("film-again", 0, offsetMillis = 1_860_000))
        safari.settle()
        element.fail()
        safari.settle()
        assertEquals(1, reopened.size)
        assertEquals(FakeEngine.Hls, element.engine)
        assertEquals(AIRPLAY_NOTICE_TEXT, airPlay.notice)
        assertEquals(0, page.failures)
    }

    @Test fun anErrorAfterThePictureCameBackIsAnOrdinaryFailure() {
        safari.nativePlays = false
        val element = playing()
        page.pickTv()
        safari.settle()
        element.fail()
        assertEquals(1, page.failures)
    }

    @Test fun closingThePlayerReleasesTheElement() {
        val shown = onTv()
        airPlay.close()
        page.leave()
        assertTrue(shown.released, "closed with a title on the TV")

        val other = PlayerAirPlay { safari.clock }
        val second = FakePage(safari, other)
        second.show(film("film"))
        safari.settle()
        second.pickTv()
        safari.settle()
        val held = second.element!!
        second.leave()
        assertFalse(held.released)
        other.close()
        assertTrue(held.released, "closed between two titles")
    }

    @Test fun aTvThatLeavesBetweenTwoTitlesFreesTheElement() {
        val held = onTv()
        page.leave()
        safari.settle()
        safari.tvPicked = false
        held.route(false)
        safari.settle()
        page.show(film("episode-2"))
        safari.settle()
        assertTrue(held.released)
        assertNotSame(held, page.element)
        assertEquals(FakeEngine.Hls, page.element!!.engine)
        assertEquals(AirPlayPhase.Off, airPlay.phase)
    }

    @Test fun liveGoesToTheTvAndBackWithoutAPlace() {
        val element = playing(film("channel", live = true))
        element.position = 40_000
        page.pickTv()
        safari.settle()
        assertEquals(AirPlayPhase.OnTv, airPlay.phase)
        page.pass(6_000)
        page.leaveTv()
        safari.settle()
        page.pass(1_000)
        assertEquals(AirPlayPhase.Off, airPlay.phase)
        assertEquals(FakeEngine.Hls, element.engine)
        assertNull(airPlay.notice)
    }

    @Test fun theChosenTrackIsFoundAgainByLanguageAndName() {
        fun track(id: Int, language: String?, name: String?) = PlaybackTrack(id, name ?: "Track $id", selected = false, language = language, name = name)
        val native = listOf(track(0, "en", "English"), track(1, "eng", "Commentary"), track(2, "fr", null), track(3, null, "Isolated score"))
        assertEquals(1, native.like(track(7, "en", "Commentary"))?.id)
        assertEquals(0, native.like(track(7, "en", "Stereo"))?.id)
        assertEquals(2, native.like(track(7, "fr", "Forced"))?.id)
        assertEquals(3, native.like(track(7, null, "Isolated score"))?.id)
        assertNull(native.like(track(7, "de", "Deutsch")))
        assertNull(native.like(track(7, null, "Another")))
        assertNull(native.like(null))
    }
}
