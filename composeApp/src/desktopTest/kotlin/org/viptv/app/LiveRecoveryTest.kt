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
        val requests = mutableListOf<String>()
        val failures = mutableListOf<JsonObject>()
        var openStatus = HttpStatusCode.OK
        var rejectsDetail = false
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
                            if (server.openStatus != HttpStatusCode.OK) return@addHandler json("""{"error":"source_unavailable"}""", server.openStatus)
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

    private fun TestScope.present(controller: ApplicationController): PlaybackInput {
        val input = assertNotNull(controller.state.value.playback)
        assertTrue(input.live)
        controller.observePlaybackFor(input, PlayerFact.Presentation(PresentationProof.NativeRendererPresented))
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
            controller.liveGatewayFallback += news.id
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
            if (shown) {
                advanceTimeBy(liveRecoveryDelaysMillis.first() + 1); runCurrent()
                assertEquals(2, server.opens)
                showsNothing(controller, noPicture)
            }
            assertEquals(news.id, controller.state.value.playingSource?.id, "shown=$shown")
            assertEquals(setOf(news.id), controller.liveGatewayFallback, "shown=$shown")
            val opens = if (shown) 3 else 2
            assertEquals(opens, server.opens, "shown=$shown")
            showsNothing(controller, noPicture)
            assertEquals(sport.id, controller.state.value.playingSource?.id, "shown=$shown")
            assertEquals(opens + 1, server.opens, "shown=$shown")
            repeat(20) { if (controller.state.value.playbackFailure == null) { showsNothing(controller, noPicture); advanceTimeBy(liveRecoveryDelaysMillis.last() + 1); runCurrent() } }
            assertEquals(PlaybackFailure.DeviceStalled, controller.state.value.playbackFailure, "shown=$shown")
            assertEquals(sport.id, controller.state.value.playingSource?.id, "shown=$shown")
            assertEquals(opens + 2 + liveRecoveryDelaysMillis.size, server.opens, "shown=$shown")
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
        assertNull(controller.liveRecovery)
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

    @Test fun healthyPlaybackEarnsAFreshSetOfRetries() = runTest {
        val server = Server()
        val controller = controller(server)
        fail(controller, play(controller))
        assertTrue(controller.state.value.liveReconnecting)
        advanceTimeBy(liveRecoveryDelaysMillis[0] + 1); runCurrent()
        present(controller)
        assertNull(controller.liveRecovery)
        assertFalse(controller.state.value.liveReconnecting)
        controller.closePlayer()
    }

    @Test fun aFlakyChannelDroppingEvery20SecondsResetsItsRetryBudgetOnEachFrame() = runTest {
        val server = Server()
        val controller = controller(server)
        var input = play(controller)
        repeat(liveRecoveryDelaysMillis.size + 3) { drop ->
            advanceTimeBy(20_000); runCurrent()
            fail(controller, input)
            assertEquals(1, controller.liveRecovery?.attempts, "drop #$drop starts from a fresh budget")
            assertTrue(controller.state.value.liveReconnecting)
            assertNull(controller.state.value.playbackFailure)
            advanceTimeBy(liveRecoveryDelaysMillis[0] + 1); runCurrent()
            input = present(controller)
            assertNull(controller.liveRecovery)
            assertFalse(controller.state.value.liveReconnecting)
        }
        assertEquals(1 + liveRecoveryDelaysMillis.size + 3, server.opens)
        assertNull(controller.state.value.playbackFailure)
        controller.closePlayer()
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
