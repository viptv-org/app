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
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class FailurePageStaysTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val title = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "metadata", title = "Movie", badges = emptyList())
    private val source = SourceCandidate("first", "addon:1", "First")
    private val other = SourceCandidate("second", "addon:2", "Second")
    private val facts = buildJsonObject { put("platform", "android"); put("can_play_direct", true) }
    private val place = 754_000L
    private val longAfter = 10 * 60_000L

    private class Refusal(val status: HttpStatusCode, val code: String) {
        override fun toString() = "${status.value} $code"
    }

    private val gone = Refusal(HttpStatusCode.Gone, "playback_expired")
    private val ended = listOf(gone, Refusal(HttpStatusCode.NotFound, "playback_not_found"), Refusal(HttpStatusCode.Forbidden, "forbidden"))
    private val unreachable = Refusal(HttpStatusCode.BadGateway, "unavailable")

    private inner class Viewer(private val test: TestScope, noticeMillis: Long) {
        val opens = EngineRequests<JsonObject>()
        val saved = EngineRequests<Long>()
        val renewed = EngineRequests<String>()
        var session: Refusal? = null
        var refusedSource: String? = null
        private val client = HttpClient(MockEngine) {
            engine {
                dispatcher = StandardTestDispatcher(test.testScheduler)
                addHandler { request ->
                    val path = request.url.encodedPath
                    val body = (request.body as? TextContent)?.text?.let { Json.parseToJsonElement(it).jsonObject }
                    fun json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
                        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
                    when {
                        path == "/api/playback" && request.method == HttpMethod.Post -> {
                            opens += requireNotNull(body)
                            val count = opens.toList().size
                            if (body.getValue("stream_id").jsonPrimitive.content == refusedSource)
                                json("""{"error_code":"delivery_unsupported","error":"This source can't be played."}""", HttpStatusCode.NotAcceptable)
                            else json("""{"id":"lease-$count","status":"ready","renew_after_seconds":20,
                                "delivery":{"kind":"direct","url":"https://media.example/movie-$count.mp4","position":${body["position"]}}}""")
                        }
                        path.endsWith("/heartbeat") -> {
                            val lease = path.removePrefix("/api/playback/").removeSuffix("/heartbeat")
                            val refusal = session.takeIf { lease == "lease-1" }
                            if (refusal == null) renewed += lease
                            if (refusal == null) json("{}") else json("""{"error":"${refusal.code}"}""", refusal.status)
                        }
                        path.endsWith("/progress") -> {
                            saved += Json.decodeFromJsonElement<PlaybackRecord>(requireNotNull(body).getValue("record")).position_millis
                            json("{}")
                        }
                        path.startsWith("/api/playback/") && request.method == HttpMethod.Delete -> json("{}")
                        else -> json("{}", HttpStatusCode.NotFound)
                    }
                }
            }
            configureTransport()
        }
        val app = ApplicationController(test.backgroundScope, store, bestMatchNoticeMillis = noticeMillis).apply {
            connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
            leaseOpener = PlaybackLeaseOpener { remote, candidate, profile, forceGateway, position, stage ->
                remote.openPlayback(candidate, profile, facts, forceGateway, position, torrents = null, stage = stage)
            }
            mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile", sources = listOf(source, other),
                sourceTitle = title, preferences = PreferencesSnapshot())
        }
        val state get() = app.state.value
        val opened get() = opens.toList().map { it.getValue("stream_id").jsonPrimitive.content }
        val lastPlace get() = opens.toList().last().getValue("position").jsonPrimitive.doubleOrNull

        fun does(action: ApplicationController.() -> Unit) { app.action(); test.runCurrent() }
        fun tells(vararg facts: PlayerFact) {
            val input = assertNotNull(state.playback)
            does { facts.forEach { observePlaybackFor(input, it) } }
        }
        fun watches(paused: Boolean = false) {
            does { playSource(source) }
            tells(PlayerFact.Status("Playing"), PlayerFact.Presentation(PresentationProof.AndroidWindowGpuCompleted), PlayerFact.Progress(place, 1_400_000))
            if (paused) does { setPlaybackPaused(true) }
        }
        fun waits(millis: Long = longAfter) { test.advanceTimeBy(millis); test.runCurrent() }
    }

    private fun viewer(noticeMillis: Long = 2_000, story: Viewer.() -> Unit) = runTest {
        val viewer = Viewer(this, noticeMillis)
        viewer.story()
        viewer.does { closePlayer() }
    }

    private class Case(val refusal: Refusal, val fact: PlayerFact, val failure: PlaybackFailure, val paused: Boolean) {
        override fun toString() = "$refusal, $failure, paused $paused"
    }

    private fun cases(refusals: List<Refusal>) = refusals.flatMap { refusal ->
        listOf(PlayerFact.Failed to PlaybackFailure.Failed, PlayerFact.Undecodable to PlaybackFailure.Undecodable,
            PlayerFact.Stuck to PlaybackFailure.DeviceStalled).flatMap { (fact, failure) ->
            listOf(false, true).map { Case(refusal, fact, failure, it) }
        }
    }

    @Test fun nothingOpensBehindTheFailurePage() = cases(ended + unreachable).forEach { case ->
        viewer {
            watches(case.paused)
            tells(case.fact)
            session = case.refusal
            waits()
            assertEquals(listOf("first"), opened, "$case")
            assertEquals(case.failure, state.playbackFailure, "$case")
            assertEquals(Screen.Player, state.screen, "$case")
            assertNull(state.error, "$case")
        }
    }

    @Test fun aSessionThatEndedBeforeThePageIsNotReplacedEither() = viewer {
        watches()
        session = gone
        tells(PlayerFact.Failed)
        waits()
        assertEquals(listOf("first"), opened)
        assertEquals(PlaybackFailure.Failed, state.playbackFailure)
    }

    @Test fun tryAgainStartsAtTheKeptPlaceLongAfterTheSessionEnded() = ended.forEach { refusal ->
        listOf(false, true).forEach { paused ->
            viewer {
                watches(paused)
                tells(PlayerFact.Stuck)
                session = refusal
                waits()
                does { tryPlaybackAgain() }
                val case = "$refusal, paused $paused"
                assertEquals(listOf("first", "first"), opened, case)
                assertEquals(place / 1000.0, lastPlace, case)
                assertEquals("lease-2", state.playback?.id, case)
                assertNull(state.playbackFailure, case)
                assertEquals(paused, state.paused, case)
            }
        }
    }

    @Test fun tryAgainKeepsASessionThatIsStillThere() = viewer {
        watches()
        val input = state.playback
        tells(PlayerFact.Stuck)
        session = unreachable
        waits()
        session = null
        waits(60_000)
        assertEquals("lease-1", renewed.toList().lastOrNull())
        does { tryPlaybackAgain() }
        waits(60_000)
        assertSame(input, state.playback)
        assertEquals(place, input?.positionMillis)
        assertEquals(listOf("first"), opened)
        assertNull(state.playbackFailure)
        assertFalse(state.paused)
    }

    @Test fun aSessionThatEndsAfterTryAgainIsReplaced() = viewer {
        watches()
        tells(PlayerFact.Stuck)
        waits(1_000)
        session = gone
        does { tryPlaybackAgain() }
        assertEquals(listOf("first", "first"), opened)
        assertEquals(place / 1000.0, lastPlace)
        assertNull(state.playbackFailure)
    }

    @Test fun anotherSourceStartsAtTheKeptPlaceLongAfterTheSessionEnded() {
        val picks: List<Viewer.() -> Unit> = listOf(
            { does { retrySource(other) } },
            { does { updateState { it.copy(playerSources = true) }; pickPlayerSource(other) } },
        )
        picks.forEachIndexed { index, pick ->
            viewer {
                watches()
                tells(PlayerFact.Failed)
                session = gone
                waits()
                pick()
                waits()
                assertEquals(listOf("first", "second"), opened, "pick $index")
                assertEquals(place, saved.toList().last(), "pick $index")
                val request = opens.toList().last()
                assertTrue(request.getValue("resume").jsonPrimitive.boolean || lastPlace == place / 1000.0, "pick $index: $request")
                assertNull(state.playbackFailure, "pick $index")
                assertFalse(state.paused, "pick $index")
            }
        }
    }

    @Test fun theNextSourceOfAnAutomaticStartIsTheOnlyOneThatOpens() = viewer(noticeMillis = 60_000) {
        val rows = listOf(source, other)
        does { startBestMatch(RankedSources(rows, interimSourceGroups(rows)), source) }
        session = gone
        tells(PlayerFact.Failed)
        waits(59_000)
        assertNotNull(state.fallbackNotice)
        assertEquals(listOf("first"), opened)
        waits(2_000)
        assertEquals(listOf("first", "second"), opened)
        assertEquals("second", state.playingSource?.id)
        assertNull(state.playbackFailure)
    }

    @Test fun aFailedOpenStaysUntilTheViewerChooses() = viewer {
        watches()
        session = gone
        refusedSource = "second"
        does { retrySource(other) }
        assertEquals(PlaybackFailure.Failed, state.playbackFailure)
        waits()
        assertEquals(listOf("first", "second"), opened)
        assertEquals(PlaybackFailure.Failed, state.playbackFailure)
        does { retrySource(source) }
        assertEquals(listOf("first", "second", "first"), opened)
        assertNull(state.playbackFailure)
    }

    @Test fun aLiveChannelKeepsItsOwnRule() = viewer {
        watches()
        val live = PlaybackInput("lease-1", "https://media.example/live.m3u8", profileId = "profile", live = true)
        does {
            playbackRenewal?.cancel()
            updateState { it.copy(playback = live) }
            keepPlaybackLease(requireNotNull(remotePlayback), source, forceGateway = false, live)
            declarePlaybackFailure(PlaybackFailureOrigin.Renderer, live)
            updateState { it.copy(playbackFailure = PlaybackFailure.Failed) }
        }
        session = gone
        waits(21_000)
        assertEquals(listOf("first", "first"), opened)
    }
}
