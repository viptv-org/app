package org.viptv.app.player

import kotlin.test.*

class BrowserAirPlayTest {
    private class FakeElement(val key: String) {
        var input: PlaybackInput? = null
        var engine: BrowserPlaybackEngine = BrowserPlaybackEngine.Hls
        var positionMillis = 0L
        var paused = false
        var readyState = 0
        var seeking = false

        fun load(input: PlaybackInput, engine: BrowserPlaybackEngine, carry: AirPlayCarry) {
            this.input = input
            this.engine = engine
            paused = carry.paused
            positionMillis = 0
            readyState = 0
            seeking = false
        }
    }

    private class Elements {
        val created = mutableListOf<FakeElement>()
        private val byKey = mutableMapOf<String, FakeElement>()

        fun forInput(lifetime: BrowserElementLifetime, inputId: String): FakeElement =
            byKey.getOrPut(lifetime.keyFor(inputId)) { FakeElement(inputId).also { created += it } }

        fun only(): FakeElement = created.single()
    }

    private fun input(id: String, positionMillis: Long = 0, live: Boolean = false, offsetMillis: Long = 0,
        remoteSeek: ((Long) -> Unit)? = null) =
        PlaybackInput(id, "https://gateway.test/media/viewer/token-$id/index.m3u8", mimeType = playbackMimeType("hls"),
            positionMillis = positionMillis, timelineOffsetMillis = offsetMillis, durationMillis = 300_000,
            live = live, remoteSeek = remoteSeek)

    private fun carry(placeMillis: Long?, paused: Boolean = false) = AirPlayCarry(
        placeMillis = placeMillis, paused = paused, speed = 1.0, volume = 1f, muted = false)

    private fun BrowserAirPlay.land(target: PlaybackInput, mediaMillis: Long, durationMillis: Long? = 300_000,
        readyState: Int = 4, seeking: Boolean = false, paused: Boolean = false): PlayerFact.Progress? {
        metadata(target)
        return progress(target, mediaMillis, durationMillis, readyState, seeking, paused)
    }

    private fun withHlsPlayingAt(titleMillis: Long, input: PlaybackInput = input("film")): BrowserAirPlay {
        val airPlay = BrowserAirPlay()
        airPlay.setSupported(true)
        airPlay.setAvailable(true)
        airPlay.sourceLoaded(input, BrowserPlaybackEngine.Hls, 0, false)
        assertNotNull(airPlay.progress(input, titleMillis, 300_000, 4, false, false))
        return airPlay
    }

    @Test fun aSwapNeverReportsZeroBeforeTheNativePlayerReachesTheCarriedPlace() {
        val input = input("film")
        val airPlay = withHlsPlayingAt(100_000, input)
        val reported = mutableListOf<Long>()
        fun record(fact: PlayerFact.Progress?) { fact?.let { reported += it.positionMillis } }

        record(airPlay.progress(input, 100_000, 300_000, 4, false, false))
        val action = assertIs<AirPlayAction.SwapToNative>(airPlay.wirelessChanged(true, input, carry(100_000), false))
        assertEquals(100_000, action.carry.placeMillis)
        assertEquals(BrowserAirPlayPhase.SwappingNative, airPlay.phase)

        record(airPlay.progress(input, 100_000, 300_000, 4, false, false))
        record(airPlay.progress(input, 0, 300_000, 4, false, false))
        record(airPlay.progress(input, 20_000, 300_000, 4, false, false))
        assertTrue(reported.isEmpty(), "the old source's place or a zero is never saved during the swap: $reported")
        assertEquals(100_000, airPlay.placeToReopen())

        airPlay.metadata(input)
        assertNull(airPlay.progress(input, 0, 300_000, 4, false, false))
        assertNull(airPlay.progress(input, 100_000, 300_000, 1, false, false))
        assertNull(airPlay.progress(input, 100_000, 300_000, 4, true, false))
        assertTrue(reported.isEmpty())
        assertEquals(100_000, airPlay.placeToReopen())

        record(airPlay.progress(input, 100_000, 300_000, 4, false, false))
        assertEquals(listOf(100_000L), reported)
        assertEquals(BrowserAirPlayPhase.NativeAirPlay, airPlay.phase)
        assertEquals(100_000, airPlay.lastGoodNativeMillis)
        record(airPlay.progress(input, 103_000, 300_000, 4, false, false))
        assertEquals(listOf(100_000L, 103_000L), reported)
        assertEquals(103_000, airPlay.lastGoodNativeMillis)
    }

