package org.viptv.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackOwnerTest {
    private class FakePlayer(override var positionMillis: Long = 60_000, override val durationMillis: Long? = 1_200_000) : OwnedPlayer {
        val calls = mutableListOf<String>()
        var stalled = false
        var visible = true
        private var settle: (() -> Unit)? = null
        private var seekingTo = 0L
        override var rate = 0.0
        override val advancing get() = rate != 0.0 && !stalled
        override fun play(speed: Double) { rate = speed; calls += "play $speed" }
        override fun pause() { rate = 0.0; calls += "pause" }
        override fun seekTo(positionMillis: Long, settled: () -> Unit) { seekingTo = positionMillis; settle = settled; calls += "seek $positionMillis" }
        override fun showVideo(visible: Boolean) { this.visible = visible }
        fun settleSeek() { positionMillis = seekingTo; settle?.invoke() }
    }

    private class Screen(player: FakePlayer = FakePlayer(), live: Boolean = false, reopensToSeek: Boolean = false,
        speed: Double = 1.0, var keepsVideo: Boolean = false, actions: Set<MediaSessionAction> = MediaSessionAction.entries.toSet()) {
        val player = player
        val facts = mutableListOf<PlayerFact>()
        val sought = mutableListOf<Long>()
        val steps = mutableListOf<String>()
        var saves = 0
        var touches = 0
        var silences = 0
        var paused = false
        var reactivated = 0
        var shown: MediaSessionState? = null
        val owner = PlaybackOwner(publish = { shown = it }, reactivateAudio = { reactivated++ }, keepsVideoInBackground = { keepsVideo }, silence = { silences++ })
        val playback = OwnedPlayback(player, live, reopensToSeek, speed) { fact ->
            facts += fact
            if (fact is PlayerFact.Status) paused = fact.name != "Playing"
        }
        val described = MediaSessionState(MediaSessionMetadata("Pilot"), playing = true,
            position = if (live) null else MediaSessionPosition(0, 1_200_000, 1.0), actions = actions)

        init {
            owner.attach(PlaybackControls({ paused = it }, { sought += it }, { steps += "next" }, { steps += "previous" },
                savePosition = { saves++ }, touched = { touches++ }))
            owner.describe(described)
            owner.open(playback)
            recompose()
            player.calls.clear(); facts.clear()
        }

        fun recompose() = owner.compose(playback, paused)
        fun leave() = owner.enteredBackground()
        fun system(rate: Double) { player.rate = rate; owner.playerMoved() }
        fun comeBack() { owner.enteringForeground(); recompose() }
        fun press(command: MediaRemoteCommand) =
            owner.command(command, seekPhase = MediaSeekPhase.Begin.takeIf { command == MediaRemoteCommand.SeekForward || command == MediaRemoteCommand.SeekBackward })
    }

    @Test fun theLockScreenDrivesThePlayerWhileNothingIsComposedAndTheReturnKeepsItsState() {
        val on = Screen()
        on.leave()
        assertFalse(on.player.visible)

        assertTrue(on.press(MediaRemoteCommand.Pause))
        assertEquals(0.0, on.player.rate)
        assertTrue(on.paused)
        assertFalse(assertNotNull(on.shown).playing)

        assertTrue(on.press(MediaRemoteCommand.Play))
        assertEquals(1.0, on.player.rate)
        assertFalse(on.paused)
        assertTrue(assertNotNull(on.shown).playing)

        on.press(MediaRemoteCommand.SeekForward)
        on.press(MediaRemoteCommand.SeekForward)
        assertEquals(80_000, on.shown?.position?.positionMillis)
        on.player.settleSeek()
        assertEquals(listOf(70_000L, 80_000L), on.sought)

        val before = on.player.calls.toList()
        on.comeBack()
        assertTrue(on.player.visible)
        assertEquals(listOf("pause", "play 1.0", "seek 70000", "seek 80000"), before)
        assertEquals(before, on.player.calls)
        assertEquals(1.0, on.player.rate)
    }

    @Test fun aPauseFromTheLockScreenSurvivesTheReturn() {
        val on = Screen()
        on.leave()
        on.press(MediaRemoteCommand.Pause)
        on.comeBack()
        assertEquals(listOf("pause"), on.player.calls)
        assertEquals(listOf<PlayerFact>(PlayerFact.Status("Paused")), on.facts)
    }

    @Test fun repeatedPlayOrPauseDoesNothing() {
        val on = Screen()
        on.press(MediaRemoteCommand.Play)
        assertEquals(emptyList(), on.player.calls)
        repeat(3) { on.press(MediaRemoteCommand.Pause) }
        assertEquals(listOf("pause"), on.player.calls)
        assertEquals(1, on.facts.size)
        repeat(3) { on.press(MediaRemoteCommand.Play) }
        assertEquals(listOf("pause", "play 1.0"), on.player.calls)
    }

    @Test fun togglingFollowsThePlayerAndNotADescription() {
        val on = Screen()
        on.leave()
        on.press(MediaRemoteCommand.TogglePlayPause)
        assertEquals(0.0, on.player.rate)
        on.press(MediaRemoteCommand.TogglePlayPause)
        assertEquals(1.0, on.player.rate)
        on.press(MediaRemoteCommand.TogglePlayPause)
        assertEquals(0.0, on.player.rate)
    }

    @Test fun theChosenSpeedSurvivesPauseAndResume() {
        val on = Screen()
        on.owner.changeSpeed(1.5)
        assertEquals(1.5, on.shown?.position?.playbackRate)
        on.press(MediaRemoteCommand.Pause)
        on.press(MediaRemoteCommand.Play)
        assertEquals(1.5, on.player.rate)
        on.paused = true; on.recompose()
        on.paused = false; on.recompose()
        assertEquals(1.5, on.player.rate)
        assertEquals(1.5, on.shown?.position?.playbackRate)
    }

    @Test fun choosingASpeedWhilePausedDoesNotStartPlayback() {
        val on = Screen()
        on.press(MediaRemoteCommand.Pause)
        on.owner.changeSpeed(2.0)
        assertEquals(0.0, on.player.rate)
        assertEquals(2.0, on.owner.speed)
        on.press(MediaRemoteCommand.Play)
        assertEquals(2.0, on.player.rate)
    }

    @Test fun aPlaybackOpensAtItsChosenSpeed() {
        val on = Screen(speed = 1.5)
        assertEquals(1.5, on.owner.speed)
        assertEquals(1.5, on.player.rate)
        assertEquals(1.5, on.shown?.position?.playbackRate)
    }

    @Test fun aNewPlaybackAfterReleaseOpensAtItsChosenSpeed() {
        val on = Screen()
        on.owner.changeSpeed(1.5)
        on.owner.release()
        assertEquals(1.0, on.owner.speed)
        val player = FakePlayer()
        val next = OwnedPlayback(player, speed = 1.5) { on.facts += it }
        on.owner.describe(on.described)
        on.owner.open(next)
        on.owner.compose(next, paused = false)
        assertEquals(1.5, on.owner.speed)
        assertEquals(1.5, player.rate)
        assertEquals(1.5, on.shown?.position?.playbackRate)
    }

    @Test fun theNextEpisodeOpensAtTheChosenSpeed() {
        val on = Screen()
        val player = FakePlayer()
        val next = OwnedPlayback(player, speed = 1.5) { on.facts += it }
        on.owner.close(on.playback)
        on.owner.open(next)
        on.owner.compose(next, paused = false)
        assertEquals(1.5, on.owner.speed)
        assertEquals(1.5, player.rate)
        assertEquals(1.5, on.shown?.position?.playbackRate)
    }

    @Test fun aLivePlaybackAfterAFilmOpensAtNormalSpeed() {
        val on = Screen(speed = 1.5)
        val player = FakePlayer()
        val live = OwnedPlayback(player, live = true, speed = 1.5) { on.facts += it }
        on.owner.close(on.playback)
        on.owner.open(live)
        on.owner.compose(live, paused = false)
        assertEquals(1.0, on.owner.speed)
        assertEquals(1.0, player.rate)
        assertTrue(assertNotNull(on.shown).playing)
    }

    @Test fun aStalledPlayerShowsAStoppedClockButStaysPlaying() {
        val on = Screen()
        on.player.stalled = true
        on.owner.refresh()
        assertTrue(assertNotNull(on.shown).playing)
        assertEquals(0.0, on.shown?.position?.playbackRate)
    }

    @Test fun aCallInTheBackgroundPausesAndResumesOnlyWhenIosSaysSo() {
        val on = Screen()
        on.leave()
        on.owner.interruptionBegan()
        assertTrue(on.paused)
        assertFalse(assertNotNull(on.shown).playing)
        on.owner.interruptionEnded(shouldResume = true)
        assertEquals(1.0, on.player.rate)
        assertFalse(on.paused)
        assertEquals(1, on.reactivated)

        on.owner.interruptionBegan()
        on.owner.interruptionEnded(shouldResume = false)
        assertEquals(0.0, on.player.rate)
    }

    @Test fun aCallThatStoppedThePlayerFirstStillResumes() {
        val on = Screen()
        on.leave()
        on.player.rate = 0.0
        on.owner.interruptionBegan()
        on.owner.interruptionBegan()
        assertTrue(on.paused)
        on.owner.interruptionEnded(shouldResume = true)
        assertEquals(1.0, on.player.rate)
    }

    @Test fun theScreenEchoingACallsPauseStillLetsItResume() {
        val on = Screen()
        on.owner.interruptionBegan()
        on.recompose()
        on.owner.interruptionEnded(shouldResume = true)
        assertEquals(1.0, on.player.rate)
    }

    @Test fun aViewerWhoPausesDuringACallIsNotResumed() {
        val on = Screen()
        on.leave()
        on.owner.interruptionBegan()
        on.press(MediaRemoteCommand.Pause)
        on.owner.interruptionEnded(shouldResume = true)
        assertEquals(0.0, on.player.rate)
    }

    @Test fun aPausedViewerIsNeverResumedAfterACall() {
        val on = Screen()
        on.leave()
        on.press(MediaRemoteCommand.Pause)
        on.owner.interruptionBegan()
        on.owner.interruptionEnded(shouldResume = true)
        assertEquals(0.0, on.player.rate)
    }

    @Test fun aLateNoteThatTheAppWasSuspendedDoesNotPausePlayback() {
        val on = Screen()
        on.owner.interruptionBegan(appWasSuspended = true)
        assertEquals(1.0, on.player.rate)
    }

    @Test fun unpluggingHeadphonesInTheBackgroundPauses() {
        val on = Screen()
        on.leave()
        on.owner.audioRouteLost()
        assertEquals(0.0, on.player.rate)
        assertTrue(on.paused)
    }

    @Test fun aPlayerIosStoppedIsReportedAsPaused() {
        val on = Screen()
        on.leave()
        on.player.rate = 0.0
        on.owner.playerStoppedByItself()
        assertTrue(on.paused)
        on.press(MediaRemoteCommand.TogglePlayPause)
        assertEquals(1.0, on.player.rate)
    }

    @Test fun theSystemsPauseAndPlayReachTheScreenAndTheLockScreen() {
        val on = Screen()
        on.leave()
        on.system(rate = 0.0)
        assertTrue(on.paused)
        assertFalse(assertNotNull(on.shown).playing)
        assertEquals(1, on.touches)

        on.system(rate = 1.0)
        assertFalse(on.paused)
        assertTrue(assertNotNull(on.shown).playing)
        assertEquals(listOf<PlayerFact>(PlayerFact.Status("Paused"), PlayerFact.Status("Playing")), on.facts)
        on.comeBack()
        assertEquals(1.0, on.player.rate)
        assertEquals(2, on.touches)
    }

    @Test fun theSystemsPlayKeepsTheChosenSpeed() {
        val on = Screen()
        on.owner.changeSpeed(1.5)
        on.system(rate = 0.0)
        on.system(rate = 1.0)
        assertEquals(1.5, on.player.rate)
        assertEquals(1.5, on.shown?.position?.playbackRate)
    }

    @Test fun ourOwnPlayAndPauseAreNotTheSystems() {
        val on = Screen()
        on.press(MediaRemoteCommand.Pause)
        on.owner.playerMoved()
        on.press(MediaRemoteCommand.Play)
        on.owner.playerMoved()
        assertEquals(listOf("pause", "play 1.0"), on.player.calls)
        assertEquals(0, on.touches)
    }

    @Test fun aPlayerThatStopsAtTheEndIsNotPaused() {
        val on = Screen()
        on.player.positionMillis = 1_199_800
        on.system(rate = 0.0)
        assertFalse(on.paused)
        assertEquals(emptyList(), on.facts)
        on.owner.observe(on.playback, PlayerFact.Status("Ended"))
        on.owner.playerMoved()
        assertEquals(listOf<PlayerFact>(PlayerFact.Status("Ended")), on.facts)
    }

    @Test fun aSystemPauseDuringACallKeepsThePlayerPaused() {
        val on = Screen()
        on.owner.interruptionBegan()
        on.system(rate = 1.0)
        on.system(rate = 0.0)
        on.owner.interruptionEnded(shouldResume = true)
        assertEquals(0.0, on.player.rate)
    }

    @Test fun closingTheWindowPausesOrSavesTheChangedPosition() {
        val on = Screen(keepsVideo = true)
        on.leave()
        on.owner.windowClosed()
        assertTrue(on.paused)
        assertEquals(0.0, on.player.rate)
        assertEquals(0, on.saves, "The pause saves the position")
        on.owner.windowClosed()
        assertEquals(1, on.saves)
        on.comeBack()
        assertEquals(0.0, on.player.rate)
    }

    @Test fun aPlayerWithoutATitleIsSilenced() {
        val on = Screen()
        on.owner.close(on.playback)
        on.system(rate = 1.0)
        assertEquals(1, on.silences)
        assertEquals(0, on.touches)
    }

    @Test fun aSettledSeekAddsTheNextSkipToTheRealPosition() {
        val on = Screen()
        on.press(MediaRemoteCommand.SeekForward)
        on.player.settleSeek()
        on.player.positionMillis = 75_000
        on.press(MediaRemoteCommand.SeekBackward)
        assertEquals(listOf("seek 70000", "seek 65000"), on.player.calls)
    }

    @Test fun anOlderSeekSettlingDoesNotDropTheNewerTarget() {
        val settles = mutableListOf<() -> Unit>()
        val player = FakePlayer()
        val seeking = object : OwnedPlayer by player {
            override fun seekTo(positionMillis: Long, settled: () -> Unit) { settles += settled }
        }
        var shown: MediaSessionState? = null
        val owner = PlaybackOwner(publish = { shown = it })
        owner.describe(Screen().described)
        owner.open(OwnedPlayback(seeking) { })
        owner.seekTo(70_000)
        owner.seekTo(80_000)
        settles.first()()
        assertEquals(80_000, shown?.position?.positionMillis)
        settles.last()()
        assertEquals(60_000, shown?.position?.positionMillis)
    }

    @Test fun theScreenRepeatingALockScreenSeekDoesNotSeekAgain() {
        val on = Screen()
        on.press(MediaRemoteCommand.SeekForward)
        on.owner.seekTo(on.sought.single())
        assertEquals(listOf("seek 70000"), on.player.calls)
    }

    @Test fun aReopenThatFailedCanBeAskedForAgain() {
        val on = Screen(reopensToSeek = true)
        repeat(2) { on.owner.seekTo(300_000) }
        assertEquals(listOf("seek 300000", "seek 300000"), on.player.calls)
    }

    @Test fun nextPreviousAndEverySeekWorkInTheBackground() {
        val on = Screen(reopensToSeek = true)
        on.leave()
        assertEquals(MediaSessionAction.entries.toSet(), on.shown?.actions)
        assertTrue(on.press(MediaRemoteCommand.NextTrack))
        assertTrue(on.press(MediaRemoteCommand.PreviousTrack))
        assertTrue(on.press(MediaRemoteCommand.SeekForward))
        assertEquals(listOf("next", "previous"), on.steps)
        assertEquals(listOf("seek 70000"), on.player.calls)
    }

    @Test fun aTitleWithoutAPlayerOnlyOffersOtherTitles() {
        val on = Screen()
        on.owner.close(on.playback)
        on.owner.describe(on.described.copy(metadata = MediaSessionMetadata("Second")))
        val shown = assertNotNull(on.shown)
        assertEquals("Second", shown.metadata.title)
        assertNull(shown.position)
        assertEquals(setOf(MediaSessionAction.NextTrack, MediaSessionAction.PreviousTrack), shown.actions)
        assertFalse(on.press(MediaRemoteCommand.Play))
        assertTrue(on.press(MediaRemoteCommand.NextTrack))
    }

    @Test fun anEndedEpisodeKeepsItsEntryWhileUpNextIsOpen() {
        val on = Screen()
        on.leave()
        on.player.rate = 0.0
        on.owner.observe(on.playback, PlayerFact.Status("Ended"))
        on.owner.describe(on.described, upNext = true)
        val shown = assertNotNull(on.shown)
        assertFalse(shown.playing)
        assertEquals(MediaSessionPosition(1_200_000, 1_200_000, 0.0), shown.position)
        assertFalse(on.press(MediaRemoteCommand.Play))
        assertTrue(on.press(MediaRemoteCommand.NextTrack))
        on.owner.describe(on.described)
        assertNull(on.shown)
    }

    @Test fun anEpisodeEndingInTheBackgroundClearsTheLockScreenAndStaysEndedOnReturn() {
        val on = Screen()
        on.leave()
        on.player.rate = 0.0
        on.owner.observe(on.playback, PlayerFact.Status("Ended"))
        assertNull(on.shown)
        assertFalse(on.press(MediaRemoteCommand.Play))
        on.comeBack()
        assertEquals(listOf<PlayerFact>(PlayerFact.Status("Ended")), on.facts)
        on.paused = false; on.recompose()
        assertEquals(1.0, on.player.rate)
        assertTrue(assertNotNull(on.shown).playing)
    }

    @Test fun seekingBackAfterTheEndShowsAPausedTitleAgain() {
        val on = Screen()
        on.player.rate = 0.0
        on.owner.observe(on.playback, PlayerFact.Status("Ended"))
        on.owner.seekTo(300_000)
        assertFalse(assertNotNull(on.shown).playing)
        assertEquals(300_000, on.shown?.position?.positionMillis)
    }

    @Test fun aFailureInTheBackgroundIsReportedAtOnce() {
        val on = Screen()
        on.leave()
        on.owner.observe(on.playback, PlayerFact.Failed)
        assertEquals(listOf<PlayerFact>(PlayerFact.Failed), on.facts)
        on.owner.enteringForeground()
        assertEquals(1, on.facts.size)
    }

    @Test fun pictureInPictureKeepsTheVideoAttached() {
        val on = Screen(keepsVideo = true)
        on.leave()
        assertTrue(on.player.visible)
    }

    @Test fun aPictureThatMovesToTheTvInTheBackgroundAttachesTheVideoAndComingBackDetachesIt() {
        val on = Screen()
        on.leave()
        assertFalse(on.player.visible)
        on.keepsVideo = true
        on.owner.placeVideo()
        assertTrue(on.player.visible)
        on.keepsVideo = false
        on.owner.placeVideo()
        assertFalse(on.player.visible)
        on.comeBack()
        assertTrue(on.player.visible)
    }

    @Test fun liveHasNoPositionAndIgnoresAPlayersDuration() {
        val on = Screen(live = true, actions = setOf(MediaSessionAction.Play, MediaSessionAction.Pause, MediaSessionAction.NextTrack))
        on.owner.refresh()
        assertNull(assertNotNull(on.shown).position)
        assertFalse(on.press(MediaRemoteCommand.SeekForward))
        on.leave()
        assertTrue(on.press(MediaRemoteCommand.Pause))
        assertTrue(on.paused)
    }

    @Test fun aChannelThatEndsKeepsItsEntryAndPlaysOnWhenItIsBack() {
        val on = Screen(live = true, actions = setOf(MediaSessionAction.Play, MediaSessionAction.Pause))
        on.leave()
        on.player.rate = 0.0
        on.owner.observe(on.playback, PlayerFact.Status("Ended"))
        assertEquals(listOf<PlayerFact>(PlayerFact.Status("Ended")), on.facts)
        assertEquals("Pilot", on.shown?.metadata?.title)
        on.paused = false; on.recompose()
        assertEquals(1.0, on.player.rate)
    }

    @Test fun progressMovesTheElapsedTimeWithoutAScreen() {
        val on = Screen()
        on.leave()
        on.player.positionMillis = 300_000
        on.owner.observe(on.playback, PlayerFact.Progress(300_000, 1_200_000))
        assertEquals(300_000, on.shown?.position?.positionMillis)
        assertEquals(listOf<PlayerFact>(PlayerFact.Progress(300_000, 1_200_000)), on.facts)
    }

    @Test fun aClosedPlaybackNoLongerAnswers() {
        val on = Screen()
        on.owner.close(on.playback)
        assertFalse(on.press(MediaRemoteCommand.Pause))
        on.recompose()
        on.owner.release()
        assertNull(on.shown)
        assertEquals(1.0, on.owner.speed)
        assertEquals(emptyList(), on.player.calls)
    }
}
