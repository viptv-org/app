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
import org.viptv.app.player.BufferedRange
import org.viptv.app.player.PLAYBACK_WAIT_LIMIT_MILLIS
import org.viptv.app.player.PLAYBACK_WAIT_NOTICE_MILLIS
import org.viptv.app.player.PlaybackErrorDetail
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlaybackWaitNotice
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.bufferedWork
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackStallTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val title = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "metadata", title = "Movie", badges = emptyList())
    private val source = SourceCandidate("opaque-stream", "addon:1", "Fixture")
    private val facts = buildJsonObject { put("platform", "android"); put("can_play_direct", true) }

    private class Server {
        val opens = mutableListOf<JsonObject>()
        val progress = mutableListOf<JsonObject>()
        val failures = mutableListOf<JsonObject>()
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
                            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                            server.opens += body
                            json("""{"id":"lease-${server.opens.size}","status":"ready","renew_after_seconds":20,
                                "delivery":{"kind":"direct","url":"https://media.example/movie-${server.opens.size}.mp4","position":${body.getValue("position")}}}""")
                        }
                        path.endsWith("/heartbeat") -> json("{}")
                        path == "/api/playback-failures" -> {
                            server.failures += Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                            json("{}")
                        }
                        path.startsWith("/api/playback/") && request.method == HttpMethod.Delete -> json("{}")
                        path.endsWith("/progress") -> {
                            server.progress += Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                            json("{}")
                        }
                        else -> json("{}", HttpStatusCode.NotFound)
                    }
                }
            }
            configureTransport()
        }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(backgroundScope, store)
        controller.connection = remote
        controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
            connection.openPlayback(candidate, profile, facts, forceGateway, position, torrents = null, stage = stage)
        }
        controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile", sources = listOf(source),
            sourceTitle = title, preferences = PreferencesSnapshot())
        return controller
    }

    private fun TestScope.play(controller: ApplicationController, positionMillis: Long = 754_000): PlaybackInput {
        controller.playSource(source); runCurrent()
        val input = assertNotNull(controller.state.value.playback)
        controller.observePlaybackFor(input, PlayerFact.Status("Playing"))
        controller.observePlaybackFor(input, PlayerFact.Progress(positionMillis, 1_400_000)); runCurrent()
        return input
    }

    private val stalled = PlaybackFailure.Failed

    @Test fun aWaitingStreamWithoutProgressFailsAfterTheWindow() = runTest {
        val server = Server()
        val controller = controller(server)
        val input = play(controller)
        controller.observePlaybackFor(input, PlayerFact.Status("Buffering"))
        advanceTimeBy(PLAYBACK_STALL_WINDOW_MILLIS - 1); runCurrent()
        assertNull(controller.state.value.playbackFailure, "The stall window has not closed yet")
        advanceTimeBy(2); runCurrent()
        val state = controller.state.value
        assertEquals(stalled, state.playbackFailure)
        assertSame(input, state.playback, "The failure is shown over the player, not on the source list")
        assertEquals(Screen.Player, state.screen)
        controller.closePlayer()
    }

    @Test fun progressInsideTheWindowRestartsIt() = runTest {
        val server = Server()
        val controller = controller(server)
        val input = play(controller)
        controller.observePlaybackFor(input, PlayerFact.Status("Buffering"))
        advanceTimeBy(20_000); runCurrent()
        controller.observePlaybackFor(input, PlayerFact.Progress(760_000, 1_400_000)); runCurrent()
        advanceTimeBy(PLAYBACK_STALL_WINDOW_MILLIS - 1); runCurrent()
        assertNull(controller.state.value.playbackFailure, "A clock that advances is not a stall")
        advanceTimeBy(2); runCurrent()
        assertEquals(stalled, controller.state.value.playbackFailure)
        controller.closePlayer()
    }

    @Test fun aSettledStatusCancelsTheDeadline() = runTest {
        val server = Server()
        val controller = controller(server)
        val input = play(controller)
        controller.observePlaybackFor(input, PlayerFact.Status("Buffering"))
        advanceTimeBy(10_000); runCurrent()
        controller.observePlaybackFor(input, PlayerFact.Status("Playing")); runCurrent()
        advanceTimeBy(2 * PLAYBACK_STALL_WINDOW_MILLIS); runCurrent()
        assertNull(controller.state.value.playbackFailure)
        controller.closePlayer()
    }

    @Test fun theDeadlineIsDroppedWhenTheSourceIsReplaced() = runTest {
        val server = Server()
        val controller = controller(server)
        val input = play(controller)
        controller.observePlaybackFor(input, PlayerFact.Status("Buffering"))
        assertNotNull(controller.playbackStall)
        controller.closePlayer(); runCurrent()
        assertNull(controller.playbackStall)
        advanceTimeBy(2 * PLAYBACK_STALL_WINDOW_MILLIS); runCurrent()
        assertNull(controller.state.value.playbackFailure)
    }

    @Test fun aTorrentKeepsItsOwnStartupBudget() = runTest {
        val server = Server()
        val controller = controller(server)
        controller.mutable.value = controller.state.value.copy(sources = listOf(source.copy(delivery = "torrent")))
        controller.playSource(source.copy(delivery = "torrent")); runCurrent()
        val input = assertNotNull(controller.state.value.playback)
        controller.observePlaybackFor(input, PlayerFact.Status("Buffering"))
        advanceTimeBy(3 * PLAYBACK_STALL_WINDOW_MILLIS); runCurrent()
        assertNull(controller.state.value.playbackFailure)
        controller.closePlayer()
    }

    @Test fun retryAfterAStallSavesThePositionAndReopensTheSameSource() = runTest {
        val server = Server()
        val controller = controller(server)
        val input = play(controller)
        controller.observePlaybackFor(input, PlayerFact.Status("Buffering"))
        advanceTimeBy(PLAYBACK_STALL_WINDOW_MILLIS + 1); runCurrent()
        assertEquals(stalled, controller.state.value.playbackFailure)
        controller.retrySource(source); runCurrent()
        assertEquals(2, server.opens.size)
        assertEquals(listOf("opaque-stream", "opaque-stream"), server.opens.map { it.getValue("stream_id").jsonPrimitive.content })
        assertTrue(server.opens[1].getValue("resume").jsonPrimitive.boolean, "Retry resumes where the viewer was, not from the start")
        val record = Json.decodeFromJsonElement<PlaybackRecord>(server.progress.last().getValue("record"))
        assertEquals(754_000L, record.position_millis)
        val state = controller.state.value
        assertNull(state.playbackFailure)
        assertEquals(Screen.Player, state.screen)
        assertEquals("lease-2", state.playback?.id)
        controller.closePlayer()
    }

    private fun TestScope.waits(controller: ApplicationController, input: PlaybackInput, seconds: Int, from: Int = 0, work: (Int) -> PlayerFact.Working) {
        for (second in from until from + seconds) {
            controller.observePlaybackFor(input, work(second)); runCurrent()
            advanceTimeBy(1_000); runCurrent()
        }
    }

    private fun decodes(second: Int) = PlayerFact.Working(loaded = 9_000_000, decoded = 100L + second, fed = true)
    private fun idles(second: Int) = PlayerFact.Working(loaded = 9_000_000L + second, decoded = 100, fed = true)
    private fun loads(second: Int) = PlayerFact.Working(loaded = 1_000L * second, decoded = 100, fed = false)
    private fun hangs(second: Int) = PlayerFact.Working(loaded = 0, decoded = 0, fed = false, silentMillis = 1_000L * second)

    private fun waiting(live: Boolean = false, test: TestScope.(ApplicationController, PlaybackInput, Server) -> Unit) = runTest {
        val server = Server()
        val controller = controller(server)
        var input = play(controller)
        if (live) {
            input = PlaybackInput("channel", "https://media.example/live.m3u8", profileId = "profile", live = true)
            controller.updateState { it.copy(playback = input) }
        }
        controller.observePlaybackFor(input, PlayerFact.Status("Buffering"))
        test(controller, input, server)
        controller.closePlayer()
    }

    private fun Server.failure(name: String) = failures.single().getValue(name).jsonPrimitive.content

    @Test fun aSlowDecoderIsWaitedForUntilItsPictureComes() = waiting { controller, input, server ->
        waits(controller, input, 110, work = ::decodes)
        assertNull(controller.state.value.playbackFailure, "the device was still decoding")
        controller.observePlaybackFor(input, PlayerFact.Status("Playing"))
        advanceTimeBy(2 * PLAYBACK_WAIT_LIMIT_MILLIS); runCurrent()
        assertNull(controller.state.value.playbackFailure)
        assertTrue(server.failures.isEmpty())
    }

    @Test fun aDecoderThatDoesNothingEndsTheWaitAndNamesTheDevice() = waiting { controller, input, server ->
        waits(controller, input, 29, work = ::idles)
        assertNull(controller.state.value.playbackFailure)
        waits(controller, input, 2, from = 29, work = ::idles)
        val state = controller.state.value
        assertEquals(PlaybackFailure.DeviceStalled, state.playbackFailure)
        assertTrue(state.paused)
        assertTrue(state.failedOpens.isEmpty(), "the source did nothing wrong")
        assertEquals("stall", server.failure("cause"))
        assertEquals("stall_no_frames", server.failure("operation"))
        assertEquals("fed=true;frames=0;loaded=true", server.failure("detail"))
    }

    @Test fun noWaitOutlastsTheLimit() {
        for ((work, failure, operation) in listOf(Triple(::decodes, PlaybackFailure.DeviceStalled, "stall_no_movement"),
                Triple(::loads, PlaybackFailure.Failed, "stall_slow_data"))) waiting { controller, input, server ->
            waits(controller, input, 119, work = work)
            assertNull(controller.state.value.playbackFailure, operation)
            waits(controller, input, 2, from = 119, work = work)
            assertEquals(failure, controller.state.value.playbackFailure, operation)
            assertEquals(operation, server.failure("operation"))
        }
    }

    @Test fun aSourceThatStopsSendingEndsTheWaitAndIsNamed() = waiting { controller, input, server ->
        waits(controller, input, 20, work = ::loads)
        waits(controller, input, 28, from = 20) { loads(19) }
        assertNull(controller.state.value.playbackFailure, "it sent something 29 s ago")
        waits(controller, input, 3, from = 48) { loads(19) }
        assertEquals(stalled, controller.state.value.playbackFailure)
        assertEquals("stall_no_data", server.failure("operation"))
    }

    @Test fun anotherPlaceBeginsAnotherWait() = waiting { controller, input, _ ->
        waits(controller, input, 100, work = ::decodes)
        controller.observePlaybackFor(input, PlayerFact.Progress(900_000, 1_400_000)); runCurrent()
        assertNull(controller.state.value.waitNotice)
        waits(controller, input, 100, from = 100, work = ::decodes)
        assertNull(controller.state.value.playbackFailure)
    }

    @Test fun aLongWaitSaysWhatItIsWaitingFor() {
        for ((work, notice) in listOf(::decodes to PlaybackWaitNotice.Device, ::loads to PlaybackWaitNotice.Loading)) waiting { controller, input, _ ->
            val quiet = (PLAYBACK_WAIT_NOTICE_MILLIS / 1_000).toInt() - 1
            waits(controller, input, quiet, work = work)
            assertNull(controller.state.value.waitNotice)
            waits(controller, input, 2, from = quiet, work = work)
            assertEquals(notice, controller.state.value.waitNotice)
            controller.observePlaybackFor(input, PlayerFact.Status("Playing")); runCurrent()
            assertNull(controller.state.value.waitNotice)
        }
    }

    @Test fun aWaitThatMovesFromLoadingToDecodingSaysSo() = waiting { controller, input, _ ->
        waits(controller, input, 12, work = ::loads)
        assertEquals(PlaybackWaitNotice.Loading, controller.state.value.waitNotice)
        waits(controller, input, 1, from = 12, work = ::decodes)
        assertEquals(PlaybackWaitNotice.Device, controller.state.value.waitNotice)
    }

    @Test fun aLiveChannelKeepsItsOwnRule() {
        for ((work, operation) in listOf(::decodes to "stall_no_movement", ::hangs to "stall_no_answer", ::loads to "stall_slow_data"))
            waiting(live = true) { controller, input, server ->
                waits(controller, input, 29, work = work)
                assertTrue(server.failures.isEmpty(), operation)
                waits(controller, input, 2, from = 29, work = work)
                val state = controller.state.value
                assertTrue(state.liveReconnecting, "$operation: 30 s without a picture ended the wait")
                assertNull(state.waitNotice, operation)
                assertEquals(operation, server.failure("operation"))
            }
    }

    @Test fun aPlayerThatNoLongerAnswersIsTheDevicesFault() = waiting { controller, input, server ->
        waits(controller, input, 12, work = ::hangs)
        assertEquals(PlaybackWaitNotice.Device, controller.state.value.waitNotice)
        waits(controller, input, 17, from = 12, work = ::hangs)
        assertNull(controller.state.value.playbackFailure)
        waits(controller, input, 2, from = 29, work = ::hangs)
        val state = controller.state.value
        assertEquals(PlaybackFailure.DeviceStalled, state.playbackFailure)
        assertTrue(state.failedOpens.isEmpty(), "the source did nothing wrong")
        assertEquals("stall_no_answer", server.failure("operation"))
        assertEquals("fed=false;frames=0;loaded=false;silent=29000", server.failure("detail"))
    }

    @Test fun aPlayerThatAnswersAgainGetsAnotherWindow() = waiting { controller, input, server ->
        waits(controller, input, 20, work = ::hangs)
        waits(controller, input, 29, from = 20) { hangs(0) }
        assertNull(controller.state.value.playbackFailure, "it answered 29 s ago")
        waits(controller, input, 2, from = 49) { hangs(0) }
        assertEquals(stalled, controller.state.value.playbackFailure)
        assertEquals("stall_no_data", server.failure("operation"))
    }

    private val lateReports = listOf(PlayerFact.Stuck, PlayerFact.Failed, PlayerFact.Undecodable)

    @Test fun laterReportsOfTheSamePlayerLeaveTheFirstReason() {
        for (late in lateReports) waiting { controller, input, server ->
            waits(controller, input, 31, work = ::idles)
            controller.observePlaybackFor(input, late); runCurrent()
            val state = controller.state.value
            assertEquals(PlaybackFailure.DeviceStalled, state.playbackFailure, "$late")
            assertTrue(state.failedOpens.isEmpty(), "$late")
            assertEquals("stall_no_frames", server.failure("operation"), "$late")
            controller.tryPlaybackAgain(); runCurrent()
            assertNull(controller.state.value.playbackFailure, "$late")
            assertSame(input, controller.state.value.playback, "$late")
        }
    }

    @Test fun aPlayerThatGivesUpByItselfIsTheDevice() = waiting { controller, input, server ->
        controller.observePlaybackFor(input, PlayerFact.Status("Playing"))
        input.failureDetail = PlaybackErrorDetail("ERROR_CODE_TIMEOUT", detail = "cause=StuckPlayerException")
        repeat(2) { attempt ->
            controller.observePlaybackFor(input, PlayerFact.Stuck); runCurrent()
            val state = controller.state.value
            assertEquals(PlaybackFailure.DeviceStalled, state.playbackFailure, "$attempt")
            assertTrue(state.failedOpens.isEmpty(), "$attempt")
            controller.tryPlaybackAgain(); runCurrent()
            assertNull(controller.state.value.playbackFailure, "$attempt")
        }
        assertEquals(1, server.opens.size)
        assertEquals(List(2) { "stall_player_gave_up" }, server.failures.map { it.getValue("operation").jsonPrimitive.content })
        assertEquals(List(2) { "ERROR_CODE_TIMEOUT;cause=StuckPlayerException" }, server.failures.map { it.getValue("detail").jsonPrimitive.content })
    }

    @Test fun tryAgainRestartsTheSameStreamAtTheWantedPlace() = waiting { controller, input, server ->
        controller.observePlaybackFor(input, PlayerFact.Progress(900_000, 1_400_000))
        waits(controller, input, 31, work = ::idles)
        assertEquals(PlaybackFailure.DeviceStalled, controller.state.value.playbackFailure)
        controller.tryPlaybackAgain(); runCurrent()
        val state = controller.state.value
        assertNull(state.playbackFailure)
        assertFalse(state.paused)
        assertSame(input, state.playback)
        assertEquals(900_000, input.positionMillis)
        assertEquals(1, server.opens.size, "the source was never the problem")
        controller.observePlaybackFor(input, PlayerFact.Status("Opening"))
        waits(controller, input, 31, work = ::idles)
        assertEquals(PlaybackFailure.DeviceStalled, controller.state.value.playbackFailure, "the second try is watched too")
    }

    @Test fun aBrowserHoldsEnoughFromFiveSecondsAhead() {
        val ranges = listOf(BufferedRange(0, 20_000), BufferedRange(60_000, 66_000))
        assertEquals(PlayerFact.Working(26_000, null, fed = true), bufferedWork(ranges, 60_500))
        assertEquals(PlayerFact.Working(26_000, null, fed = false), bufferedWork(ranges, 62_000))
        assertEquals(PlayerFact.Working(26_000, null, fed = false), bufferedWork(ranges, 30_000))
    }
}