    @Test fun aSeekNextEpisodeOrReopenedLeaseKeepsTheOneElementWhileAirPlayIsActive() {
        val lifetime = BrowserElementLifetime()
        val elements = Elements()
        val airPlay = BrowserAirPlay()
        val first = input("episode-1")
        val element = elements.forInput(lifetime, first.id)
        lifetime.activate(lifetime.keyFor(first.id))
        airPlay.sourceLoaded(first, BrowserPlaybackEngine.Hls, 0, false)
        assertNotNull(airPlay.progress(first, 60_000, 300_000, 4, false, false))
        assertIs<AirPlayAction.SwapToNative>(airPlay.wirelessChanged(true, first, carry(60_000), false))
        element.load(first, BrowserPlaybackEngine.Native, carry(60_000))
        assertNotNull(airPlay.land(first, 60_000))

        val seek = input("episode-1-reopened", positionMillis = 120_000)
        val seekAction = assertIs<AirPlayAction.LoadNativeInput>(airPlay.inputChanged(seek, false, carry(120_000)))
        assertSame(element, elements.forInput(lifetime, seek.id))
        element.load(seekAction.input, BrowserPlaybackEngine.Native, seekAction.carry)
        assertEquals(120_000, seekAction.carry.placeMillis)
        assertNull(airPlay.progress(seek, 0, 300_000, 4, false, false))
        assertNotNull(airPlay.land(seek, 120_000))

        val next = input("episode-2", positionMillis = 1_000)
        val nextAction = assertIs<AirPlayAction.LoadNativeInput>(airPlay.inputChanged(next, false, carry(60_000)))
        assertSame(element, elements.forInput(lifetime, next.id))
        assertSame(element, elements.forInput(lifetime, next.id))
        assertEquals(1_000, nextAction.carry.placeMillis)
        assertEquals(1, elements.created.size, "AirPlay keeps the single video element across seek and next episode")

        val retry = input("episode-2-reopened")
        assertIs<AirPlayAction.LoadNativeInput>(airPlay.inputChanged(retry, false, carry(60_000)))
        assertSame(element, elements.forInput(lifetime, retry.id))
        assertEquals(1, elements.created.size)
    }

    @Test fun afterAirPlayEndsANewInputCreatesANewElementAgain() {
        val lifetime = BrowserElementLifetime()
        val elements = Elements()
        val first = input("episode-1")
        val element = elements.forInput(lifetime, first.id)
        lifetime.activate(lifetime.keyFor(first.id))
        lifetime.deactivate("episode-2-reopened")
        assertSame(element, elements.forInput(lifetime, "episode-2-reopened"))
        assertEquals(1, elements.created.size)
        val next = elements.forInput(lifetime, "episode-3")
        assertNotSame(element, next)
        assertEquals(2, elements.created.size)
        assertSame("episode-3", next.key)
    }

    @Test fun aFailedSwapReturnsToHlsAtTheKeptPlaceWithTheNotice() {
        val input = input("film")
        val airPlay = withHlsPlayingAt(80_000, input)
        assertIs<AirPlayAction.SwapToNative>(airPlay.wirelessChanged(true, input, carry(80_000), false))
        val action = assertIs<AirPlayAction.ReturnToHls>(airPlay.nativeError(input, carry(0)))
        assertTrue(action.notice)
        assertEquals(80_000, action.carry.placeMillis)
        assertFalse(action.carry.paused)
        assertEquals(BrowserAirPlayPhase.ReturningHls, airPlay.phase)
        assertEquals(BrowserPlaybackEngine.Hls, airPlay.engine)
        assertFalse(airPlay.active)

        airPlay.metadata(input)
        assertNull(airPlay.progress(input, 0, 300_000, 4, false, false))
        assertNull(airPlay.progress(input, 40_000, 300_000, 4, false, false))
        val landed = assertNotNull(airPlay.progress(input, 80_000, 300_000, 4, false, false))
        assertEquals(80_000, landed.positionMillis)
        assertEquals(BrowserAirPlayPhase.Idle, airPlay.phase)
    }

    @Test fun anEarlyTargetDropReturnsAtTheKeptPlaceWithTheNotice() {
        var now = 0L
        val input = input("film")
        val airPlay = BrowserAirPlay { now }
        airPlay.setSupported(true)
        airPlay.sourceLoaded(input, BrowserPlaybackEngine.Hls, 0, false)
        assertNotNull(airPlay.progress(input, 90_000, 300_000, 4, false, false))
        assertIs<AirPlayAction.SwapToNative>(airPlay.wirelessChanged(true, input, carry(90_000), false))
        now = 1_500
        val action = assertIs<AirPlayAction.ReturnToHls>(airPlay.wirelessChanged(false, input, carry(0), true))
        assertTrue(action.notice)
        assertEquals(90_000, action.carry.placeMillis)
        assertTrue(action.carry.paused)
        assertEquals(BrowserAirPlayPhase.ReturningHls, airPlay.phase)
    }

