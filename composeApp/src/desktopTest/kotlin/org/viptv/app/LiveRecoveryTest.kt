package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.features.player.TvPlayerScene
import org.viptv.app.features.player.TvPlayerState
import org.viptv.app.player.PlaybackErrorDetail
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.player.TvPlaybackDiagnostics
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class LiveRecoveryTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val title = Card(MediaIdentity("channel", "news", emptyList()), provider_id = "live", title = "News", badges = emptyList())
    private val news = SourceCandidate("live-news", "xtream:1", "News")
    private val sport = SourceCandidate("live-sport", "xtream:1", "Sport")
    private val facts = buildJsonObject { put("platform", "android"); put("can_play_direct", true) }

    private class Server {
        var opens = 0
        var refusals = 0
        var refusalMillis = 0L
        val requests = mutableListOf<String>()
        val failures = mutableListOf<JsonObject>()
        var openStatus = HttpStatusCode.OK
        var rejectsDetail = false
        var renewStatus = HttpStatusCode.OK
    }

    private fun TestScope.controller(server: Server): ApplicationController {
        val client = HttpClient(MockEngine) {
            engine {
                dispatcher = StandardTestDispatcher(testScheduler)
                addHandler { request ->
                    val path = request.url.encodedPath
                    fun json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
                        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
                    when {
                        path == "/api/playback" && request.method == HttpMethod.Post -> {
                            if (server.openStatus != HttpStatusCode.OK) {
                                delay(server.refusalMillis)
                                server.refusals++
                                return@addHandler json("""{"error":"source_unavailable"}""", server.openStatus)
                            }
                            server.opens++
                            server.requests += "open:${server.opens}"
                            json("""{"id":"lease-${server.opens}","status":"ready","renew_after_seconds":20,
                                "delivery":{"kind":"direct","url":"https://media.example/live-${server.opens}.m3u8","format":"hls","live":true,"position":0}}""")
                        }
                        path.startsWith("/api/playback/") && request.method == HttpMethod.Delete -> {
                            server.requests += "close:${path.removePrefix("/api/playback/")}"
                            json("{}")
                        }
                        path.endsWith("/synthetic-channel/sources") -> json("""{"error":"fixture_lookup_failure"}""", HttpStatusCode.BadGateway)
                        path.startsWith("/api/playback/") -> json("{}", server.renewStatus)
                        path == PLAYBACK_FAILURES_PATH -> {
                            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                            if (server.rejectsDetail && "detail" in body) return@addHandler json("""{"error":"invalid_playback_failure"}""", HttpStatusCode.BadRequest)
                            server.failures += body
                            json("{}")
                        }
                        else -> json("{}")
                    }
                }
            }
            configureTransport()
        }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(backgroundScope, store)
        controller.connection = remote
        controller.clockMillis = { testScheduler.currentTime }
        controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
            connection.openPlayback(candidate, profile, facts, forceGateway, position, torrents = null, stage = stage)
        }
        controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile", sources = listOf(news, sport),
            sourceTitle = title, preferences = PreferencesSnapshot())
        return controller
    }

    private fun TestScope.present(controller: ApplicationController, statesEnd: Boolean = false): PlaybackInput {
        val input = assertNotNull(controller.state.value.playback)
        assertTrue(input.live)
        controller.observePlaybackFor(input, PlayerFact.Presentation(PresentationProof.NativeRendererPresented, statesEnd = statesEnd))
        controller.observePlaybackFor(input, PlayerFact.Status("Playing"))
        controller.observePlaybackFor(input, PlayerFact.Progress(12_000, null)); runCurrent()
        return input
    }

    private fun TestScope.play(controller: ApplicationController, source: SourceCandidate = news): PlaybackInput {
        controller.playSource(source); runCurrent()
        return present(controller)
    }

    private fun TestScope.fail(controller: ApplicationController, input: PlaybackInput,
        detail: PlaybackErrorDetail = PlaybackErrorDetail("ERROR_CODE_IO_UNSPECIFIED", detail = "cause=PlaylistStuckException")) {
        input.failureDetail = detail
        controller.observePlaybackFor(input, PlayerFact.Failed); runCurrent()
    }

    @Test fun tvDiagnosticsSeparateLiveLookupAdmissionAndPlayerStartupFailures() = runTest {
        val lines = mutableListOf<String>()
        val diagnostics = TvPlaybackDiagnostics(backgroundScope, lines::add)
        val card = title.copy(identity = MediaIdentity("synthetic-channel", "channel", emptyList()))
        fun withDiagnostics(server: Server = Server()) = controller(server).apply {
            tvPlaybackDiagnostics = diagnostics
            mutable.value = state.value.copy(sourceTitle = card)
        }
        val channel = LiveChannel("synthetic-channel", "synthetic-provider", card)
        val lookup = withDiagnostics().apply {
            mutable.value = state.value.copy(livePage = LivePage(channels = listOf(channel), groups = emptyList(),
                connections = emptyList(), complete = true, availability = Availability.AVAILABLE))
        }
        lookup.playLive(channel.id); runCurrent()
        assertNull(lookup.state.value.playback)

        val denied = withDiagnostics(Server().apply { openStatus = HttpStatusCode.BadGateway })
        denied.playSource(news); runCurrent()
        assertNull(denied.state.value.playback)

        val starting = withDiagnostics()
        starting.playSource(news); runCurrent()
        val input = assertNotNull(starting.state.value.playback)
        fail(starting, input, PlaybackErrorDetail("fixture_failure", detail = "synthetic exception body"))

        val events = Regex("tv_playback attempt=([0-9a-f]{16}) (.*)")
        val (attempts, facts) = lines.map { assertNotNull(events.matchEntire(it)).destructured.let { (id, fact) -> id to fact } }.unzip()
        assertEquals(3, attempts.distinct().size)
        assertEquals(listOf(
            "stage=live_lookup_failed delivery=unknown selected_audio=unknown decoder=unknown output=unknown",
            "stage=live_admission_failed delivery=unknown selected_audio=unknown decoder=unknown output=unknown",
            "stage=player_startup_failed delivery=direct selected_audio=unknown decoder=unknown output=unknown",
        ), facts)
        starting.closePlayer()
    }

    private fun TestScope.playOn(controller: ApplicationController, seconds: Int, from: Long = 12_000) {
        val input = assertNotNull(controller.state.value.playback)
        for (second in 1..seconds) {
            advanceTimeBy(1_000)
            controller.observePlaybackFor(input, PlayerFact.Progress(from + second * 1_000L, null)); runCurrent()
        }
    }

    private fun TestScope.end(controller: ApplicationController, atMillis: Long? = null) {
        val input = assertNotNull(controller.state.value.playback)
        if (atMillis != null) controller.observePlaybackFor(input, PlayerFact.Progress(atMillis, null))
        controller.observePlaybackFor(input, PlayerFact.Status("Ended")); runCurrent()
    }

    private fun TestScope.later(millis: Long) { advanceTimeBy(millis + 1); runCurrent() }

    @Test fun aStreamThatEndsReconnectsLikeAFailure() = runTest {
        val server = Server()
        val controller = controller(server)
        val first = play(controller)
        end(controller)
        assertTrue(controller.state.value.liveReconnecting)
        assertFalse(controller.state.value.paused)
        assertFalse(controller.state.value.playbackEnded)
        assertSame(first, controller.state.value.playback)
        later(liveRecoveryDelaysMillis[0])
        assertEquals(listOf("open:1", "close:lease-1", "open:2"), server.requests)
        assertNotSame(first, present(controller))
        assertFalse(controller.state.value.liveReconnecting)
        assertFalse(controller.state.value.paused)
        val record = server.failures.single()
        assertEquals("renderer", record.getValue("cause").jsonPrimitive.content)
        assertEquals("source_cut", record.getValue("operation").jsonPrimitive.content)
        controller.closePlayer()
    }

    @Test fun aRecordingEndsOnItsOwnPageAndStaysThere() = runTest {
        val server = Server()
        val controller = controller(server)
        tune(controller, shown = false)
        present(controller, statesEnd = true)
        repeat(2) { round ->
            playOn(controller, 70)
            end(controller)
            assertEquals(PlaybackFailure.RecordingEnded, controller.state.value.playbackFailure)
            assertFalse(controller.state.value.liveReconnecting)
            server.renewStatus = HttpStatusCode.NotFound
            later(600_000)
            assertEquals(1 + round, server.opens, "neither the ended lease nor a backup starts it again")
            assertEquals(news.id, controller.state.value.playingSource?.id)
            assertEquals(emptyList(), controller.state.value.failedOpens)
            assertEquals(emptyList(), server.failures)
            server.renewStatus = HttpStatusCode.OK
            controller.tryPlaybackAgain(); runCurrent()
            assertEquals(2 + round, server.opens)
            assertNull(controller.state.value.playbackFailure)
            assertFalse(controller.state.value.paused)
            present(controller, statesEnd = true)
        }
        controller.closePlayer()
    }

    @Test fun aRecordingThatDoesNotSayItEndsIsKnownByEndingTwiceAtOnePlace() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        for (place in listOf(95_000L, 140_000L, 90_000L)) {
            playOn(controller, 70)
            end(controller, place)
            assertNull(controller.state.value.playbackFailure, "ended at $place")
            later(liveRecoveryDelaysMillis[0])
            present(controller)
        }
        playOn(controller, 70)
        end(controller, 90_040)
        assertEquals(PlaybackFailure.RecordingEnded, controller.state.value.playbackFailure)
        later(600_000)
        assertEquals(4, server.opens)
        controller.closePlayer()
    }

    @Test fun connectionsOfEqualLengthGoOnWhenThePlayerSeesThatTheyDiffer() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        repeat(5) { drop ->
            playOn(controller, 70)
            assertNotNull(controller.state.value.playback).repeats = false
            end(controller, 72_000)
            assertNull(controller.state.value.playbackFailure, "drop #$drop")
            assertEquals(2 + drop, server.opens, "drop #$drop waits for nothing")
            present(controller)
        }
        controller.closePlayer()
    }

    @Test fun aRecordingWhoseNextConnectionStartsAgainEndsTheFirstTime() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        playOn(controller, 70)
        assertNotNull(controller.state.value.playback).repeats = true
        end(controller, 72_000)
        assertEquals(PlaybackFailure.RecordingEnded, controller.state.value.playbackFailure)
        later(600_000)
        assertEquals(1, server.opens)
        controller.closePlayer()
    }

    @Test fun aPlaylistThatIsOverIsStillDown() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        end(controller)
        for ((tries, wait) in liveRecoveryDelaysMillis.withIndex()) {
            assertEquals(tries + 1, controller.liveRecovery?.attempts)
            assertTrue(controller.state.value.liveReconnecting)
            later(wait)
            assertEquals(2 + tries, server.opens)
            val input = assertNotNull(controller.state.value.playback)
            controller.observePlaybackFor(input, PlayerFact.Presentation(PresentationProof.NativeRendererPresented, statesEnd = true)); runCurrent()
            if (tries < liveRecoveryDelaysMillis.lastIndex) assertNull(controller.state.value.playback, "the old seconds don't play again")
        }
        assertEquals(PlaybackFailure.Failed, controller.state.value.playbackFailure)
        assertEquals(emptySet(), controller.liveGatewayFallback)
        controller.closePlayer()
    }

    @Test fun aChannelThatComesBackAfterAPlaylistThatWasOverPlaysOn() = runTest {
        val controller = controller(Server())
        play(controller)
        end(controller)
        later(liveRecoveryDelaysMillis[0])
        val over = assertNotNull(controller.state.value.playback)
        controller.observePlaybackFor(over, PlayerFact.Presentation(PresentationProof.NativeRendererPresented, statesEnd = true)); runCurrent()
        later(liveRecoveryDelaysMillis[1])
        present(controller)
        assertFalse(controller.state.value.liveReconnecting)
        playOn(controller, 61)
        assertNull(controller.liveRecovery)
        controller.closePlayer()
    }

    private val losses = listOf<TestScope.(ApplicationController) -> Unit>(
        { end(it) },
        { fail(it, assertNotNull(it.state.value.playback)) },
    )

    @Test fun aChannelThatPlaysTenSecondsAndDiesUsesUpItsTries() {
        for (lose in losses) runTest {
            val server = Server()
            val controller = controller(server)
            play(controller)
            for ((tries, wait) in liveRecoveryDelaysMillis.withIndex()) {
                playOn(controller, 10)
                lose(controller)
                assertEquals(tries + 1, controller.liveRecovery?.attempts)
                later(wait)
                present(controller)
                assertFalse(controller.state.value.liveReconnecting)
            }
            playOn(controller, 10)
            lose(controller)
            assertEquals(PlaybackFailure.Failed, controller.state.value.playbackFailure)
            later(600_000)
            assertEquals(1 + liveRecoveryDelaysMillis.size, server.opens)
            controller.closePlayer()
        }
    }

    @Test fun twoSourcesThatPlayTenSecondsAndDieEndOnTheFailurePage() = runTest {
        val server = Server()
        val controller = controller(server)
        tune(controller, shown = true)
        for (source in listOf(news, sport)) {
            for (wait in liveRecoveryDelaysMillis) {
                assertEquals(source.id, controller.state.value.playingSource?.id)
                playOn(controller, 10)
                end(controller)
                later(wait)
                present(controller)
            }
            playOn(controller, 10)
            end(controller)
            if (source === news) present(controller)
        }
        assertEquals(PlaybackFailure.Failed, controller.state.value.playbackFailure)
        assertEquals(2 * (1 + liveRecoveryDelaysMillis.size), server.opens)
        controller.closePlayer()
    }

    @Test fun aChannelThatPlaysForMoreThanAMinuteKeepsItsTries() {
        for ((kind, lose) in losses.withIndex()) runTest {
            val controller = controller(Server())
            play(controller)
            repeat(liveRecoveryDelaysMillis.size + 3) { drop ->
                playOn(controller, 61, from = 12_000 + drop * 5_000L)
                lose(controller)
                assertEquals(kind, controller.liveRecovery?.attempts, "drop #$drop")
                later(liveRecoveryDelaysMillis[0])
                present(controller)
            }
            assertNull(controller.state.value.playbackFailure)
            controller.closePlayer()
        }
    }

    @Test fun onlyPlayingWithoutABreakCountsTowardsTheMinute() = runTest {
        val controller = controller(Server())
        fail(controller, play(controller))
        later(liveRecoveryDelaysMillis[0])
        val input = present(controller)
        playOn(controller, 50)
        controller.setPlaybackPaused(true)
        controller.observePlaybackFor(input, PlayerFact.Status("Paused"))
        later(600_000)
        controller.setPlaybackPaused(false)
        controller.observePlaybackFor(input, PlayerFact.Status("Playing"))
        playOn(controller, 5, from = 62_000)
        assertNotNull(controller.liveRecovery, "a pause is no playing")
        controller.observePlaybackFor(input, PlayerFact.Status("Buffering"))
        controller.observePlaybackFor(input, PlayerFact.Status("Playing"))
        playOn(controller, 59, from = 70_000)
        assertNotNull(controller.liveRecovery, "waiting for media begins the minute anew")
        playOn(controller, 3, from = 129_000)
        assertNull(controller.liveRecovery)
        controller.closePlayer()
    }

    @Test fun aStreamThatClosesAfterPlayingOnReconnectsAtOnceForAsLongAsItPlays() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        repeat(20) { drop ->
            playOn(controller, 42, from = drop * 1_000L)
            end(controller)
            assertEquals(2 + drop, server.opens, "drop #$drop waits for nothing")
            assertEquals(0, controller.liveRecovery?.attempts, "drop #$drop")
            assertTrue(controller.state.value.liveReconnecting, "drop #$drop")
            assertFalse(controller.state.value.paused, "drop #$drop")
            present(controller)
            assertFalse(controller.state.value.liveReconnecting, "drop #$drop")
        }
        assertNull(controller.state.value.playbackFailure)
        assertEquals(news.id, controller.state.value.playingSource?.id)
        controller.closePlayer()
    }

    @Test fun aClipThatEndsAtOnePlaceUsesUpItsTriesInsteadOfRepeating() {
        for (statesEnd in listOf(false, true)) runTest {
            val server = Server()
            val controller = controller(server)
            tune(controller, shown = false)
            controller.mutable.value = controller.state.value.copy(sources = listOf(news))
            present(controller, statesEnd = statesEnd)
            playOn(controller, 30)
            end(controller)
            assertEquals(2, server.opens, "the first end may be a closed connection")
            for (wait in liveRecoveryDelaysMillis) {
                present(controller, statesEnd = statesEnd)
                playOn(controller, 30)
                end(controller)
                later(wait)
            }
            present(controller, statesEnd = statesEnd)
            playOn(controller, 30)
            end(controller)
            assertEquals(PlaybackFailure.Failed, controller.state.value.playbackFailure, "statesEnd=$statesEnd")
            later(600_000)
            assertEquals(2 + liveRecoveryDelaysMillis.size, server.opens, "statesEnd=$statesEnd")
            controller.closePlayer()
        }
    }

    @Test fun aRefusedReconnectAfterPlayingOnWaitsLikeAnyFailure() = runTest {
        val server = Server()
        val controller = controller(server)
        play(controller)
        playOn(controller, 42)
        server.openStatus = HttpStatusCode.BadGateway
        end(controller)
        assertEquals(1, controller.liveRecovery?.attempts)
        server.openStatus = HttpStatusCode.OK
        later(liveRecoveryDelaysMillis[0])
        present(controller)
        assertFalse(controller.state.value.liveReconnecting)
        controller.closePlayer()
    }

    private class Away(val name: String, val leave: ApplicationController.() -> Unit, val back: ApplicationController.() -> Unit)
    private val absences = listOf(
        Away("paused", { setPlaybackPaused(true) }, { setPlaybackPaused(false) }),
        Away("background", { suspendPlayback() }, { resumePlayback() }),
    )

    @Test fun anEndWhilePausedOrAwayWaitsForTheViewerAndUsesNoTry() {
        for (absence in absences) for (lose in losses) runTest {
            val server = Server()
            val controller = controller(server)
            tune(controller, shown = true)
            absence.leave(controller); runCurrent()
            lose(controller)
            later(1_200_000)
            assertEquals(1, server.opens, absence.name)
            assertFalse(controller.state.value.liveReconnecting, absence.name)
            assertNull(controller.state.value.playbackFailure, absence.name)
            absence.back(controller); runCurrent()
            assertEquals(2, server.opens, "${absence.name}: reconnects at once")
            assertTrue(controller.state.value.liveReconnecting, absence.name)
            assertFalse(controller.state.value.paused, absence.name)
            assertEquals(1, controller.liveRecovery?.attempts, absence.name)
            present(controller)
            assertFalse(controller.state.value.liveReconnecting, absence.name)
            assertEquals(news.id, controller.state.value.playingSource?.id, absence.name)
            controller.closePlayer()
        }
    }

    @Test fun leavingWhileReconnectingOpensNothingUntilTheReturn() {
        for (absence in absences) runTest {
            val server = Server()
            val controller = controller(server)
            tune(controller, shown = true)
            end(controller)
            advanceTimeBy(1_000)
            absence.leave(controller)
            later(1_200_000)
            assertEquals(1, server.opens, absence.name)
            assertFalse(controller.state.value.liveReconnecting, absence.name)
            absence.back(controller); runCurrent()
            assertEquals(2, server.opens, absence.name)
            assertEquals(1, controller.liveRecovery?.attempts, absence.name)
            controller.closePlayer()
        }
    }

    @Test fun anOpeningThatFailsInTheBackgroundKeepsTheSourceAndTheTries() = runTest {
        val server = Server()
        val controller = controller(server)
        tune(controller, shown = true)
        end(controller)
        advanceTimeBy(liveRecoveryDelaysMillis[0])
        server.openStatus = HttpStatusCode.BadGateway
        server.refusalMillis = 1_000
        runCurrent()
        controller.suspendPlayback(); runCurrent()
        assertEquals(0, server.refusals)
        later(1_200_000)
        assertEquals(1, server.refusals)
        assertEquals(news.id, controller.state.value.playingSource?.id)
        assertNull(controller.state.value.playbackFailure)
        server.openStatus = HttpStatusCode.OK
        controller.resumePlayback(); runCurrent()
        assertEquals(news.id, controller.state.value.playingSource?.id)
        assertEquals(2, server.opens)
        controller.closePlayer()
    }

    @Test fun aTransientLiveFailureReopensAFreshSessionAndResumes() = runTest {
        val server = Server()
        val controller = controller(server)
        val first = play(controller)
        fail(controller, first, PlaybackErrorDetail("ERROR_CODE_IO_BAD_HTTP_STATUS", 404, "cause=InvalidResponseCodeException"))
        assertNull(controller.state.value.playbackFailure, "A live failure waits on the last frame instead of the failure page")
        assertTrue(controller.state.value.liveReconnecting)
        assertSame(first, controller.state.value.playback)
        assertEquals(listOf("open:1"), server.requests)
        advanceTimeBy(liveRecoveryDelaysMillis.first() + 1); runCurrent()
        assertEquals(listOf("open:1", "close:lease-1", "open:2"), server.requests, "The old session closes before the new one opens")
        assertTrue(controller.state.value.liveReconnecting, "Reconnecting stays up until the recovered stream presents a frame")
        val second = present(controller)
        assertNotSame(first, second)
        assertNull(controller.state.value.playbackFailure)
        assertFalse(controller.state.value.liveReconnecting)
        val record = server.failures.single()
        assertEquals("renderer", record.getValue("cause").jsonPrimitive.content)
        assertEquals("ERROR_CODE_IO_BAD_HTTP_STATUS", record.getValue("operation").jsonPrimitive.content)
        assertEquals(404, record.getValue("status").jsonPrimitive.int)
        assertEquals("cause=InvalidResponseCodeException", record.getValue("detail").jsonPrimitive.content)
        assertEquals("lease-1", record.getValue("playback_id").jsonPrimitive.content)
        controller.closePlayer()
    }

    @Test fun repeatedFailuresWhileARetryWaitsCountOnce() = runTest {
        val server = Server()
        val controller = controller(server)
        val input = play(controller)
        fail(controller, input)
        controller.observePlaybackFor(input, PlayerFact.Undecodable)
        controller.observePlaybackFor(input, PlayerFact.Failed); runCurrent()
        assertEquals(1, controller.liveRecovery?.attempts)
        assertEquals(1, server.failures.size)
        advanceTimeBy(liveRecoveryDelaysMillis.first() + 1); runCurrent()
        assertEquals(2, server.opens)
        controller.closePlayer()
    }

    @Test fun theTvFirstFrameWatchdogKeepsALiveStreamRecoverable() {
        val state = TvPlayerState(PlaybackInput("live", "https://media.example/live.m3u8", live = true), emptyList(), TvPlayerScene.Controls)
        state.observe(PlayerFact.Status("Playing"))
        val fired = (1..14).count { tick -> state.observe(PlayerFact.Progress(tick * 1_000L, null)); state.checkFirstFrame() }
        assertEquals(2, fired)
        assertFalse(state.undecodable)
    }

    @Test fun retriesUsedUpShowTheFailure() = runTest {
        val server = Server()
        val controller = controller(server)
        var input = play(controller)
        for (wait in liveRecoveryDelaysMillis) {
            fail(controller, input)
            assertNull(controller.state.value.playbackFailure)
            advanceTimeBy(wait + 1); runCurrent()
            input = assertNotNull(controller.state.value.playback)
        }
        assertEquals(1 + liveRecoveryDelaysMillis.size, server.opens)
        fail(controller, input)
        assertEquals(PlaybackFailure.Failed, controller.state.value.playbackFailure)
        assertEquals(1 + liveRecoveryDelaysMillis.size, server.failures.size)
        advanceTimeBy(60_000); runCurrent()
        assertEquals(1 + liveRecoveryDelaysMillis.size, server.opens, "Nothing reopens after the failure is shown")
        controller.closePlayer()
    }

    private fun TestScope.tune(controller: ApplicationController, shown: Boolean) {
        controller.playSource(news); runCurrent()
        controller.livePlaybackChannel = "news"
        controller.liveAutoFailover = true
        if (shown) present(controller)
    }

    private fun TestScope.showsNothing(controller: ApplicationController, work: PlayerFact.Working) {
        val input = assertNotNull(controller.state.value.playback)
        controller.observePlaybackFor(input, PlayerFact.Status("Buffering"))
        controller.observePlaybackFor(input, work); runCurrent()
        advanceTimeBy(PLAYBACK_STALL_WINDOW_MILLIS + 1); runCurrent()
    }

    @Test fun aPlayerThatHangsKeepsTheChannelOnItsSource() {
        val hangs = listOf<TestScope.(ApplicationController) -> Unit>(
            { it.observePlaybackFor(assertNotNull(it.state.value.playback), PlayerFact.Stuck); runCurrent() },
            { showsNothing(it, PlayerFact.Working(0, 0, fed = false, silentMillis = 6_000)) },
        )
        for (shown in listOf(true, false)) for ((way, hang) in hangs.withIndex()) runTest {
            val case = "shown=$shown way=$way"
            val server = Server()
            val controller = controller(server)
            tune(controller, shown)
            for (wait in liveRecoveryDelaysMillis) {
                hang(controller)
                assertTrue(controller.state.value.liveReconnecting, case)
                advanceTimeBy(wait + 1); runCurrent()
                assertEquals(news.id, controller.state.value.playingSource?.id, case)
            }
            hang(controller)
            assertEquals(PlaybackFailure.DeviceStalled, controller.state.value.playbackFailure, case)
            advanceTimeBy(60_000); runCurrent()
            assertEquals(news.id, controller.state.value.playingSource?.id, case)
            assertEquals(1 + liveRecoveryDelaysMillis.size, server.opens, case)
            controller.closePlayer()
        }
    }

    @Test fun enoughMediaWithoutAPictureReconnectsOnceThenMovesToABackup() {
        for (shown in listOf(true, false)) runTest {
            val server = Server()
            val controller = controller(server)
            val noPicture = PlayerFact.Working(9_000_000, 0, fed = true)
            tune(controller, shown)
            showsNothing(controller, noPicture)
            advanceTimeBy(liveRecoveryDelaysMillis.first() + 1); runCurrent()
            assertEquals(news.id, controller.state.value.playingSource?.id, "shown=$shown")
            assertTrue(controller.liveGatewayFallback.isEmpty(), "shown=$shown")
            assertEquals(2, server.opens, "shown=$shown")
            showsNothing(controller, noPicture)
            assertEquals(sport.id, controller.state.value.playingSource?.id, "shown=$shown")
            assertEquals(3, server.opens, "shown=$shown")
            for (delay in liveRecoveryDelaysMillis) {
                showsNothing(controller, noPicture)
                advanceTimeBy(delay + 1); runCurrent()
            }
            showsNothing(controller, noPicture)
            assertEquals(PlaybackFailure.DeviceStalled, controller.state.value.playbackFailure, "shown=$shown")
            assertEquals(sport.id, controller.state.value.playingSource?.id, "shown=$shown")
            assertEquals(3 + liveRecoveryDelaysMillis.size, server.opens, "shown=$shown")
            controller.closePlayer()
        }
    }

    @Test fun aFailedReopenKeepsRecovering() = runTest {
        val server = Server()
        val controller = controller(server)
        fail(controller, play(controller))
        server.openStatus = HttpStatusCode.BadGateway
        advanceTimeBy(liveRecoveryDelaysMillis[0] + 1); runCurrent()
        assertNull(controller.state.value.playbackFailure)
        server.openStatus = HttpStatusCode.OK
        advanceTimeBy(liveRecoveryDelaysMillis[1] + 1); runCurrent()
        present(controller)
        assertEquals(2, server.opens)
        assertNull(controller.state.value.playbackFailure)
        assertEquals(listOf("renderer", "open_failed"), server.failures.map { it.getValue("cause").jsonPrimitive.content })
        controller.closePlayer()
    }

    @Test fun aFailedFirstOpenEntersRecoveryBackoffAndSucceedsOnRetry() = runTest {
        val server = Server().apply { openStatus = HttpStatusCode.BadGateway }
        val controller = controller(server)
        controller.livePlaybackChannel = "news"
        controller.playSource(news); runCurrent()
        assertEquals(Screen.Player, controller.state.value.screen)
        assertTrue(controller.state.value.liveReconnecting)
        assertNull(controller.state.value.playbackFailure)
        assertEquals(1, controller.liveRecovery?.attempts)
        assertEquals(0, server.opens)
        advanceTimeBy(liveRecoveryDelaysMillis[0] + 1); runCurrent()
        assertTrue(controller.state.value.liveReconnecting)
        assertEquals(2, controller.liveRecovery?.attempts)
        server.openStatus = HttpStatusCode.OK
        advanceTimeBy(liveRecoveryDelaysMillis[1] + 1); runCurrent()
        assertEquals(1, server.opens)
        assertTrue(controller.state.value.liveReconnecting)
        present(controller)
        assertFalse(controller.state.value.liveReconnecting)
        assertNull(controller.state.value.playbackFailure)
        controller.closePlayer()
    }

    @Test fun permanentOpenFailuresSkipLiveRecoveryBackoff() = runTest {
        for (status in listOf(HttpStatusCode.Forbidden, HttpStatusCode.NotFound, HttpStatusCode.NotAcceptable)) {
            val server = Server().apply { openStatus = status }
            val controller = controller(server)
            controller.livePlaybackChannel = "news"
            controller.playSource(news); runCurrent()
            assertNull(controller.liveRecovery, "status $status must not enter backoff")
            assertFalse(controller.state.value.liveReconnecting, "status $status must not show reconnecting")
            assertEquals(PlaybackFailure.Failed, controller.state.value.playbackFailure, "status $status fails immediately")
            advanceTimeBy(60_000); runCurrent()
            assertEquals(0, server.opens)
            controller.closePlayer()
        }
    }

    @Test fun navigatingBackDuringFirstOpenRecoveryAbortsAndDoesNotLeakRetries() = runTest {
        val server = Server().apply { openStatus = HttpStatusCode.BadGateway }
        val controller = controller(server)
        controller.livePlaybackChannel = "news"
        controller.playSource(news); runCurrent()
        assertEquals(Screen.Player, controller.state.value.screen)
        assertTrue(controller.state.value.liveReconnecting)
        controller.navigateBack(); runCurrent()
        assertEquals(Screen.Sources, controller.state.value.screen)
        assertNull(controller.liveRecovery)
        assertFalse(controller.state.value.liveReconnecting)
        server.openStatus = HttpStatusCode.OK
        advanceTimeBy(120_000); runCurrent()
        assertEquals(0, server.opens, "No retry runs after Back")
    }

    @Test fun aChannelSwitchClosesTheOldSessionFirst() = runTest {
        val server = Server()
        val controller = controller(server)
        fail(controller, play(controller))
        play(controller, sport)
        assertEquals(listOf("open:1", "close:lease-1", "open:2"), server.requests)
        advanceTimeBy(60_000); runCurrent()
        assertEquals(2, server.opens, "Switching channels cancels the pending recovery")
        assertEquals(sport.id, controller.state.value.playingSource?.id)
        controller.closePlayer()
    }

    @Test fun closingThePlayerCancelsRecovery() = runTest {
        val server = Server()
        val controller = controller(server)
        fail(controller, play(controller))
        controller.closePlayer(); runCurrent()
        advanceTimeBy(60_000); runCurrent()
        assertEquals(1, server.opens)
        assertNull(controller.state.value.playback)
    }

    @Test fun aServerWithoutTheDetailFieldStillGetsTheReport() = runTest {
        val server = Server().apply { rejectsDetail = true }
        val controller = controller(server)
        fail(controller, play(controller))
        val record = server.failures.single()
        assertEquals("ERROR_CODE_IO_UNSPECIFIED", record.getValue("operation").jsonPrimitive.content)
        assertFalse("detail" in record)
        controller.closePlayer()
    }

    @Test fun failureDetailKeepsOnlySafeCharacters() {
        assertEquals("renderer=MediaCodecVideoRenderer;format=video/avc;size=1920x1080;cause=Media_Codec",
            failureDetailText("renderer=MediaCodecVideoRenderer;format=video/avc;size=1920x1080;cause=Media Codec"))
        assertEquals(160, failureDetailText("x".repeat(400))?.length)
    }

    @Test fun theTvPlayerKeepsWaitingWhenALiveRendererFails() {
        val live = TvPlayerState(PlaybackInput("live", "https://media.example/live.m3u8", live = true), emptyList(), TvPlayerScene.Controls)
        live.observe(PlayerFact.Failed)
        assertFalse(live.failed)
        assertTrue(live.buffering)
        val title = TvPlayerState(PlaybackInput("vod", "https://media.example/movie.mp4"), emptyList(), TvPlayerScene.Controls)
        title.observe(PlayerFact.Failed)
        assertTrue(title.failed)
    }
}
