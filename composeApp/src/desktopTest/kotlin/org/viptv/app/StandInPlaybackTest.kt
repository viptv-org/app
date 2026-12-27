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
class StandInPlaybackTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val facts = buildJsonObject { put("platform", "android"); put("can_play_direct", true) }
    private val show = Card(MediaIdentity("show", "series", emptyList()), provider_id = "addon:1", title = "Show", badges = emptyList())
    private fun episode(number: Long, minutes: Long? = 24) = show.copy(
        identity = MediaIdentity("show:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        parent_identity = show.identity, title = "Episode $number", metadata = minutes?.let { CardMetadata(runtime_minutes = it) })
    private fun source(id: String, cached: Boolean? = null) = SourceCandidate(id, "addon:$id", "Source $id", delivery = "direct", debrid_cached = cached)

    private val clip = source("clip")
    private val real = source("real")
    private val clipMillis = 30_000L
    private val episodeMillis = 1_420_440L
    private val savedMillis = 467_000L
    private val frame = PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted)

    private data class Open(val source: String, val position: Double, val resume: Boolean)

    private class Server(var savedMillis: Long) {
        val opens = mutableListOf<Open>()
        val writes = mutableListOf<JsonObject>()
        val events = mutableListOf<JsonObject>()
        val opened get() = opens.map { it.source }
    }

    private class Harness(val controller: ApplicationController, val server: Server, private val scope: TestScope) {
        val state get() = controller.state.value
        val playing get() = assertNotNull(state.playback)
        fun settle() = scope.runCurrent()
        fun observe(vararg facts: PlayerFact) {
            val input = playing
            facts.forEach { controller.observePlaybackFor(input, it) }
            settle()
        }
        fun automatic(rows: List<SourceCandidate>) {
            controller.startBestMatch(RankedSources(rows, interimSourceGroups(rows)), rows.first())
            settle()
        }
        fun nextSource() { scope.advanceTimeBy(1_000); settle() }
        fun assertUntouched() {
            assertEquals(emptyList(), server.writes, "nothing is saved")
            assertEquals(emptyList(), server.events, "no tracker hears about it")
            assertFalse(state.playbackEnded)
            assertFalse(controller.completionSeen)
            assertTrue(state.detail!!.episodes.all { it.badges.isEmpty() && it.progress == null }, "no episode is marked")
            assertNull(controller.sourceMemory.entry("profile", state.sourceTitle!!), "the source is not remembered")
            assertNull(controller.sourceMemory.affinity("profile"), "nor its add-on")
        }
    }

    private fun scenario(savedMillis: Long = this.savedMillis, title: Card = episode(11), season: List<Card> = (1L..12L).map { episode(it) },
        rows: List<SourceCandidate> = listOf(clip, real), check: Harness.() -> Unit) = runTest {
        val server = Server(savedMillis)
        val client = HttpClient(MockEngine) {
            engine {
                dispatcher = StandardTestDispatcher(testScheduler)
                addHandler { request ->
                    val path = request.url.encodedPath
                    fun json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
                        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
                    fun body() = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    when {
                        path == "/api/playback" && request.method == HttpMethod.Post -> {
                            val start = body()
                            val open = Open(start.getValue("stream_id").jsonPrimitive.content, start.getValue("position").jsonPrimitive.double,
                                start.getValue("resume").jsonPrimitive.boolean)
                            server.opens += open
                            val position = if (open.resume) server.savedMillis / 1000.0 else open.position
                            json("""{"id":"lease-${server.opens.size}","status":"ready","renew_after_seconds":20,
                                "delivery":{"kind":"direct","url":"https://media.example/${open.source}.mp4","position":$position}}""")
                        }
                        path.startsWith("/api/playback/") -> json("{}")
                        path.endsWith("/playback-events") -> { server.events += body(); json("""{"state":"ignored"}""") }
                        path.endsWith("/progress") -> {
                            val write = body()
                            server.writes += write
                            server.savedMillis = write.getValue("record").jsonObject.getValue("position_millis").jsonPrimitive.long
                            json("{}")
                        }
                        else -> json("{}", HttpStatusCode.NotFound)
                    }
                }
            }
            configureTransport()
        }
        val controller = ApplicationController(backgroundScope, store, bestMatchNoticeMillis = 20)
        controller.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        controller.sourceMemory = SourceMemoryBook()
        controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
            connection.openPlayback(candidate, profile, facts, forceGateway, position, torrents = null, stage = stage)
        }
        controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile", sources = rows, sourceTitle = title,
            detail = DetailSnapshot(show, episodes = season), preferences = PreferencesSnapshot())
        Harness(controller, server, this).check()
    }

    @Test fun anAutomaticResumeMovesToTheNextSourceAtTheSavedPosition() = scenario {
        automatic(listOf(clip, real))
        assertEquals(savedMillis, playing.positionMillis)
        observe(PlayerFact.Progress(clipMillis, clipMillis))
        assertEquals("This source isn’t ready yet. Trying the next best source…", state.fallbackNotice?.message)
        observe(PlayerFact.Status("Ended"))
        assertUntouched()
        nextSource()
        assertEquals(listOf("clip", "real"), server.opened)
        assertEquals("real", state.playingSource?.id)
        assertEquals(savedMillis, playing.positionMillis, "the person continues where they were")
        assertUntouched()
        observe(PlayerFact.Progress(savedMillis, episodeMillis), frame, PlayerFact.Status("Playing"))
        assertNull(state.playbackFailure)
        assertEquals("addon:real", controller.sourceMemory.affinity("profile"))
    }

    @Test fun anAutomaticStartFromTheBeginningIsRefusedOnTheListedRuntime() = scenario(savedMillis = 0) {
        automatic(listOf(clip, real))
        observe(PlayerFact.Progress(0, clipMillis), frame, PlayerFact.Status("Playing"), PlayerFact.Progress(20_000, clipMillis))
        assertNotNull(state.fallbackNotice)
        assertUntouched()
        nextSource()
        assertEquals("real", state.playingSource?.id)
        assertEquals(0L, playing.positionMillis)
    }

    @Test fun aClipWhoseFirstFrameCameBeforeItsLengthStillMovesOn() = scenario {
        automatic(listOf(clip, real))
        observe(PlayerFact.Progress(0, null), frame, PlayerFact.Status("Playing"), PlayerFact.Progress(clipMillis, clipMillis))
        assertNotNull(state.fallbackNotice, "a presented clip is not a started title")
        nextSource()
        assertEquals("real", state.playingSource?.id)
        assertEquals(emptyList(), server.writes)
    }

    @Test fun aPickedClipShowsThatTheSourceIsNotReadyInTheSameFrame() = scenario {
        controller.playSource(clip); settle()
        val input = playing
        controller.observePlaybackFor(input, PlayerFact.Progress(clipMillis, clipMillis))
        assertEquals(PlaybackFailure.NotReady, state.playbackFailure, "before any coroutine runs")
        assertEquals("Source clip is still preparing this video. Try again in a few minutes, or choose another source to continue from 7:47.",
            state.standInDescription())
        assertTrue(state.paused)
        assertNull(state.fallbackNotice, "a picked source never moves on by itself")
        observe(frame, PlayerFact.Status("Playing"), PlayerFact.Progress(clipMillis, clipMillis), PlayerFact.Status("Ended"))
        assertEquals(PlaybackFailure.NotReady, state.playbackFailure, "the clip can no longer clear its own refusal")
        nextSource()
        assertEquals(listOf("clip"), server.opened)
        assertUntouched()
        controller.closePlayer(); settle()
        assertEquals(emptyList(), server.writes, "leaving saves nothing either")
        assertEquals(emptyList(), server.events)
    }

    @Test fun tryAgainOpensTheSameSourceAtTheSavedPositionAsThePersonsChoice() = scenario {
        controller.playSource(clip); settle()
        observe(PlayerFact.Progress(clipMillis, clipMillis))
        controller.retryStandIn()
        assertNull(state.playbackFailure, "the press answers in the same frame")
        settle()
        assertEquals(listOf(Open("clip", 0.0, true), Open("clip", 0.0, true)), server.opens)
        assertEquals(savedMillis, playing.positionMillis)
        observe(PlayerFact.Progress(savedMillis, episodeMillis), frame, PlayerFact.Status("Playing"))
        assertNull(state.playbackFailure, "by now it is ready")
        assertEquals("addon:clip", controller.sourceMemory.entry("profile", state.sourceTitle!!)?.provider_id)
    }

    @Test fun chooseAnotherSourceContinuesAtTheSavedPosition() = scenario {
        controller.playSource(clip); settle()
        observe(PlayerFact.Progress(clipMillis, clipMillis))
        controller.chooseAnotherSource()
        controller.pickPlayerSource(real); settle()
        assertEquals(Open("real", 0.0, true), server.opens.last())
        assertEquals(savedMillis, playing.positionMillis)
        assertUntouched()
    }

    @Test fun startOverStaysAtTheBeginningThroughTryAgainAndAnotherSource() = scenario {
        controller.updateState { it.copy(sourcesStartOver = true) }
        controller.playSource(clip); settle()
        observe(PlayerFact.Progress(0, clipMillis))
        assertEquals(PlaybackFailure.NotReady, state.playbackFailure)
        controller.retryStandIn(); settle()
        observe(PlayerFact.Progress(0, clipMillis))
        controller.chooseAnotherSource()
        controller.pickPlayerSource(real); settle()
        assertEquals(listOf(Open("clip", 0.0, false), Open("clip", 0.0, false), Open("real", 0.0, false)), server.opens)
        assertUntouched()
    }

    @Test fun aSkipInsideTheClipIsNoPlaceInTheFilm() {
        for (startOver in listOf(false, true)) scenario {
            fun skipsInsideTheClip() {
                observe(PlayerFact.Progress(0, null), frame, PlayerFact.Status("Playing"))
                playing.place.sought(10_000, chosen = true)
                observe(PlayerFact.Progress(10_000, clipMillis))
                assertEquals(PlaybackFailure.NotReady, state.playbackFailure)
            }
            controller.updateState { it.copy(sourcesStartOver = startOver) }
            controller.playSource(clip); settle()
            skipsInsideTheClip()
            controller.retryStandIn(); settle()
            assertEquals(Open("clip", 0.0, resume = !startOver), server.opens.last(), "Try again")
            assertEquals(if (startOver) 0 else savedMillis, playing.positionMillis)
            skipsInsideTheClip()
            controller.chooseAnotherSource()
            controller.pickPlayerSource(real); settle()
            assertEquals(Open("real", 0.0, resume = !startOver), server.opens.last(), "another source")
            assertEquals(if (startOver) 0 else savedMillis, playing.positionMillis)
        }
    }

    @Test fun switchingToAClipWhileWatchingKeepsThePositionReached() = scenario {
        controller.playSource(real); settle()
        observe(PlayerFact.Progress(savedMillis, episodeMillis), frame, PlayerFact.Status("Playing"), PlayerFact.Progress(750_000, episodeMillis))
        controller.chooseAnotherSource()
        controller.pickPlayerSource(clip); settle()
        assertEquals(Open("clip", 750.0, false), server.opens.last())
        observe(PlayerFact.Progress(clipMillis, clipMillis), PlayerFact.Status("Ended"))
        assertEquals(PlaybackFailure.NotReady, state.playbackFailure)
        assertTrue(state.standInDescription()!!.endsWith("to continue from 12:30."), state.standInDescription())
        controller.chooseAnotherSource()
        controller.pickPlayerSource(real); settle()
        assertEquals(Open("real", 750.0, false), server.opens.last())
        assertEquals(listOf(750_000L), server.writes.map { it.getValue("record").jsonObject.getValue("position_millis").jsonPrimitive.long })
        assertTrue(server.events.none { it.getValue("duration_millis").jsonPrimitive.long == clipMillis })
    }

    @Test fun aRuntimeThatArrivesLateStillStopsTheEndFromCounting() = scenario(savedMillis = 0, title = episode(11, minutes = null), season = emptyList()) {
        controller.playSource(clip); settle()
        observe(PlayerFact.Progress(0, clipMillis), frame, PlayerFact.Status("Playing"), PlayerFact.Progress(clipMillis, clipMillis))
        assertNull(state.playbackFailure, "nothing is known about the title yet")
        controller.updateState { it.copy(detail = DetailSnapshot(show, episodes = (1L..12L).map { number -> episode(number) })) }
        observe(PlayerFact.Status("Ended"))
        assertEquals(PlaybackFailure.NotReady, state.playbackFailure)
        assertFalse(state.playbackEnded)
        assertEquals(emptyList(), server.writes)
    }

    @Test fun threeClipsInARowReturnToTheSourcesWithNothingSaved() {
        val rows = listOf(clip, source("clip2"), source("clip3"), real)
        scenario(rows = rows) {
            automatic(rows)
            repeat(3) { observe(PlayerFact.Progress(clipMillis, clipMillis)); nextSource() }
            assertEquals(listOf("clip", "clip2", "clip3"), server.opened)
            assertEquals(Screen.Sources, state.screen)
            assertUntouched()
        }
    }

    @Test fun aRealThreeMinuteEpisodePlaysFinishesAndIsSaved() {
        for (minutes in listOf(3L, null)) scenario(savedMillis = 0, title = episode(5, minutes), season = (1L..12L).map { episode(it, if (it == 5L) minutes else 24) }) {
            automatic(listOf(clip, real))
            observe(PlayerFact.Progress(0, 180_000), frame, PlayerFact.Status("Playing"), PlayerFact.Progress(180_000, 180_000), PlayerFact.Status("Ended"))
            assertNull(state.playbackFailure, "listed as $minutes minutes")
            assertNull(state.fallbackNotice)
            assertTrue(state.playbackEnded)
            assertEquals(listOf(true), server.writes.map { it.getValue("ended").jsonPrimitive.boolean })
            assertEquals(listOf("clip"), server.opened)
        }
    }

    @Test fun aLengthThatIsNotTheTitlesOwnIsNeverJudged() = scenario {
        fun refusal(input: PlaybackInput): Boolean {
            controller.updateState { it.copy(playback = input, playingSource = clip, playbackFailure = null) }
            controller.observePlaybackFor(input, PlayerFact.Progress(clipMillis, clipMillis))
            return state.playbackFailure == PlaybackFailure.NotReady
        }
        val playlist = "https://media.example/title.m3u8"
        assertFalse(refusal(PlaybackInput("live", "https://media.example/live.ts", positionMillis = savedMillis, live = true)), "a live window")
        assertFalse(refusal(PlaybackInput("torrent", "http://127.0.0.1/title.mkv", positionMillis = savedMillis, localTorrent = true)), "a torrent on this device")
        assertFalse(refusal(PlaybackInput("growing", playlist, positionMillis = savedMillis)), "a playlist that still grows")
        assertTrue(refusal(PlaybackInput("whole", playlist, positionMillis = savedMillis, durationMillis = clipMillis)), "a playlist whose length the server knows")
        assertTrue(refusal(PlaybackInput("file", "https://media.example/title.mp4", positionMillis = savedMillis)), "a plain file")
    }

    @Test fun aSourceMarkedNotCachedIsNeverStartedAutomatically() {
        val uncached = source("uncached", cached = false)
        assertEquals(listOf("real"), interimSourceGroups(listOf(real, uncached)).bestMatches)
        assertNull(RankedSources(listOf(uncached), interimSourceGroups(listOf(uncached))).autoplayTarget())
        val rows = listOf(clip, uncached, real)
        scenario(rows = rows) {
            automatic(rows)
            observe(PlayerFact.Progress(clipMillis, clipMillis))
            nextSource()
            assertEquals(listOf("clip", "real"), server.opened)
        }
    }

    @Test fun aTwoMinuteClipIsRefusedWhenItsSourceIsMarkedNotCached() {
        val uncached = source("uncached", cached = false)
        scenario(savedMillis = 0, rows = listOf(uncached, real)) {
            controller.playSource(uncached); settle()
            observe(PlayerFact.Progress(0, 120_000))
            assertEquals(PlaybackFailure.NotReady, state.playbackFailure)
        }
    }
}