    @Test fun returningToHlsKeepsPausedAndPlayingAndTheLastGoodNativePlace() {
        for (paused in listOf(false, true)) {
            var now = 0L
            val input = input("film")
            val airPlay = BrowserAirPlay { now }
            airPlay.setSupported(true)
            airPlay.sourceLoaded(input, BrowserPlaybackEngine.Hls, 0, false)
            assertNotNull(airPlay.progress(input, 50_000, 300_000, 4, false, false))
            assertIs<AirPlayAction.SwapToNative>(airPlay.wirelessChanged(true, input, carry(50_000), paused))
            assertNotNull(airPlay.land(input, 50_000, paused = paused))
            assertNotNull(airPlay.progress(input, 75_000, 300_000, 4, false, paused))
            assertNotNull(airPlay.progress(input, 0, 300_000, 4, false, paused))
            now = 10_000
            val action = assertIs<AirPlayAction.ReturnToHls>(airPlay.wirelessChanged(false, input, carry(0, paused), paused))
            assertFalse(action.notice)
            assertEquals(75_000, action.carry.placeMillis, "the last good native time, not an element that reset to 0")
            assertEquals(paused, action.carry.paused)
            assertEquals(BrowserAirPlayPhase.ReturningHls, airPlay.phase)

            airPlay.metadata(input)
            assertNull(airPlay.progress(input, 0, 300_000, 4, false, paused))
            val landed = assertNotNull(airPlay.progress(input, 75_000, 300_000, 4, false, paused))
            assertEquals(75_000, landed.positionMillis)
            assertEquals(BrowserAirPlayPhase.Idle, airPlay.phase)
        }
    }

    @Test fun aSeekInsideTheNativeSeekableRangeDoesNotReopenTheLease() {
        val input = input("film", offsetMillis = 10_000, remoteSeek = {})
        val airPlay = BrowserAirPlay()
        airPlay.sourceLoaded(input, BrowserPlaybackEngine.Hls, 0, false)
        assertEquals(AirPlaySeek.Ordinary, airPlay.seekDecision(input, 120_000, 200_000))
        assertIs<AirPlayAction.SwapToNative>(airPlay.wirelessChanged(true, input, carry(60_000), false))
        assertNotNull(airPlay.land(input, 50_000))
        assertEquals(AirPlaySeek.Native, airPlay.seekDecision(input, 120_000, 120_000))
        assertEquals(AirPlaySeek.Reopen, airPlay.seekDecision(input, 120_000, 100_000))
        assertEquals(AirPlaySeek.Native, airPlay.seekDecision(input, 50_000, 100_000))
    }

    @Test fun nativeSrcAirPlayNeedsNoSwapAndStillKeepsItsElement() {
        val lifetime = BrowserElementLifetime()
        val elements = Elements()
        val input = input("iphone")
        val element = elements.forInput(lifetime, input.id)
        lifetime.activate(lifetime.keyFor(input.id))
        val airPlay = BrowserAirPlay()
        airPlay.sourceLoaded(input, BrowserPlaybackEngine.Native, 0, false)
        assertNull(airPlay.wirelessChanged(true, input, carry(60_000), false))
        assertEquals(BrowserAirPlayPhase.NativeAirPlay, airPlay.phase)
        assertTrue(airPlay.active)
        assertNotNull(airPlay.progress(input, 60_000, 300_000, 4, false, false))
        val next = input("iphone-reopened", positionMillis = 90_000)
        assertIs<AirPlayAction.LoadNativeInput>(airPlay.inputChanged(next, false, carry(90_000)))
        assertSame(element, elements.forInput(lifetime, next.id))
        assertNull(airPlay.nativeError(input, carry(0)))
        assertNull(airPlay.wirelessChanged(false, input, carry(0), false))
        assertEquals(BrowserAirPlayPhase.Idle, airPlay.phase)
    }

