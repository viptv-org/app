package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Rule
import org.viptv.app.components.ListRemoval
import org.viptv.app.components.WATCHED_BADGE
import org.viptv.app.components.isCaughtUp
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.connection.epochMillis
import org.viptv.app.connection.openPlayback
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadSettings
import org.viptv.app.downloads.DownloadSink
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.OfflineProgress
import org.viptv.app.downloads.downloadId
import org.viptv.app.features.details.DetailsScreen
import org.viptv.app.features.details.RESTART_LABEL
import org.viptv.app.features.details.detailExtras
import org.viptv.app.features.details.detailItem
import org.viptv.app.features.details.detailResume
import org.viptv.app.features.details.heroEpisode
import org.viptv.app.features.details.heroPlayLabel
import org.viptv.app.features.details.watchedEpisode
import org.viptv.app.features.downloads.SeriesDownloadPlan
import org.viptv.app.features.downloads.downloadStateLine
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.features.home.resumesPreviousEpisode
import org.viptv.app.player.PlayerFact
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.CardWatchState
import org.viptv.app.state.PlaybackLeaseOpener
import org.viptv.app.state.PlaybackProgressState
import org.viptv.app.state.Screen
import org.viptv.app.state.TitleContinuation
import org.viptv.app.state.closePlayer
import org.viptv.app.state.isFinished
import org.viptv.app.state.isResuming
import org.viptv.app.state.observePlayback
import org.viptv.app.state.playDownload
import org.viptv.app.state.playSource
import org.viptv.app.state.playbackProgressState
import org.viptv.app.state.resolveTitleContinuation
import org.viptv.app.state.sourceTarget
import org.viptv.app.state.watchState
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.ExternalId
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.PlaybackRecord
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class PlaybackResumeUnificationTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class MemoryStore : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private class MemoryFiles : DownloadFiles {
        private val stored = mutableMapOf<String, ByteArray>()
        private var book: String? = null
        override fun size(name: String) = stored[name]?.size?.toLong() ?: 0L
        override fun open(name: String, append: Boolean) = object : DownloadSink {
            override fun write(bytes: ByteArray, count: Int) = Unit
            override fun close() = Unit
        }
        override fun write(name: String, bytes: ByteArray) { stored[name] = bytes }
        override fun read(name: String): ByteArray? = stored[name]
        override fun delete(name: String) { stored.remove(name) }
        override fun path(name: String) = "/memory/$name"
        override fun freeBytes() = 100L * FakeDownloads.GIB
        override fun readBook() = book
        override fun writeBook(text: String) { book = text }
    }

    private val showId = "tt11280740"
    private val series = Card(
        MediaIdentity(showId, "series", listOf(ExternalId("imdb", showId))),
        provider_id = "addon:1",
        title = "Severance",
        badges = emptyList(),
    )

    private fun episode(
        season: Long,
        number: Long,
        progress: Double? = null,
        badges: List<String> = emptyList(),
        releasedAtMillis: Long? = null,
    ) = Card(
        MediaIdentity("$showId:$season:$number", "series", emptyList(), EpisodeCoordinates("aired", season, number)),
        provider_id = "addon:1",
        title = "Episode $season-$number",
        badges = badges,
        progress = progress,
        parent_identity = series.identity,
        released_at_millis = releasedAtMillis,
        metadata = CardMetadata(runtime_minutes = 3),
    )

    private val movie = Card(
        MediaIdentity("tt0133093", "movie", listOf(ExternalId("imdb", "tt0133093"))),
        provider_id = "addon:1",
        title = "Example Film",
        badges = emptyList(),
        metadata = CardMetadata(runtime_minutes = 3),
    )

    private data class RecordedWrite(val positionMillis: Long, val durationMillis: Long, val ended: Boolean)

    private fun runControllerScenario(
        networkInitial: DownloadNetwork = DownloadNetwork.Unmetered,
        downloadRecord: DownloadRecord? = null,
        pending: List<OfflineProgress> = emptyList(),
        block: suspend (
            controller: ApplicationController,
            engine: DownloadEngine,
            writes: EngineRequests<RecordedWrite>,
            network: MutableStateFlow<DownloadNetwork>,
            serverPosition: MutableStateFlow<Long?>,
            serverEnded: MutableStateFlow<Boolean>,
        ) -> Unit,
    ) = runBlocking {
        val owner = SupervisorJob()
        val scope = CoroutineScope(owner + Dispatchers.Default)
        val network = MutableStateFlow(networkInitial)
        val writes = EngineRequests<RecordedWrite>()
        val serverPosition = MutableStateFlow<Long?>(null)
        val serverEnded = MutableStateFlow(false)
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        val client = HttpClient(MockEngine { request ->
            val body = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
            when {
                request.method == HttpMethod.Put && request.url.encodedPath == "/api/profiles/12/progress" -> {
                    val payload = Json.parseToJsonElement(body).jsonObject
                    val record = Json.decodeFromJsonElement<PlaybackRecord>(payload.getValue("record"))
                    val ended = payload.getValue("ended").jsonPrimitive.boolean
                    writes += RecordedWrite(record.position_millis, record.duration_millis, ended)
                    val finished = ended || (record.duration_millis > 0 && record.position_millis * 100 >= record.duration_millis * 95)
                    serverEnded.value = finished
                    serverPosition.value = if (finished) 0L else record.position_millis
                    respond("""{"ok":true}""", HttpStatusCode.OK, json)
                }
                request.url.encodedPath == "/api/resume" -> {
                    val pos = serverPosition.value
                    val answer = when {
                        serverEnded.value -> """{"position_seconds":0.0,"reason":"not_resumable"}"""
                        pos != null && pos > 0 -> """{"position_seconds":${pos / 1000.0},"reason":"found"}"""
                        else -> """{"position_seconds":0.0,"reason":"no_record"}"""
                    }
                    respond(answer, HttpStatusCode.OK, json)
                }
                request.url.encodedPath == "/api/playback" && request.method == HttpMethod.Post -> {
                    val payload = Json.parseToJsonElement(body).jsonObject
                    val resume = payload["resume"]?.jsonPrimitive?.boolean == true
                    val posSeconds = if (resume && !serverEnded.value) (serverPosition.value ?: 0L) / 1000.0 else 0.0
                    respond(
                        """{"id":"pb-1","status":"ready","renew_after_seconds":30,"delivery":{"kind":"direct","url":"https://media.example/s1e1","position":$posSeconds,"duration":179.0}}""",
                        HttpStatusCode.OK,
                        json,
                    )
                }
                request.url.encodedPath == "/api/segments" || request.url.encodedPath.endsWith("/segments") ->
                    respond("""{"segments":[]}""", HttpStatusCode.OK, json)
                request.url.encodedPath.startsWith("/api/subtitles") ->
                    respond("""{"scope":{"account_id":"1","profile_id":"12","kind":"subtitles","revision":1},"candidates":[],"complete":true}""", HttpStatusCode.OK, json)
                request.url.encodedPath == "/api/bootstrap" -> respondError(HttpStatusCode.ServiceUnavailable)
                else -> respond("{}", HttpStatusCode.OK, json)
            }
        }) { configureTransport() }
        val files = MemoryFiles()
        if (downloadRecord != null) {
            files.write(downloadRecord.fileName, ByteArray(downloadRecord.bytesDone.toInt()))
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(downloadRecord), progress = pending)))
        }
        val engine = DownloadEngine(files, client, network, scope, clock = { FakeDownloads.NOW }, retryDelays = listOf(10, 10, 10), saveDelayMillis = 10)
        val remote = RemoteConnection("https://watch.example", MemoryStore(), client, browserMode = false)
        val controller = ApplicationController(scope, MemoryStore(), downloads = engine)
        controller.connection = remote
        controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
            connection.openPlayback(
                candidate,
                profile,
                buildJsonObject { put("platform", "desktop"); put("can_play_direct", true) },
                forceGateway,
                position,
                torrents = null,
                stage = stage,
            )
        }
        try {
            block(controller, engine, writes, network, serverPosition, serverEnded)
        } finally {
            remote.close()
            owner.cancel()
        }
    }

    private fun completedDownload(card: Card, positionMillis: Long = 0L, durationMillis: Long? = 179_000L, watchedAtMillis: Long? = null) =
        DownloadRecord(
            id = downloadId("12", card),
            profileId = "12",
            card = card,
            seriesTitle = series.title,
            state = DownloadState.Completed,
            bytesDone = 10,
            bytesTotal = 10,
            url = "https://cdn.test/1",
            addedAtMillis = 1,
            positionMillis = positionMillis,
            durationMillis = durationMillis,
            watchedAtMillis = watchedAtMillis,
        )

    private fun assertHeroInAllLayouts(
        detail: DetailSnapshot,
        continuing: List<Card>,
        expectedLabel: String,
        expectedPlayedIdentity: MediaIdentity,
        expectRestart: Boolean,
    ) = runBlocking {
        data class Layout(val name: String, val w: Int, val h: Int, val tablet: Boolean = false, val browser: Boolean = false, val tv: Boolean = false)
        val layouts = listOf(
            Layout("phone", 390, 844),
            Layout("tablet", 1280, 800, tablet = true),
            Layout("desktop", 1280, 800),
            Layout("browser", 1280, 900, browser = true),
            Layout("tv", 1920, 1080, tv = true),
        )
        for (layout in layouts) {
            val played = mutableListOf<Card>()
            val scene = ImageComposeScene(layout.w, layout.h, Density(1f)) {
                ViptvTheme(layout.tv) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        DetailsScreen(
                            detail = detail,
                            busy = false,
                            error = null,
                            back = {},
                            sources = { played += it },
                            television = layout.tv,
                            tablet = layout.tablet,
                            browser = layout.browser,
                            continuing = continuing,
                            playFromStart = {},
                        )
                    }
                }
            }
            try {
                var frame = 0L
                repeat(12) { scene.render(frame++ * 16_666_667L).close(); yield() }
                frame = scene.awaitRender(from = frame, what = "an idle hero") { !scene.hasInvalidations() }
                val nodes = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
                fun texts(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
                fun described(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                val button = assertNotNull(
                    nodes.firstOrNull { node -> node.config.contains(SemanticsActions.OnClick) && expectedLabel in texts(node) },
                    "${layout.name}: expected button \"$expectedLabel\" in ${nodes.flatMap { texts(it) + described(it) }}",
                )
                val hasRestart = nodes.any { node ->
                    node.config.contains(SemanticsActions.OnClick) && (RESTART_LABEL in texts(node) || RESTART_LABEL in described(node))
                }
                assertEquals(expectRestart, hasRestart, "${layout.name}: restart button presence")
                assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
                assertEquals(listOf(expectedPlayedIdentity), played.map { it.identity }, "${layout.name}: played target")
            } finally {
                scene.close()
            }
        }
    }

    @Test fun repro1334EpisodePausedAt2m30Of2m59AgreesAcrossAllFourSurfacesOnlineAndDownloaded() {
        val ep1 = episode(1, 1)
        val ep2 = episode(1, 2)
        val duration = 179_000L
        val position = 150_000L
        val expectedFraction = position.toDouble() / duration.toDouble()

        val decision = assertIs<PlaybackProgressState.Resume>(playbackProgressState(position, duration))
        assertEquals(position, decision.positionMillis)
        assertEquals(expectedFraction, decision.progress!!, 1e-6)

        runControllerScenario(downloadRecord = completedDownload(ep1, durationMillis = duration)) { controller, engine, writes, network, _, _ ->
            val id = downloadId("12", ep1)
            val cwRow = HomeRow(id = CONTINUE_ROW, title = "Continue Watching", provider_id = "library", state = RowState.READY, cards = listOf(ep1.copy(progress = 0.2)))
            val home = HomeSnapshot(Scope("server", "owner", "12", 1), revision = 1, rows = listOf(cwRow), complete = true)
            controller.mutable.value = ApplicationState(
                screen = Screen.Details,
                selectedProfile = "12",
                home = home,
                detail = DetailSnapshot(series, episodes = listOf(ep1, ep2)),
            )

            controller.playDownload(id)
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null } }
            controller.observePlayback(PlayerFact.Progress(position, duration))
            controller.closePlayer()
            controller.progressJob?.join()

            val write = writes.snapshot().single()
            assertFalse(write.ended, "2:30 of 2:59 (83.8%) stays in progress on leave")
            assertEquals(position, write.positionMillis)

            val downloadRecord = assertNotNull(engine.record(id))
            assertNull(downloadRecord.watchedAtMillis, "Downloads must not call 83.8% watched")
            assertEquals(position, downloadRecord.positionMillis)
            val downloadItem = engine.items.value.single { it.id == id }
            assertFalse(downloadStateLine(downloadItem, DownloadSettings(), FakeDownloads.NOW).startsWith("Watched"))

            val updatedDetail = assertNotNull(controller.state.value.detail)
            val updatedContinuing = controller.state.value.home!!.rows.single().cards
            assertEquals(CardWatchState.InProgress, updatedContinuing.single().watchState())
            assertTrue(updatedContinuing.single().isResuming())
            assertFalse(updatedContinuing.single().isCaughtUp())
            assertTrue(updatedContinuing.single().resumesPreviousEpisode(ListRemoval("Remove", continueWatching = true) {}))

            val hero = detailResume(updatedDetail, updatedContinuing).heroEpisode(updatedDetail)
            assertEquals(ep1.identity, hero?.identity)
            assertEquals("Resume S1 E1", heroPlayLabel(hero))
            assertHeroInAllLayouts(updatedDetail, updatedContinuing, "Resume S1 E1", ep1.identity, expectRestart = true)

            controller.playDownload(id)
            val onlineDownload = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null } }
            assertEquals(position, onlineDownload.playback!!.positionMillis)
            controller.closePlayer()
            controller.progressJob?.join()

            network.value = DownloadNetwork.None
            controller.playDownload(id)
            val offlineDownload = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null } }
            assertEquals(position, offlineDownload.playback!!.positionMillis)
            controller.closePlayer()
            controller.progressJob?.join()

            network.value = DownloadNetwork.Unmetered
            val source = SourceCandidate("stream-1", "addon:1", "Severance 1080p")
            controller.mutable.value = controller.state.value.copy(
                screen = Screen.Sources,
                sourceTitle = ep1,
                sources = listOf(source),
            )
            controller.playSource(source)
            val onlineStream = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null } }
            assertEquals(position, onlineStream.playback!!.positionMillis)
        }
    }

    @Test fun thresholdBoundaryAgreesJustBelowAndAtNinetyFivePercentAcrossAllSurfaces() {
        val ep1 = episode(1, 1)
        val ep2 = episode(1, 2)
        val duration = 179_000L
        val justBelow = 170_049L
        val atThreshold = 170_050L

        assertIs<PlaybackProgressState.Resume>(playbackProgressState(justBelow, duration))
        assertIs<PlaybackProgressState.Finished>(playbackProgressState(atThreshold, duration))

        runControllerScenario(downloadRecord = completedDownload(ep1, durationMillis = duration)) { controller, engine, writes, network, _, _ ->
            val id = downloadId("12", ep1)
            val cwRow = HomeRow(id = CONTINUE_ROW, title = "Continue Watching", provider_id = "library", state = RowState.READY, cards = listOf(ep1.copy(progress = 0.5)))
            val home = HomeSnapshot(Scope("server", "owner", "12", 1), revision = 1, rows = listOf(cwRow), complete = true)
            controller.mutable.value = ApplicationState(
                screen = Screen.Details,
                selectedProfile = "12",
                home = home,
                detail = DetailSnapshot(series, episodes = listOf(ep1, ep2)),
            )

            controller.playDownload(id)
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null } }
            controller.observePlayback(PlayerFact.Progress(atThreshold, duration))
            controller.closePlayer()
            controller.progressJob?.join()

            val write = writes.snapshot().single()
            assertTrue(write.ended, "exact 95% threshold marks episode watched")
            assertEquals(duration, write.positionMillis)

            val downloadItem = engine.items.value.single { it.id == id }
            assertNotNull(downloadItem.watchedAtMillis)
            assertTrue(downloadStateLine(downloadItem, DownloadSettings(), FakeDownloads.NOW + 3_600_000L).startsWith("Watched · deletes in"))

            val updatedDetail = assertNotNull(controller.state.value.detail)
            assertTrue(updatedDetail.episodes[0].watchedEpisode())
            assertNull(updatedDetail.episodes[0].progress)

            val updatedContinuing = controller.state.value.home!!.rows.single().cards
            assertEquals(ep2.identity, updatedContinuing.single().identity, "Continue Watching advances to S1 E2")
            assertFalse(updatedContinuing.single().isResuming())

            val hero = detailResume(updatedDetail, updatedContinuing).heroEpisode(updatedDetail)
            assertEquals(ep2.identity, hero?.identity)
            assertEquals("Play S1 E2", heroPlayLabel(hero))
            assertHeroInAllLayouts(updatedDetail, updatedContinuing, "Play S1 E2", ep2.identity, expectRestart = false)

            network.value = DownloadNetwork.None
            controller.playDownload(id)
            val replay = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null } }
            assertEquals(0L, replay.playback!!.positionMillis)
        }
    }

    @Test fun staleHighProgressCardsNeverShowResumeAndAdvanceToNextEpisode() {
        val ep1Finished = episode(1, 1, progress = 0.96)
        val ep2 = episode(1, 2)
        val detail = DetailSnapshot(series, episodes = listOf(ep1Finished, ep2))
        val staleContinuing = listOf(ep1Finished)

        assertTrue(ep1Finished.isFinished())
        assertFalse(ep1Finished.isResuming())
        assertTrue(ep1Finished.watchedEpisode())
        assertFalse(ep1Finished.resumesPreviousEpisode(ListRemoval("Remove", continueWatching = true) {}))

        val continuation = resolveTitleContinuation(detail, staleContinuing)
        val next = assertIs<TitleContinuation.NextEpisode>(continuation)
        assertEquals(ep2.identity, next.card.identity)
        assertEquals("Play S1 E2", heroPlayLabel(detailResume(detail, staleContinuing).heroEpisode(detail)))

        val downloadPlan = SeriesDownloadPlan(detail.episodes, emptyMap(), FakeDownloads.NOW)
        assertEquals(listOf(ep2.identity), downloadPlan.next(3).map { it.identity })

        runControllerScenario(
            networkInitial = DownloadNetwork.None,
            downloadRecord = completedDownload(episode(1, 1), positionMillis = 171_000L, durationMillis = 179_000L, watchedAtMillis = null),
            pending = listOf(OfflineProgress("12", episode(1, 1), positionMillis = 171_000L, durationMillis = 179_000L, ended = false, atMillis = 10)),
        ) { controller, _, _, _, _, _ ->
            controller.mutable.value = ApplicationState(screen = Screen.Downloads, selectedProfile = "12")
            controller.playDownload(downloadId("12", episode(1, 1)))
            val playing = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null } }
            assertEquals(0L, playing.playback!!.positionMillis)
        }
    }

    @Test fun moviesAndSeriesFinaleAtThresholdOfferPlayInsteadOfResume() {
        val finishedMovie = movie.copy(progress = 0.95)
        val movieDetail = DetailSnapshot(finishedMovie, episodes = emptyList())
        assertEquals(TitleContinuation.Finished, resolveTitleContinuation(movieDetail, listOf(finishedMovie)))
        val resolvedMovie = detailItem(movieDetail, listOf(finishedMovie))
        assertNull(resolvedMovie.progress)
        assertEquals("Play", heroPlayLabel(resolvedMovie))
        assertHeroInAllLayouts(movieDetail, listOf(finishedMovie), "Play", movie.identity, expectRestart = false)

        val watchedMovie = movie.copy(badges = listOf(WATCHED_BADGE), progress = null)
        val rewatching = movie.copy(progress = 0.4)
        val rewatchResolved = detailItem(DetailSnapshot(watchedMovie, episodes = emptyList()), listOf(rewatching))
        assertEquals(0.4, rewatchResolved.progress)
        assertEquals("Resume", heroPlayLabel(rewatchResolved))

        val now = epochMillis()
        val ep1Watched = episode(1, 1, badges = listOf(WATCHED_BADGE), releasedAtMillis = now - 86_400_000L)
        val ep2Upcoming = episode(1, 2, releasedAtMillis = now + 86_400_000L)
        val finaleDetail = DetailSnapshot(series, episodes = listOf(ep1Watched, ep2Upcoming))
        assertEquals(TitleContinuation.Finished, resolveTitleContinuation(finaleDetail, emptyList(), nowMillis = now))
        assertNull(detailResume(finaleDetail, emptyList(), nowMillis = now))
        assertHeroInAllLayouts(finaleDetail, emptyList(), "Play", series.identity, expectRestart = false)
    }

    @Test fun partlyWatchedSeriesWithoutContinueWatchingCardResolvesNextEpisodeAndResumeState() {
        val ep1Watched = episode(1, 1, badges = listOf(WATCHED_BADGE))
        val ep2Unwatched = episode(1, 2)
        val ep3Unwatched = episode(1, 3)
        val watchedFirstDetail = DetailSnapshot(series, episodes = listOf(ep1Watched, ep2Unwatched, ep3Unwatched))

        val hero = detailResume(watchedFirstDetail, emptyList()).heroEpisode(watchedFirstDetail)
        assertEquals(ep2Unwatched.identity, hero?.identity, "hero advances to S1 E2 without Continue Watching")
        assertEquals("Play S1 E2", heroPlayLabel(hero))
        assertEquals("Play S1 E2", detailExtras(watchedFirstDetail, emptyList()).resumeLabel)
        assertEquals(ep2Unwatched.identity, sourceTarget(series, watchedFirstDetail).identity)
        assertHeroInAllLayouts(watchedFirstDetail, emptyList(), "Play S1 E2", ep2Unwatched.identity, expectRestart = false)

        val s1Done = (1L..3L).map { episode(1, it, badges = listOf(WATCHED_BADGE)) }
        val s2e1 = episode(2, 1)
        val crossSeasonDetail = DetailSnapshot(series, episodes = s1Done + s2e1)
        val crossSeasonResume = detailResume(crossSeasonDetail, emptyList())
        assertEquals(2L, crossSeasonResume?.season)
        assertEquals(1L, crossSeasonResume?.episode)
        assertEquals("Play S2 E1", heroPlayLabel(crossSeasonResume.heroEpisode(crossSeasonDetail)))

        val ep2Partial = episode(1, 2, progress = 0.45)
        val partialDetail = DetailSnapshot(series, episodes = listOf(ep1Watched, ep2Partial, ep3Unwatched))
        val partialHero = detailResume(partialDetail, emptyList()).heroEpisode(partialDetail)
        assertEquals(ep2Partial.identity, partialHero?.identity)
        assertEquals("Resume S1 E2", heroPlayLabel(partialHero))

        val staleCw = listOf(episode(1, 1, progress = 0.916))
        val reconciled = detailResume(watchedFirstDetail, staleCw).heroEpisode(watchedFirstDetail)
        assertEquals(ep2Unwatched.identity, reconciled?.identity)
        assertEquals("Play S1 E2", heroPlayLabel(reconciled))
    }

    @Test fun rewatchingAWatchedDownloadClearsWatchedStateAndResumesOffline() {
        val ep1 = episode(1, 1)
        val duration = 179_000L
        runControllerScenario(
            networkInitial = DownloadNetwork.None,
            downloadRecord = completedDownload(ep1, positionMillis = duration, durationMillis = duration, watchedAtMillis = FakeDownloads.NOW - 10_000L),
        ) { controller, engine, _, _, _, _ ->
            val id = downloadId("12", ep1)
            controller.mutable.value = ApplicationState(screen = Screen.Downloads, selectedProfile = "12")
            controller.playDownload(id)
            val firstOpen = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null } }
            assertEquals(0L, firstOpen.playback!!.positionMillis)

            controller.observePlayback(PlayerFact.Progress(60_000L, duration))
            controller.closePlayer()
            controller.progressJob?.join()

            val record = assertNotNull(engine.record(id))
            assertNull(record.watchedAtMillis, "in-progress rewatch clears watched status")
            assertEquals(60_000L, record.positionMillis)

            controller.playDownload(id)
            val resumed = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null } }
            assertEquals(60_000L, resumed.playback!!.positionMillis)
        }
    }
}
