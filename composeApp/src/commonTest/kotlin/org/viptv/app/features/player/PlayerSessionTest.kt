package org.viptv.app.features.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.viptv.app.connection.DeviceCapability
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.LocalFailure
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.Profile
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.RankingContext
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.SourceGroups
import org.viptv.app.connection.SourcesOutcome
import org.viptv.app.features.settings.DevicePlaybackPreferences
import org.viptv.app.player.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val Runtime = 1_200_000L
private const val SourceSearchMillis = 400L

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerSessionTest {
    private class Player(val input: PlaybackInput, private val picture: PlayerPicture, private val observe: (PlayerFact) -> Unit) : SessionPlayer {
        val signal = FakeExternalSignal()
        var captionsAway = false
        var started = false
        var closed = false
        override var rate = 0.0
        override val advancing get() = rate != 0.0
        override var positionMillis = 0L
        override val durationMillis: Long? = if (input.live) null else Runtime
        override fun play(speed: Double) { rate = speed }
        override fun pause() { rate = 0.0 }
        override fun seekTo(positionMillis: Long, settled: () -> Unit) {
            input.remoteSeek?.let { return it(positionMillis) }
            this.positionMillis = positionMillis
            settled()
        }
        override fun showVideo(visible: Boolean) = Unit
        override fun start() { started = true; picture.open(signal, skips = !input.live) { captionsAway = it } }
        override fun close() { closed = true; picture.close(signal) }
        fun report(fact: PlayerFact) = observe(fact)
        fun present() { picture.sourceReady(); report(PlayerFact.Presentation(PresentationProof.NativeRendererPresented)) }
        fun progress(positionMillis: Long) {
            this.positionMillis = positionMillis
            report(PlayerFact.Progress(positionMillis, durationMillis))
        }
        fun end() {
            progress(Runtime)
            rate = 0.0
            report(PlayerFact.Status("Ended"))
        }
    }

    private class Host : PlayerSessionHost {
        val players = mutableListOf<Player>()
        val artwork = mutableListOf<String?>()
        var shown: MediaSessionState? = null
        var running = false
        var engaged = false
        var device = DevicePlaybackPreferences()
        private var handler: ((MediaRemoteCommand, Long?, MediaSeekPhase?) -> Boolean)? = null
        val window = FakePictureWindow()
        override val picture: PlayerPicture = PlayerPicture(window, playing = { owner.playing }, moved = { owner.placeVideo() }, closedByViewer = { owner.windowClosed() })
        override val owner: PlaybackOwner = PlaybackOwner(publish = { shown = it }, keepsVideoInBackground = { picture.place != PicturePlace.SoundOnly })
        override val externalScreen get() = picture.screen
        override fun settings() = device
        override fun player(input: PlaybackInput, scope: CoroutineScope, observe: (PlayerFact) -> Unit) = Player(input, picture, observe).also { players += it }
        override fun engage(command: (MediaRemoteCommand, Long?, MediaSeekPhase?) -> Boolean) { engaged = true; handler = command }
        override fun disengage() { engaged = false; handler = null; picture.leave() }
        override fun keepRunning(busy: Boolean) { running = busy }
        override suspend fun showArtwork(artwork: MediaSessionArtwork?) { this.artwork += artwork?.url }
        fun press(command: MediaRemoteCommand) = assertNotNull(handler)(command, null,
            MediaSeekPhase.Begin.takeIf { command == MediaRemoteCommand.SeekForward || command == MediaRemoteCommand.SeekBackward })
        val player get() = players.last()
        val offered get() = shown?.actions.orEmpty()
    }

    private class Device(private val detail: DetailSnapshot, private val channels: List<LiveChannel>) : LocalConnection {
        var rows = listOf(SourceCandidate("best", "addon:best", "Best", quality_height = 1080))
        val opened = mutableListOf<String>()
        val saved = mutableListOf<Pair<String?, Long>>()
        var saving: CompletableDeferred<Unit>? = null
        var opening: CompletableDeferred<Unit>? = null
        override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit) = SourcesOutcome(rows).also(publish)
        override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext) =
            RankedSources(sources, SourceGroups.of(sources.map { it.id }, sources.first().id), bestMatchFullyMatches = true)
        override suspend fun openSource(id: String): PlaybackInput {
            opened += id
            opening?.await()
            return PlaybackInput("playback-${opened.size}", "https://media.example/$id.mp4", profileId = "owner", live = id.startsWith("live"))
        }
        override suspend fun detail(profile: String, card: Card, offset: Int) = detail
        override suspend fun liveSources(profile: String, channel: String) = listOf(SourceCandidate("live-$channel", "addon:live", "Live"))
        override suspend fun liveChannels(profile: String, query: LiveQuery) =
            LivePage(channels = channels, groups = emptyList(), connections = emptyList(), complete = true, availability = Availability.AVAILABLE)
        override suspend fun liveGuide(profile: String, channel: String) = LiveGuide(channel_id = channel, availability = Availability.AVAILABLE,
            programs = listOf(LiveProgram("morning", "Morning news", start_millis = 0, end_millis = 60_000), LiveProgram("walks", "Harbour walks", start_millis = 60_000, end_millis = 120_000)))
        override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) {
            saved += input.profileId to positionMillis
            saving?.await()
        }
        override fun close() = Unit
        override suspend fun createProfile(name: String) = unused()
        override suspend fun renameProfile(id: String, name: String, pin: String) = unused()
        override suspend fun setProfileAvatar(id: String, style: String, choice: Int, pin: String) = unused()
        override suspend fun deleteProfile(id: String, pin: String) = unused()
        override suspend fun setProfilePin(id: String, oldPin: String, newPin: String) = unused()
        override suspend fun verifyProfilePin(id: String, pin: String) = unused()
        override suspend fun bootstrap(profile: String?) = unused()
        override suspend fun refreshHome(profile: String) = unused()
        override suspend fun addons() = unused()
        override suspend fun installAddon(profile: String, manifestUrl: String) = unused()
        override suspend fun search(profile: String, term: String) = unused()
        override suspend fun subtitles(profile: String, card: Card) = unused()
        override suspend fun subtitleContent(id: String, input: PlaybackInput) = unused()
        override suspend fun enabledAddons(profile: String) = unused()
        override suspend fun setAddonEnabled(profile: String, id: String, enabled: Boolean) = unused()
        override suspend fun removeAddon(id: String) = unused()
        override suspend fun history(profile: String): List<HistoryDisplay> = unused()
        override suspend fun clearHistory(profile: String) = unused()
        private fun unused(): Nothing = throw LocalFailure("Not part of this test.")
    }

    private object Store : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private val show = Card(MediaIdentity("show", "series", emptyList()), provider_id = "addon:7", title = "Harbour", badges = emptyList())
    private fun episode(number: Long) = Card(MediaIdentity("show-$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        provider_id = "addon:7", title = "Episode $number", poster = "https://img.example/$number.jpg", badges = emptyList(), parent_identity = show.identity)
    private fun channel(number: Long) = LiveChannel("c$number", "live", Card(MediaIdentity("c$number", "channel", emptyList()),
        provider_id = "live", title = "Channel $number", badges = emptyList()), number = number)

    private inner class Playing(val test: TestScope, card: Card, input: PlaybackInput) {
        val detail = DetailSnapshot(show, episodes = (1L..6L).map(::episode))
        val channels = (1L..3L).map(::channel)
        val device = Device(detail, channels)
        val host = Host()
        val controller = ApplicationController(test.backgroundScope, Store, downloads = null)
        var now = 0L
        val session: PlayerSession
        val state get() = controller.state.value

        init {
            controller.local = device
            controller.capability = { DeviceCapability() }
            input.speedPick = controller.speedPick
            controller.mutable.value = ApplicationState(screen = Screen.Player, selectedProfile = "owner", localMode = true, playback = input,
                sourceTitle = card, detail = detail.takeUnless { input.live },
                livePage = LivePage(channels = channels, groups = emptyList(), connections = emptyList(), complete = true, availability = Availability.AVAILABLE).takeIf { input.live },
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")))
            if (input.live) controller.startLiveSurf(card.identity.id)
            session = PlayerSession(controller, host, test.backgroundScope, clock = { delay(100); test.currentTime }, nowMillis = { now })
            test.runCurrent()
            host.player.present()
            host.owner.enteredBackground()
            test.runCurrent()
        }

        fun pass(millis: Long) { test.advanceTimeBy(millis); test.runCurrent() }
        fun end() { host.player.end(); test.runCurrent() }
        fun press(command: MediaRemoteCommand) = host.press(command).also { test.runCurrent() }
        fun nextStarts(card: Card) {
            pass(SourceSearchMillis)
            assertEquals(card, state.sourceTitle)
            assertTrue(host.player.started)
            assertEquals(1.0, host.player.rate)
            assertEquals(1, host.players.count { !it.closed }, "The outgoing player is closed")
            host.player.present()
            test.runCurrent()
        }
    }

    private fun playing(card: Card = episode(1), input: PlaybackInput = PlaybackInput("first", "https://media.example/first.mp4", profileId = "owner"),
        block: Playing.() -> Unit) = runTest { Playing(this, card, input).block() }

    @Test fun theNextEpisodeStartsAfterTheCountdownWithItsOwnTitleAndArtwork() = playing {
        assertEquals("Episode 1", host.shown?.metadata?.title)
        end()
        assertEquals(setOf(MediaSessionAction.NextTrack), host.offered, "A finished episode only offers what comes next")
        assertTrue(host.running, "iOS must not suspend the app during the countdown")
        pass(2_800)
        assertEquals(1, host.players.size)
        pass(400)
        nextStarts(episode(2))
        val shown = assertNotNull(host.shown)
        assertEquals("Episode 2", shown.metadata.title)
        assertEquals("Harbour", shown.metadata.artist)
        assertEquals("S1 E2", shown.metadata.album)
        assertTrue(shown.playing)
        assertTrue(assertNotNull(host.artwork.last()).contains("2.jpg"))
        assertFalse(host.running)
        assertTrue(MediaSessionAction.PreviousTrack in host.offered)
        pass(60_000)
        assertEquals(2, host.players.size, "The countdown plays one episode")
    }

    @Test fun theChosenSpeedLastsThroughEpisodesUntilThePlayerCloses() = playing {
        state.playback!!.viewerChoseSpeed(1.5)
        host.owner.changeSpeed(1.5)
        assertEquals(1.5, session.speed)
        assertTrue(press(MediaRemoteCommand.NextTrack))
        pass(SourceSearchMillis)
        assertEquals(episode(2), state.sourceTitle)
        assertEquals(1.5, host.player.rate)
        assertEquals(1.5, session.speed)
        assertEquals(1.5, host.shown?.position?.playbackRate)
        controller.closePlayer()
        test.runCurrent()
        assertEquals(1.0, session.speed)
    }

    @Test fun afterTheChosenNumberOfEpisodesNothingPlaysUntilTheViewerPressesNext() = playing {
        host.device = DevicePlaybackPreferences(stillWatchingEpisodes = 2)
        for (number in 2L..3L) { end(); pass(3_200); nextStarts(episode(number)) }
        end()
        assertEquals(true, session.upNext(playerScreenKey(state.currentPlayback().key, null))?.asking)
        pass(60_000)
        assertEquals(episode(3), state.sourceTitle)
        assertFalse(host.running)
        assertTrue(press(MediaRemoteCommand.NextTrack))
        nextStarts(episode(4))
        end()
        pass(3_200)
        nextStarts(episode(5))
    }

    @Test fun withAutoplayOffTheEndWaitsForNext() = playing {
        host.device = DevicePlaybackPreferences(autoplayNext = false)
        end()
        pass(60_000)
        assertEquals(1, host.players.size)
        assertFalse(host.running)
        assertTrue(press(MediaRemoteCommand.NextTrack))
        nextStarts(episode(2))
    }

    @Test fun nextAndPreviousChangeTheEpisode() = playing(episode(3)) {
        assertTrue(press(MediaRemoteCommand.NextTrack))
        nextStarts(episode(4))
        assertTrue(press(MediaRemoteCommand.PreviousTrack))
        nextStarts(episode(3))
        assertEquals("Episode 3", host.shown?.metadata?.title)
        assertTrue(host.engaged)
    }

    private fun Playing.staysOnTheTv(change: () -> Unit) {
        val television = ExternalScreen("Living Room")
        change()
        assertEquals(television, session.externalScreen, "The picture stays on the TV while the next source opens")
        pass(SourceSearchMillis)
        assertTrue(host.player.captionsAway, "The next source starts with the TV's captions")
        assertEquals(television, session.externalScreen)
        host.player.signal.change(true)
        host.player.present()
        test.runCurrent()
        assertEquals(television, session.externalScreen)
        assertTrue(host.player.captionsAway)
    }

    @Test fun nextPreviousAndAutoplayStayOnTheTv() = playing(episode(2)) {
        host.player.signal.change(true)
        staysOnTheTv { press(MediaRemoteCommand.NextTrack) }
        staysOnTheTv { press(MediaRemoteCommand.PreviousTrack) }
        staysOnTheTv { end(); pass(3_200) }
        assertEquals(episode(3), state.sourceTitle)
        assertEquals(1, host.players.count { it.signal.observed })
    }

    private fun Playing.opensTheWindow() {
        host.picture.enteredBackground()
        host.window.opens()
        test.runCurrent()
        assertEquals(PicturePlace.Window, host.picture.place)
    }

    private fun Playing.staysInTheWindow(change: () -> Unit) {
        change()
        assertEquals(PicturePlace.Window, host.picture.place)
        pass(SourceSearchMillis)
        assertTrue(host.player.captionsAway, "The next source starts with the window's captions")
        host.player.present()
        test.runCurrent()
        assertEquals(PicturePlace.Window, host.picture.place)
        assertEquals(1.0, host.player.rate)
    }

    @Test fun nextPreviousAndAutoplayKeepTheWindow() = playing(episode(2)) {
        opensTheWindow()
        staysInTheWindow { press(MediaRemoteCommand.NextTrack) }
        staysInTheWindow { press(MediaRemoteCommand.PreviousTrack) }
        staysInTheWindow { end(); pass(3_200) }
        assertEquals(episode(3), state.sourceTitle)
        assertEquals(0, host.window.stops)
    }

    @Test fun closingTheWindowPausesAndSavesBeforeIosMaySuspendTheApp() = playing {
        opensTheWindow()
        host.player.progress(300_000)
        test.runCurrent()
        device.saved.clear()
        val saving = CompletableDeferred<Unit>()
        device.saving = saving
        host.player.progress(320_000)
        host.window.closes()
        test.runCurrent()
        assertTrue(state.paused)
        assertEquals(0.0, host.player.rate)
        assertEquals(Screen.Player, state.screen)
        assertEquals(listOf<Pair<String?, Long>>("owner" to 320_000L), device.saved)
        assertTrue(host.running, "iOS must not suspend the app before the position is saved")
        saving.complete(Unit)
        test.runCurrent()
        assertFalse(host.running)
    }

    @Test fun closingTheWindowWhileTheNextEpisodeOpensKeepsItSilent() = playing {
        opensTheWindow()
        assertTrue(press(MediaRemoteCommand.NextTrack))
        host.window.closes()
        pass(SourceSearchMillis)
        assertEquals(episode(2), state.sourceTitle)
        assertTrue(host.player.started)
        assertEquals(0.0, host.player.rate)
        host.player.present()
        pass(1_000)
        assertTrue(state.paused)
        assertEquals(0.0, host.player.rate)
        assertTrue(press(MediaRemoteCommand.Play))
        assertFalse(state.paused)
        assertEquals(1.0, host.player.rate)
        assertTrue(press(MediaRemoteCommand.NextTrack))
        nextStarts(episode(3))
    }

    @Test fun closingTheWindowDuringTheCountdownStopsIt() = playing {
        opensTheWindow()
        end()
        pass(1_000)
        host.window.closes()
        pass(10_000)
        assertEquals(1, host.players.size)
        assertEquals(episode(1), state.sourceTitle)
        assertFalse(host.running)
        assertTrue(press(MediaRemoteCommand.NextTrack))
        nextStarts(episode(2))
    }

    @Test fun comingBackBeforeTheNextEpisodeOpensLetsItPlay() = playing {
        opensTheWindow()
        assertTrue(press(MediaRemoteCommand.NextTrack))
        host.window.closes()
        host.picture.enteringForeground()
        host.picture.becameActive()
        nextStarts(episode(2))
        assertFalse(state.paused)
    }

    @Test fun closingAPausedWindowSavesWhereItsSkipsWent() = playing {
        opensTheWindow()
        host.player.progress(300_000)
        press(MediaRemoteCommand.Pause)
        device.saved.clear()
        host.player.progress(290_000)
        host.window.closes()
        test.runCurrent()
        assertTrue(state.paused)
        assertEquals(listOf<Pair<String?, Long>>("owner" to 290_000L), device.saved)
    }

    @Test fun comingBackFromTheWindowGoesOnPlaying() = playing {
        opensTheWindow()
        host.picture.enteringForeground()
        assertTrue(host.window.restores())
        host.picture.becameActive()
        test.runCurrent()
        assertFalse(state.paused)
        assertEquals(1.0, host.player.rate)
        assertEquals(PicturePlace.Player, host.picture.place)
        assertFalse(host.player.captionsAway)
    }

    @Test fun aPauseInTheWindowReachesTheAppAndIsSaved() = playing {
        opensTheWindow()
        host.player.progress(300_000)
        test.runCurrent()
        device.saved.clear()
        host.player.progress(310_000)
        host.player.rate = 0.0
        host.owner.playerMoved()
        test.runCurrent()
        assertTrue(state.paused)
        assertFalse(assertNotNull(host.shown).playing)
        assertEquals(listOf<Pair<String?, Long>>("owner" to 310_000L), device.saved)
        host.player.rate = 1.0
        host.owner.playerMoved()
        test.runCurrent()
        assertFalse(state.paused)
        assertTrue(assertNotNull(host.shown).playing)
    }

    private fun Playing.theWindowEnds(name: String) {
        test.runCurrent()
        assertEquals(1, host.window.stops, name)
        assertFalse(host.engaged, name)
        assertTrue(host.players.all { it.closed }, name)
        assertFalse(host.window.opensOnLeaving, name)
        host.window.closes()
        test.runCurrent()
        assertNull(session.playback, name)
        assertNull(host.shown, name)
        assertEquals(setOf<Pair<String?, Long>>("owner" to 300_000L), device.saved.toSet(), name)
    }

    @Test fun theWindowNeverOutlivesTheProfileThatOpenedIt() {
        val profiles = listOf(Profile("owner", "Owner", null), Profile("other", "Other", null), Profile("locked", "Locked", null, locked = true))
        val ways = listOf<Pair<String, ApplicationController.() -> Unit>>(
            "Back" to { closePlayer() },
            "sign-out" to { disconnect() },
            "Who's watching" to { navigate(Screen.Profiles) },
            "another profile" to { selectProfile("other") },
            "the PIN that guards leaving a Kids profile" to { navigate(Screen.Profiles); updateState { it.copy(screen = Screen.ProfilePin, profileToOpen = "other", leavePinFrom = "owner") } },
            "a profile behind a PIN" to { navigate(Screen.Profiles); selectProfile("locked") },
        )
        for ((name, leave) in ways) playing {
            controller.mutable.value = state.copy(profiles = profiles)
            opensTheWindow()
            host.player.progress(300_000)
            controller.leave()
            theWindowEnds(name)
        }
    }

    @Test fun aFailurePageEndsTheWindow() = playing {
        opensTheWindow()
        device.rows = emptyList()
        host.player.report(PlayerFact.Failed)
        pass(60_000)
        assertNotNull(state.playbackFailure)
        assertEquals(1, host.window.stops)
        assertTrue(host.engaged)
    }

    @Test fun leavingThePlayerForgetsTheTv() = playing {
        host.player.signal.change(true)
        controller.closePlayer()
        test.runCurrent()
        assertNull(session.externalScreen)
        assertFalse(host.player.signal.observed)
    }

    @Test fun theNewTitleShowsWhileItsSourceStillOpens() = playing {
        val opening = CompletableDeferred<Unit>()
        device.opening = opening
        press(MediaRemoteCommand.NextTrack)
        assertEquals("Episode 2", host.shown?.metadata?.title)
        assertTrue(host.running, "iOS must not suspend the app while it looks for a source")
        pass(SourceSearchMillis)
        assertEquals(1, device.opened.size)
        assertNull(host.shown?.position)
        assertTrue(host.running, "iOS must not suspend the app while a source opens")
        assertFalse(press(MediaRemoteCommand.Pause))
        opening.complete(Unit)
        test.runCurrent()
        nextStarts(episode(2))
        assertFalse(host.running)
    }

    @Test fun pressingAKeyDuringTheCountdownCancelsIt() = playing {
        controller.mutable.value = state.copy(playbackSegments = PlaybackSegments(state.playback, listOf(TvSkipRange(1_100_000, Runtime, TvSkipKind.Credits))))
        test.runCurrent()
        host.player.progress(1_100_000)
        test.runCurrent()
        assertTrue(host.running)
        assertTrue(press(MediaRemoteCommand.Pause))
        assertTrue(press(MediaRemoteCommand.Play))
        pass(10_000)
        assertEquals(1, host.players.size)
        assertEquals(1.0, host.player.rate)
    }

    @Test fun theLastEpisodeClearsTheLockScreenAndPlaysNothing() = playing(episode(6)) {
        end()
        pass(60_000)
        assertNull(host.shown)
        assertFalse(host.running)
        assertEquals(1, host.players.size)
        assertEquals(episode(6), state.sourceTitle)
    }

    @Test fun nextStepsTheLiveChannel() = playing(channel(1).card, PlaybackInput("live", "https://media.example/live.m3u8", profileId = "owner", live = true)) {
        assertEquals("Channel 1", host.shown?.metadata?.title)
        assertTrue(press(MediaRemoteCommand.NextTrack))
        assertEquals("Channel 2", host.shown?.metadata?.title)
        assertTrue(press(MediaRemoteCommand.NextTrack))
        pass(500)
        assertEquals(listOf("live-c3"), device.opened, "Only the channel the viewer stopped on opens")
        nextStarts(channel(3).card)
        assertEquals("Channel 3", host.shown?.metadata?.title)
    }

    @Test fun aChannelThatEndsWithoutAScreenReconnects() = playing(channel(1).card, PlaybackInput("live", "https://media.example/live.m3u8", profileId = "owner", live = true)) {
        controller.mutable.value = state.copy(playingSource = SourceCandidate("live-c1", "addon:live", "Live"))
        host.player.rate = 0.0
        host.player.report(PlayerFact.Status("Ended"))
        test.runCurrent()
        assertFalse(state.playbackEnded)
        assertFalse(state.paused)
        assertEquals("Channel 1", host.shown?.metadata?.title)
        pass(3_100)
        assertEquals(listOf("live-c1"), device.opened)
        assertTrue(host.player.started)
        assertEquals(1.0, host.player.rate)
        host.player.present()
        test.runCurrent()
        assertFalse(state.liveReconnecting)
        assertEquals(1, host.players.count { !it.closed })
    }

    @Test fun theProgrammeOfALiveChannelFollowsTheClock() = playing(channel(1).card, PlaybackInput("live", "https://media.example/live.m3u8", profileId = "owner", live = true)) {
        pass(16_000)
        assertEquals("Morning news", host.shown?.metadata?.artist)
        now = 61_000
        pass(16_000)
        assertEquals("Harbour walks", host.shown?.metadata?.artist)
    }

    @Test fun aSeekThatReopensTheSourceWorksWithoutAScreen() {
        val sought = mutableListOf<Long>()
        playing(input = PlaybackInput("first", "https://media.example/first.mp4", profileId = "owner", remoteSeek = { sought += it })) {
            host.player.progress(60_000)
            assertTrue(press(MediaRemoteCommand.SeekForward))
            assertEquals(listOf(70_000L), sought)
            val first = host.player
            controller.mutable.value = state.copy(playback = PlaybackInput("again", "https://media.example/first.mp4", profileId = "owner", positionMillis = 70_000))
            test.runCurrent()
            assertTrue(first.closed)
            assertEquals("again", host.player.input.id)
            nextStarts(episode(1))
        }
    }

    @Test fun aClosedPlayerNoLongerReports() = playing {
        val first = host.player
        press(MediaRemoteCommand.NextTrack)
        nextStarts(episode(2))
        first.end()
        first.report(PlayerFact.Failed)
        pass(10_000)
        assertEquals(episode(2), state.sourceTitle)
        assertNull(state.playbackFailure)
        assertTrue(assertNotNull(host.shown).playing)
    }

    @Test fun aScreenThatComesBackReceivesWhereThePlayerStands() = playing {
        end(); pass(3_200); nextStarts(episode(2))
        host.player.report(PlayerFact.Tracks(PlaybackTracks()))
        host.player.progress(30_000)
        val facts = mutableListOf<PlayerFact>()
        val screen = { fact: PlayerFact -> facts += fact }
        val playback = assertNotNull(session.playback)
        playback.attach(screen)
        assertEquals(listOf(PlayerFact.Tracks(PlaybackTracks()), PlayerFact.Progress(30_000, Runtime), PlayerFact.Status("Playing")), facts)
        playback.detach(screen)
        host.player.progress(31_000)
        assertEquals(3, facts.size)
    }

    private fun Playing.twoSources() {
        device.rows = listOf("dead", "good").map { SourceCandidate(it, "addon:$it", it, quality_height = 1080) }
    }

    @Test fun aSourceThatNeverStartsGivesWayToTheNextOne() = playing {
        twoSources()
        end(); pass(3_200 + SourceSearchMillis)
        assertEquals(listOf("dead"), device.opened)
        pass(19_000)
        assertEquals(1.0, host.player.rate)
        assertEquals(listOf("dead"), device.opened)
        pass(3_500)
        assertEquals(listOf("dead", "good"), device.opened)
        assertTrue(host.running)
        nextStarts(episode(2))
        assertNull(state.playbackFailure)
        assertEquals("Episode 2", host.shown?.metadata?.title)
    }

    @Test fun aSourceThatFailsGivesWayToTheNextOne() = playing {
        twoSources()
        press(MediaRemoteCommand.NextTrack)
        pass(SourceSearchMillis)
        assertEquals(2, host.players.size)
        host.player.report(PlayerFact.Failed)
        test.runCurrent()
        assertTrue(host.running, "iOS must not suspend the app before the next source opens")
        pass(2_100)
        assertEquals(listOf("dead", "good"), device.opened)
        nextStarts(episode(2))
    }

    @Test fun aFailureWithNothingLeftToTryFreesTheLockScreen() = playing {
        host.player.report(PlayerFact.Failed)
        test.runCurrent()
        assertNotNull(state.playbackFailure)
        assertTrue(host.player.closed)
        assertNull(host.shown)
        assertFalse(host.running)
    }

    @Test fun leavingThePlayerClosesItAndFreesTheLockScreen() = playing {
        controller.closePlayer()
        test.runCurrent()
        assertTrue(host.player.closed)
        assertNull(session.playback)
        assertNull(host.shown)
        assertFalse(host.engaged)
        assertFalse(host.running)
    }
}