    @Test fun aPausePastTheEngineSessionReopensAtTheKeptPlaceInTheSameElement() {
        val lifetime = BrowserElementLifetime()
        val elements = Elements()
        val first = input("film", positionMillis = 0, remoteSeek = {})
        val element = elements.forInput(lifetime, first.id)
        lifetime.activate(lifetime.keyFor(first.id))
        val airPlay = BrowserAirPlay()
        airPlay.sourceLoaded(first, BrowserPlaybackEngine.Hls, 0, false)
        assertNotNull(airPlay.progress(first, 60_000, 300_000, 4, false, false))
        assertIs<AirPlayAction.SwapToNative>(airPlay.wirelessChanged(true, first, carry(60_000), false))
        assertNotNull(airPlay.land(first, 60_000))
        airPlay.reopeningNative(first, carry(60_000))
        assertEquals(BrowserAirPlayPhase.SwappingNative, airPlay.phase)
        assertEquals(60_000, airPlay.swapTargetMillis)
        val reopened = input("film-reopened", positionMillis = 60_000, remoteSeek = {})
        val action = assertIs<AirPlayAction.LoadNativeInput>(airPlay.inputChanged(reopened, false, carry(60_000)))
        assertSame(element, elements.forInput(lifetime, reopened.id))
        assertEquals(60_000, action.carry.placeMillis)
        assertNull(airPlay.land(reopened, 0))
        val landed = assertNotNull(airPlay.land(reopened, 60_000))
        assertEquals(60_000, landed.positionMillis)
        assertEquals(BrowserAirPlayPhase.NativeAirPlay, airPlay.phase)
    }

    @Test fun theButtonShowsOnlyWithSupportAndAnAvailableTarget() {
        val airPlay = BrowserAirPlay()
        airPlay.setAvailable(true)
        assertFalse(airPlay.available)
        airPlay.setSupported(true)
        assertFalse(airPlay.available, "the first availability event decides, not support alone")
        airPlay.setAvailable(true)
        assertTrue(airPlay.available)
        airPlay.setSupported(false)
        assertFalse(airPlay.available)
    }

    @Test fun nativeAudioAndPlaylistSubtitlePickTheChosenTracks() {
        val audio = listOf(
            NativeAudioTrack(0, "en", "English", enabled = false),
            NativeAudioTrack(1, "fr", "French", enabled = true),
            NativeAudioTrack(2, "en", "English 5.1", enabled = false),
        )
        assertEquals(2, chooseNativeAudioTrack(audio, AirPlayAudio("en", "English 5.1")))
        assertEquals(0, chooseNativeAudioTrack(audio, AirPlayAudio("en", "English")))
        assertEquals(1, chooseNativeAudioTrack(audio, AirPlayAudio("fr", null)))
        assertEquals(1, chooseNativeAudioTrack(audio, AirPlayAudio(null, null)))

        val subtitles = listOf(
            NativeSubtitleTrack(1, "en", "English"),
            NativeSubtitleTrack(4, "fr", "French"),
        )
        assertNull(chooseNativeSubtitleTrack(subtitles, AirPlaySubtitle(AirPlaySubtitleMode.Off)))
        assertNull(chooseNativeSubtitleTrack(subtitles, AirPlaySubtitle(AirPlaySubtitleMode.Provider, "en")))
        assertEquals(4, chooseNativeSubtitleTrack(subtitles, AirPlaySubtitle(AirPlaySubtitleMode.Playlist, "fr")))
        assertEquals(1, chooseNativeSubtitleTrack(subtitles, AirPlaySubtitle(AirPlaySubtitleMode.Playlist, null, "English")))
        assertEquals(1, chooseNativeSubtitleTrack(subtitles, AirPlaySubtitle(AirPlaySubtitleMode.Playlist, "de")))
    }

    private class FakeWebKitElement(
        val key: String,
        private val airPlay: BrowserAirPlay,
    ) {
        var input: PlaybackInput? = null
        var engine: BrowserPlaybackEngine = BrowserPlaybackEngine.Hls
        var currentTimeMillis = 0L
        var paused = false
        var readyState = 0
        var seeking = false
        var wireless = false
        var lastPlaceMillis = 0L
        val saved = mutableListOf<Long>()
        val notices = mutableListOf<String>()
        val loads = mutableListOf<Pair<BrowserPlaybackEngine, String>>()

        fun availability(available: Boolean) { airPlay.setAvailable(available) }

        fun loadHls(playback: PlaybackInput, paused: Boolean) {
            input = playback
            engine = BrowserPlaybackEngine.Hls
            currentTimeMillis = 0
            readyState = 0
            seeking = false
            this.paused = paused
            loads += BrowserPlaybackEngine.Hls to playback.id
        }

        fun apply(action: AirPlayAction) {
            when (action) {
                is AirPlayAction.SwapToNative, is AirPlayAction.LoadNativeInput -> {
                    val target = (action as? AirPlayAction.SwapToNative)?.input
                        ?: (action as AirPlayAction.LoadNativeInput).input
                    val carry = (action as? AirPlayAction.SwapToNative)?.carry
                        ?: (action as AirPlayAction.LoadNativeInput).carry
                    input = target
                    engine = BrowserPlaybackEngine.Native
                    currentTimeMillis = 0
                    readyState = 0
                    seeking = false
                    paused = carry.paused
                    loads += BrowserPlaybackEngine.Native to target.id
                }
                is AirPlayAction.ReturnToHls -> {
                    loadHls(action.input, action.carry.paused)
                    if (action.notice) notices += AIRPLAY_NOTICE_TEXT
                }
            }
        }

        fun carry(): AirPlayCarry = AirPlayCarry(
            placeMillis = lastPlaceMillis, paused = paused, speed = 1.0, volume = 1f, muted = false)

        fun timeUpdate(mediaMillis: Long, state: Int = 4, seekingNow: Boolean = false, pausedNow: Boolean = paused) {
            currentTimeMillis = mediaMillis
            readyState = state
            seeking = seekingNow
            paused = pausedNow
            val fact = airPlay.progress(input!!, mediaMillis, 300_000, readyState, seeking, paused)
            if (fact != null) {
                lastPlaceMillis = fact.positionMillis
                saved += fact.positionMillis
            }
        }

        fun metadata(mediaMillis: Long) {
            airPlay.metadata(input!!)
            timeUpdate(mediaMillis, state = 1)
        }

        fun pickTarget() {
            wireless = true
            apply(assertIs<AirPlayAction.SwapToNative>(airPlay.wirelessChanged(true, input!!, carry(), paused)))
        }

        fun wirelessDrops(pausedNow: Boolean = paused) {
            wireless = false
            apply(assertIs<AirPlayAction.ReturnToHls>(airPlay.wirelessChanged(false, input!!, carry().copy(placeMillis = 0), pausedNow)))
        }

        fun nativeFails(pausedNow: Boolean = paused) {
            val action = assertIs<AirPlayAction.ReturnToHls>(airPlay.nativeError(input!!, carry().copy(paused = pausedNow)))
            apply(action)
        }
    }

    @Test fun fakeElementEventsInWebKitOrderKeepThePlaceAndTheOneElement() {
        var now = 0L
        val airPlay = BrowserAirPlay { now }
        val element = FakeWebKitElement("element-1", airPlay)
        val first = input("film", remoteSeek = {})
        airPlay.sourceLoaded(first, BrowserPlaybackEngine.Hls, 0, false)
        element.loadHls(first, paused = false)
        airPlay.setSupported(true)
        element.availability(true)
        assertTrue(airPlay.available)

        element.timeUpdate(100_000)
        assertEquals(listOf(100_000L), element.saved)

        element.pickTarget()
        assertEquals(BrowserAirPlayPhase.SwappingNative, airPlay.phase)
        assertEquals(listOf(BrowserPlaybackEngine.Hls to "film", BrowserPlaybackEngine.Native to "film"), element.loads)
        assertEquals("element-1", element.key)

        element.metadata(0)
        element.timeUpdate(0)
        element.timeUpdate(20_000)
        assertEquals(listOf(100_000L), element.saved, "the new native player reporting 0 or a missed place is not saved")

        element.timeUpdate(100_000)
        assertEquals(listOf(100_000L, 100_000L), element.saved)
        assertEquals(BrowserAirPlayPhase.NativeAirPlay, airPlay.phase)

        assertEquals(AirPlaySeek.Native, airPlay.seekDecision(first, 130_000, 300_000))
        element.timeUpdate(130_000)
        assertEquals(listOf(100_000L, 100_000L, 130_000L), element.saved)

        val next = input("episode-2", positionMillis = 60_000, remoteSeek = {})
        val loadNext = assertIs<AirPlayAction.LoadNativeInput>(airPlay.inputChanged(next, false, element.carry()))
        element.apply(loadNext)
        assertEquals("element-1", element.key)
        assertEquals(BrowserPlaybackEngine.Native to "episode-2", element.loads.last())
        element.metadata(0)
        element.timeUpdate(0)
        assertTrue(element.saved.last() == 130_000L)
        element.timeUpdate(60_000)
        assertEquals(60_000L, element.saved.last())

        now = 10_000
        element.nativeFails()
        assertEquals(BrowserPlaybackEngine.Hls to "episode-2", element.loads.last())
        assertEquals(listOf(AIRPLAY_NOTICE_TEXT), element.notices)
        assertEquals(BrowserAirPlayPhase.ReturningHls, airPlay.phase)
        element.metadata(0)
        element.timeUpdate(0)
        assertEquals(60_000L, element.saved.last())
        element.timeUpdate(60_000)
        assertEquals(60_000L, element.saved.last())
        assertEquals(BrowserAirPlayPhase.Idle, airPlay.phase)
    }
}
