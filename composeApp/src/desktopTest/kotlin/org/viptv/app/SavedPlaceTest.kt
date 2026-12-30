package org.viptv.app

import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import java.io.IOException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.viptv.app.connection.DeviceCapability
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemotePlaybackLease
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.downloadId
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.features.player.TvPlayerScene
import org.viptv.app.features.player.TvPlayerState
import org.viptv.app.features.player.TvSkipKind
import org.viptv.app.features.player.TvSkipRange
import org.viptv.app.player.BrowserSourceEnd
import org.viptv.app.player.BufferedRange
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerCommand
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.believedMillis
import org.viptv.app.player.mediaProgress
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.NextSourcePreparer
import org.viptv.app.state.PlaybackLeaseOpener
import org.viptv.app.state.PreparedNextSource
import org.viptv.app.state.Screen
import org.viptv.app.state.Freshness
import org.viptv.app.state.closePlayer
import org.viptv.app.state.dismissPlayerNotice
import org.viptv.app.state.downloadTitle
import org.viptv.app.state.incompleteDescription
import org.viptv.app.state.observePlayback
import org.viptv.app.state.observePlaybackFor
import org.viptv.app.state.playDownload
import org.viptv.app.state.playEpisode
import org.viptv.app.state.playSource
import org.viptv.app.state.playTitle
import org.viptv.app.state.playTitleFromStart
import org.viptv.app.state.savePosition
import org.viptv.app.state.tryPlaybackAgain
import org.viptv.app.state.updateState
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.EpisodeSeason
import org.viptv.engine.wire.HomeBrowseAction
import org.viptv.engine.wire.HomeBrowseTarget
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class SavedPlaceTest {
    private class Store : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private enum class Answer(val body: String?, val status: HttpStatusCode = HttpStatusCode.OK) {
        Half("""{"position_seconds":720.0,"reason":"found"}"""),
        Older("""{"position_seconds":300.0,"reason":"found"}"""),
        NoRecord("""{"position_seconds":0.0,"reason":"no_record"}"""),
        KeyMismatch("""{"position_seconds":0.0,"reason":"key_mismatch"}"""),
        Failed("""{"error":"boom"}""", HttpStatusCode.InternalServerError),
        Limited("""{"error":"later"}""", HttpStatusCode.TooManyRequests),
        Silent(null),
        Written(null),
        Nothing("""{"position_seconds":0.0,"reason":"not_resumable"}"""),
        NothingSinceEarlier("""{"position_seconds":0.0,"reason":"not_resumable","saved_at_millis":${SAVED_AT - 1}}"""),
        NothingSinceLater("""{"position_seconds":0.0,"reason":"not_resumable","saved_at_millis":${SAVED_AT + 1}}"""),
    }

    private class Server(var resume: Answer, private val network: StateFlow<DownloadNetwork>) {
        var progress = HttpStatusCode.OK
        val writes = EngineRequests<Pair<Long, Boolean>>()

        fun place() = if (resume == Answer.Written) writes.snapshot().lastOrNull()?.first ?: 0L else HALF

        suspend fun answer(scope: MockRequestHandleScope, request: HttpRequestData): HttpResponseData = with(scope) {
            if (network.value == DownloadNetwork.None) throw IOException("no connection")
            val sent = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
            val path = request.url.encodedPath
            val (body, status) = when {
                path == "/api/resume" && resume == Answer.Written -> """{"position_seconds":${place() / 1000.0},"reason":"found"}""" to HttpStatusCode.OK
                path == "/api/resume" -> (resume.body ?: awaitCancellation()) to resume.status
                path == "/api/profiles/12/progress" && request.method == HttpMethod.Put -> {
                    val payload = Json.parseToJsonElement(sent).jsonObject
                    if (progress == HttpStatusCode.OK) writes += payload.getValue("record").jsonObject.getValue("position_millis").jsonPrimitive.long to
                        payload.getValue("ended").jsonPrimitive.boolean
                    "{}" to progress
                }
                path == "/api/meta/series/show" -> Json.encodeToString(DetailSnapshot.serializer(), detail) to HttpStatusCode.OK
                path == "/api/segments" -> """{"segments":[]}""" to HttpStatusCode.OK
                else -> "{}" to HttpStatusCode.OK
            }
            respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
        }
    }

    private class Files(private val memory: MemoryDownloadFiles = MemoryDownloadFiles()) : DownloadFiles by memory {
        var unreadable = false
        override fun path(name: String) = if (unreadable) error("the file can't be opened") else memory.path(name)
    }

    private class Device(val clock: ControllerClock, resume: Answer, kind: DownloadNetwork, vararg records: DownloadRecord) {
        val network = MutableStateFlow(kind)
        val server = Server(resume, network)
        val files = Files()
        val opened = EngineRequests<Long?>()
        var length: Long? = LENGTH
        private val client = clock.server { request -> server.answer(this, request) }
        lateinit var engine: DownloadEngine
        lateinit var controller: ApplicationController
        val state get() = controller.state.value

        init {
            store(*records)
            start()
        }

        fun store(vararg records: DownloadRecord) {
            records.filter { it.state == DownloadState.Completed }.forEach { files.write(it.fileName, ByteArray(10)) }
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records.toList())))
        }

        fun start() {
            engine = DownloadEngine(files, client, network, clock.scope, clock = ::now, retryDelays = listOf(10), saveDelayMillis = 10)
            controller = ApplicationController(clock.scope, Store(), downloads = engine, bestMatchNoticeMillis = 50, freshness = Freshness(clock.timeSource)).also {
                it.clockMillis = ::now
                it.capability = { DeviceCapability() }
                it.connection = RemoteConnection("https://watch.example", Store(), client, browserMode = false)
                it.nextSourcePreparer = NextSourcePreparer { _, _, _, _, _, _ -> PreparedNextSource(stream, RankedSources(listOf(stream), bestMatchFullyMatches = true)) }
                it.leaseOpener = PlaybackLeaseOpener { remote, _, profile, _, position, _ ->
                    opened += position
                    RemotePlaybackLease(PlaybackInput("stream-${opened.size}", "https://cdn.test/stream", positionMillis = position ?: server.place(), profileId = profile,
                        durationMillis = length), 3_600, remote, gateway = false)
                }
                it.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "12")
            }
            clock.settle()
        }

        private fun now() = FakeDownloads.NOW + clock.now.inWholeMilliseconds

        fun does(action: ApplicationController.() -> Unit) = clock.act { controller.action() }

        fun opens(action: ApplicationController.() -> Unit): PlaybackInput {
            does(action)
            clock.until("the player") { state.playback != null }
            return state.playback!!
        }

        fun streams(): PlaybackInput = opens {
            updateState { it.copy(screen = Screen.Sources, sources = listOf(stream), sourceTitle = first, preferences = PreferencesSnapshot()) }
            playSource(stream)
        }

        fun plays(vararg positions: Long) = positions.forEach { position -> does { observePlayback(PlayerFact.Progress(position, length)) } }

        fun leaves() {
            does { closePlayer() }
            clock.pass(1.seconds)
            assertNull(state.playback)
        }

        fun remote() = TvPlayerState(state.playback, listOf(PlayerFact.Progress(0, LENGTH)), TvPlayerScene.Controls)

        fun showsHalfOnHome() = does { updateState { it.copy(home = home(first.copy(progress = 0.5))) } }

        fun place() = engine.record(id)!!.positionMillis
    }

    private fun device(resume: Answer = Answer.Half, kind: DownloadNetwork = DownloadNetwork.Unmetered, vararg records: DownloadRecord = arrayOf(record()),
        test: Device.() -> Unit) = ControllerClock().use { clock -> Device(clock, resume, kind, *records).test() }

    private val offlineRoutes: Map<String, Device.() -> PlaybackInput> = mapOf(
        "Continue Watching" to { showsHalfOnHome(); opens { playTitle(first.copy(progress = 0.5)) } },
        "the title page" to {
            does { updateState { it.copy(screen = Screen.Details, detail = detail.copy(episodes = listOf(first.copy(progress = 0.5), second))) } }
            opens { playTitle(first) }
        },
        "the downloads page" to { showsHalfOnHome(); does { updateState { it.copy(screen = Screen.Downloads) } }; opens { playDownload(id) } },
        "the next episode" to {
            showsHalfOnHome()
            opens { playDownload(downloadId("12", before)) }
            does { playEpisode(first) }
            clock.until("the next episode") { state.sourceTitle == first && state.playback != null }
            state.playback!!
        },
    )

    private val routes = offlineRoutes + mapOf<String, Device.() -> PlaybackInput>(
        "the downloaded row in the source list" to {
            showsHalfOnHome()
            does { playTitle(first) }
            clock.until("the downloaded row") { state.screen == Screen.Sources && state.downloadedSources.isNotEmpty() }
            opens { playSource(state.value.sources.single { it.id in state.value.downloadedSources }) }
        },
    )

    @Test fun theShownPlaceOpensWhenTheServerCannotSay() {
        for (answer in listOf(Answer.NoRecord, Answer.KeyMismatch, Answer.Failed, Answer.Limited, Answer.Silent)) for ((route, open) in routes)
            device(answer, records = arrayOf(record(before), record())) {
                assertEquals(HALF, open().positionMillis, "$answer from $route")
            }
    }

    @Test fun theShownPlaceOpensOffline() {
        for ((route, open) in offlineRoutes) device(kind = DownloadNetwork.None, records = arrayOf(record(before), record())) {
            assertEquals(HALF, open().positionMillis, route)
        }
    }

    @Test fun startingOverFromTheDownloadedRowStartsAtTheBeginning() = device(records = arrayOf(record(positionMillis = HALF))) {
        does { playTitleFromStart(first) }
        clock.until("the downloaded row") { state.screen == Screen.Sources && state.downloadedSources.isNotEmpty() }
        assertEquals(0, opens { playSource(state.value.sources.single { it.id in state.value.downloadedSources }) }.positionMillis)
        plays(0, 500, 40_000)
        leaves()
        assertEquals(listOf(40_000L to false), server.writes.snapshot())
    }

    @Test fun aRestartKeepsThePlaceTheServerNeverGot() = device(Answer.Older) {
        server.progress = HttpStatusCode.ServiceUnavailable
        streams()
        plays(HALF, HALF + 500)
        leaves()
        controller.progressRetryJob?.cancel()
        clock.pass(1.seconds)
        start()
        assertEquals(HALF + 500, opens { playDownload(id) }.positionMillis, "the server only has the older place")
        leaves()
        server.progress = HttpStatusCode.OK
        network.value = DownloadNetwork.None
        clock.pass(1.seconds)
        network.value = DownloadNetwork.Unmetered
        clock.pass(5.seconds)
        assertEquals(HALF + 500 to false, server.writes.snapshot().lastOrNull())
    }

    @Test fun aStreamedPlaceReachesADownloadThatFinishesLater() = device(records = arrayOf(record().copy(state = DownloadState.Paused, bytesDone = 0))) {
        streams()
        plays(HALF, HALF + 500)
        leaves()
        val unfinished = assertNotNull(engine.record(id))
        assertEquals(HALF + 500, unfinished.positionMillis)
        store(unfinished.copy(state = DownloadState.Completed, bytesDone = 10))
        network.value = DownloadNetwork.None
        start()
        assertEquals(HALF + 500, opens { playDownload(id) }.positionMillis)
    }

    @Test fun aTitleFinishedOnAStreamKeepsItsUnfinishedDownload() = device(records = arrayOf(record().copy(state = DownloadState.Paused, bytesDone = 0))) {
        streams()
        plays(HALF, HALF + 500, LENGTH - 1_000)
        leaves()
        val unfinished = assertNotNull(engine.record(id))
        assertEquals(0, unfinished.positionMillis)
        assertNull(unfinished.watchedAtMillis)
    }

    private class Way(val name: String, val network: DownloadNetwork, val open: Device.() -> PlaybackInput)

    private val ways = listOf(
        Way("a stream", DownloadNetwork.Unmetered) { streams() },
        Way("a download online", DownloadNetwork.Unmetered) { opens { playDownload(id) } },
        Way("a download offline", DownloadNetwork.None) { opens { playDownload(id) } },
    )

    @Test fun aPlaceSavedWithoutALengthOpensThereAgain() {
        for (watched in ways) for (again in ways) device(Answer.Written, watched.network, record().copy(durationMillis = null)) {
            length = null
            watched.open(this)
            plays(0, 500, 300_000)
            leaves()
            network.value = again.network
            clock.pass(5.seconds)
            assertEquals(300_000, again.open(this).positionMillis, "${watched.name}, then ${again.name}")
        }
    }

    @Test fun onlyANewerAnswerWithoutAPlaceClearsTheDownloadsOwn() {
        val answers = mapOf(Answer.NothingSinceEarlier to 300_000L, Answer.NothingSinceLater to 0L, Answer.Nothing to 0L)
        val saved = record(positionMillis = 300_000).copy(durationMillis = null, positionAtMillis = SAVED_AT)
        for ((answer, expected) in answers) device(answer, records = arrayOf(saved)) {
            length = null
            assertEquals(expected, opens { playDownload(id) }.positionMillis, "$answer")
            leaves()
            assertEquals(expected, place(), "$answer")
            network.value = DownloadNetwork.None
            clock.pass(1.seconds)
            assertEquals(expected, opens { playDownload(id) }.positionMillis, "$answer, then offline")
        }
    }

    @Test fun aNewDownloadLearnsThePlaceTheAccountHas() = device(records = emptyArray()) {
        does { downloadTitle(first) }
        clock.pass(1.seconds)
        assertEquals(HALF, place())
    }

    @Test fun aDownloadThatCannotOpenStreamsFromTheAccountsPlace() = device(records = arrayOf(record(positionMillis = HALF))) {
        files.unreadable = true
        opens { playDownload(id) }
        assertEquals(listOf<Long?>(null), opened.snapshot())
    }

    private fun Device.waits(seconds: Int) {
        does { observePlayback(PlayerFact.Status("Buffering")) }
        repeat(seconds) { second -> does { observePlayback(PlayerFact.Working(second.toLong(), 0, fed = true)) }; clock.pass(1.seconds) }
    }

    @Test fun aDownloadOnASlowDeviceStaysOnTheDeviceAndTriesAgainFromItsPlace() {
        for (kind in listOf(DownloadNetwork.Unmetered, DownloadNetwork.None)) device(kind = kind, records = arrayOf(record(positionMillis = HALF))) {
            val input = opens { playDownload(id) }
            plays(HALF)
            waits(32)
            assertEquals(PlaybackFailure.DeviceStalled, state.playbackFailure, "$kind")
            clock.pass(5.seconds)
            assertEquals(emptyList(), opened.snapshot(), "$kind: the file is fine, so nothing streams instead")
            does { tryPlaybackAgain() }
            assertNull(state.playbackFailure, "$kind")
            assertNull(state.playerNotice, "$kind")
            assertSame(input, state.playback, "$kind")
            assertEquals(HALF, input.positionMillis, "$kind")
        }
    }

    @Test fun aDownloadWhosePlayerGivesUpStaysOnTheDevice() = device(records = arrayOf(record(positionMillis = HALF))) {
        opens { playDownload(id) }
        plays(HALF)
        does { observePlayback(PlayerFact.Stuck); observePlayback(PlayerFact.Failed) }
        clock.pass(5.seconds)
        assertEquals(PlaybackFailure.DeviceStalled, state.playbackFailure)
        assertNull(state.fallbackNotice)
        assertEquals(emptyList(), opened.snapshot(), "the file is fine, so nothing streams instead")
        assertEquals(HALF, place())
    }

    @Test fun aDownloadThatFailsOfflineSaysSoAndTriesTheFileAgainFromItsPlace() =
        device(kind = DownloadNetwork.None, records = arrayOf(record(positionMillis = HALF))) {
            val input = opens { playDownload(id) }
            plays(HALF + 5_000)
            does { observePlayback(PlayerFact.Failed) }
            assertEquals(PlaybackFailure.DownloadFailed, state.playbackFailure)
            does { tryPlaybackAgain() }
            clock.until("the file again") { state.playback != null && state.playback !== input }
            assertNull(state.playbackFailure)
            assertEquals(HALF + 5_000, state.playback!!.positionMillis)
        }

    @Test fun aDownloadThatFailsOnlineStreamsInsteadWithoutNamingASource() = device(records = arrayOf(record(positionMillis = HALF))) {
        opens { playDownload(id) }
        plays(HALF)
        does { observePlayback(PlayerFact.Failed) }
        clock.until("the notice") { state.fallbackNotice != null }
        assertEquals("This download could not play. Trying the next best source…", state.fallbackNotice?.message)
        clock.until("the stream") { opened.snapshot().isNotEmpty() }
        assertEquals(listOf<Long?>(HALF), opened.snapshot())
    }

    @Test fun aDownloadKeepsItsPlaceFarPastALengthThatIsTooShort() = device(kind = DownloadNetwork.None, records = arrayOf(record(positionMillis = HALF))) {
        val far = 2 * LENGTH
        fun playsOn(input: PlaybackInput, vararg positions: Long) = positions.forEach { does { observePlayback(input.mediaProgress(it, LENGTH)) } }
        playsOn(opens { playDownload(id) }, HALF, HALF + 500, far, far + 500)
        leaves()
        assertEquals(far + 500, place())
        assertNull(engine.record(id)!!.watchedAtMillis)

        val again = opens { playDownload(id) }
        assertEquals(far + 500, again.positionMillis)
        playsOn(again, far + 500, far + 1_000)
        does { observePlayback(PlayerFact.Status("Ended")) }
        clock.until("the finish") { engine.record(id)!!.watchedAtMillis != null }
    }

    @Test fun aDisprovedLengthStaysDisprovedWhenTheTitleOpensAgain() = device(records = emptyArray()) {
        val input = streams()
        assertEquals(LENGTH, input.believedMillis)
        does { observePlaybackFor(input, PlayerFact.Buffered(listOf(BufferedRange(0, LENGTH + 60_000)))) }
        leaves()
        assertNull(streams().believedMillis)
    }

    @Test fun aDownloadFinishedByAWrongLengthIsUnfinishedAgainWhenItGoesOn() {
        for (kind in listOf(DownloadNetwork.None, DownloadNetwork.Unmetered)) device(kind = kind, records = arrayOf(record())) {
            val input = opens { playDownload(id) }
            plays(LENGTH - 2_000, LENGTH - 1_000)
            clock.until("the finish") { engine.record(id)!!.watchedAtMillis != null }
            does {
                observePlaybackFor(input, PlayerFact.Buffered(listOf(BufferedRange(0, LENGTH + 60_000))))
                observePlaybackFor(input, PlayerFact.Progress(LENGTH + 5_000, LENGTH))
            }
            leaves()
            assertNull(engine.record(id)!!.watchedAtMillis, "$kind")
            assertEquals(LENGTH + 5_000, place(), "$kind")
            assertNull(engine.record(id)!!.durationMillis, "$kind")
            if (kind == DownloadNetwork.Unmetered) assertEquals(LENGTH + 5_000 to false, server.writes.snapshot().last())
        }
    }

    @Test fun aFileThatCanNoLongerBeReadStreamsFromTheViewersPlace() {
        fun Device.skips(positionMillis: Long) = remote().send(PlayerCommand.Seek(positionMillis), null)
        val places = mapOf<String, Pair<Long, Device.() -> Unit>>(
            "before the first picture" to (HALF to {}),
            "playing on" to (HALF + 5_000 to { plays(HALF, HALF + 500, HALF + 5_000) }),
            "a skip ahead" to (1_000_000L to { plays(HALF, HALF + 500); skips(1_000_000) }),
            "a short skip ahead" to (HALF + 10_500 to { plays(HALF, HALF + 500); skips(HALF + 10_500) }),
            "a skip back" to (60_000L to { plays(HALF, HALF + 500); skips(60_000) }),
            "playing on after a skip back" to (61_000L to { plays(HALF, HALF + 500); skips(60_000); plays(60_000, 60_500, 61_000) }),
            "back at the beginning" to (0L to { plays(HALF, HALF + 500); skips(0); plays(0) }),
        )
        for ((name, expected) in places) device(records = arrayOf(record(positionMillis = HALF))) {
            val (place, moves) = expected
            opens { playDownload(id) }
            moves()
            does { observePlayback(PlayerFact.Failed) }
            clock.until("the stream after $name") { opened.snapshot().isNotEmpty() }
            assertEquals(listOf<Long?>(place), opened.snapshot(), name)
        }
    }

    @Test fun aStreamThatFailsBeforeItsFirstPictureReopensAtTheSavedPlace() = device {
        val input = streams()
        plays(0)
        does { observePlayback(PlayerFact.Failed) }
        assertEquals(PlaybackFailure.Failed, state.playbackFailure)
        does { tryPlaybackAgain() }
        assertEquals(HALF, input.positionMillis)
    }

    @Test fun aStreamThatFailsAfterAMissedStartReopensAtTheSavedPlace() = device {
        val input = streams()
        plays(0, 500, 1_500)
        assertEquals("Couldn't continue from 12:00. Playing from the beginning.", state.playerNotice?.text)
        plays(2_000)
        does { observePlayback(PlayerFact.Failed) }
        does { tryPlaybackAgain() }
        assertEquals(HALF, input.positionMillis)
    }

    @Test fun aStreamTheBrowserEndsAtACutKeepsItsPlaceAndPlaysOnFromThere() = device {
        val input = streams()
        val film = BrowserSourceEnd(input)
        fun reports(fact: PlayerFact?) { if (fact != null) does { observePlayback(fact) } }
        film.loaded(LENGTH)
        reports(film.progress(HALF, LENGTH, ended = false))
        reports(film.progress(CUT, LENGTH, ended = false))
        reports(film.progress(LENGTH, LENGTH, ended = true))
        reports(film.paused(ended = true))
        reports(film.ended())
        assertEquals(PlaybackFailure.Failed, state.playbackFailure)
        assertFalse(state.playbackEnded, "a cut offers no next episode")
        does { tryPlaybackAgain() }
        assertEquals(CUT, input.positionMillis)
        assertFalse(state.paused, "nobody pressed pause")
        leaves()
        assertEquals(listOf(CUT to false), server.writes.snapshot().distinct(), "the place is saved, unfinished")
    }

    private fun Device.reachesTheCut(endMillis: Long = CUT) = does { observePlayback(PlayerFact.CutShort(endMillis)) }

    private fun cutDownload(kind: DownloadNetwork, test: Device.(PlaybackInput) -> Unit) = device(kind = kind, records = arrayOf(record(positionMillis = HALF), record(second))) {
        val input = opens { playDownload(id) }
        plays(HALF, HALF + 500)
        test(input)
    }

    @Test fun aCutDownloadGoesOnFromAStreamAtTheSamePlace() = cutDownload(DownloadNetwork.Unmetered) {
        reachesTheCut()
        assertEquals("This download is incomplete. Continuing from a stream…", state.fallbackNotice?.message)
        clock.until("the stream") { opened.snapshot().isNotEmpty() && state.playback?.uri == "https://cdn.test/stream" }
        assertEquals(listOf<Long?>(CUT), opened.snapshot())
        assertNull(state.fallbackNotice)
        assertNull(state.playbackFailure)
        assertEquals(CUT to false, server.writes.snapshot().last())
        assertEquals(CUT, engine.record(id)!!.endsAtMillis)
        assertNull(engine.record(id)!!.watchedAtMillis)
    }

    @Test fun aCutDownloadWithoutAStreamShowsItsPage() = cutDownload(DownloadNetwork.Unmetered) {
        controller.nextSourcePreparer = NextSourcePreparer { _, _, _, _, _, _ -> null }
        reachesTheCut()
        clock.pass(1.seconds)
        assertNull(state.fallbackNotice)
        assertEquals(PlaybackFailure.DownloadIncomplete, state.playbackFailure)
        assertEquals("The file on this device ends at 12:30. Download it again, or choose another source.", controller.incompleteDescription(state))
    }

    @Test fun aStreamTakesOverAtTheCutOnAlwaysAskToo() = cutDownload(DownloadNetwork.Unmetered) {
        does { updateState { it.copy(preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask"))) } }
        reachesTheCut()
        clock.until("the stream") { opened.snapshot().isNotEmpty() && state.playback?.uri == "https://cdn.test/stream" }
        assertEquals(Screen.Player, state.screen)
        assertEquals(listOf<Long?>(CUT), opened.snapshot())
    }

    @Test fun aCutDownloadOfflineShowsWhereItEndsAndKeepsThatPlace() = cutDownload(DownloadNetwork.None) {
        reachesTheCut()
        assertEquals(PlaybackFailure.DownloadIncomplete, state.playbackFailure)
        assertEquals("The file on this device ends at 12:30. Download it again when you’re connected.", controller.incompleteDescription(state))
        assertTrue(state.paused)
        assertFalse(state.playbackEnded)
        clock.pass(5.seconds)
        assertEquals(first, state.sourceTitle, "no next episode starts")
        leaves()
        assertEquals(CUT to false, engine.pendingProgress().single().let { it.positionMillis to it.ended })
        assertEquals(CUT, opens { playDownload(id) }.positionMillis)
    }

    @Test fun aSkipPastTheCutStreamsFromTheWantedPlace() = cutDownload(DownloadNetwork.Unmetered) {
        remote().send(PlayerCommand.Seek(1_000_000), null)
        reachesTheCut()
        clock.until("the stream") { opened.snapshot().isNotEmpty() }
        assertEquals(listOf<Long?>(1_000_000), opened.snapshot())
    }

    @Test fun offlineASkipPastTheCutKeepsTheLastPlaceWatched() = cutDownload(DownloadNetwork.None) {
        remote().send(PlayerCommand.Seek(1_000_000), null)
        reachesTheCut()
        assertEquals(PlaybackFailure.DownloadIncomplete, state.playbackFailure)
        leaves()
        assertEquals(HALF + 500, place())
    }

    @Test fun aCutInTheLastTenthCountsAsWatched() = cutDownload(DownloadNetwork.None) {
        plays(LENGTH - 90_000)
        reachesTheCut(LENGTH - 80_000)
        assertFalse(state.playbackEnded)
        leaves()
        assertNotNull(engine.record(id)!!.watchedAtMillis)
    }

    private fun Device.startsAtZeroInsteadOf(open: Device.() -> PlaybackInput) {
        showsHalfOnHome()
        assertEquals(HALF, open().positionMillis)
        plays(HALF, HALF, 0, 500, 15_000)
    }

    private val starts: Map<String, Device.() -> PlaybackInput> = mapOf(
        "a download" to { opens { playDownload(id) } },
        "a stream" to { streams() },
    )

    private fun everyStart(kind: DownloadNetwork = DownloadNetwork.Unmetered, test: Device.(String, Device.() -> PlaybackInput) -> Unit) =
        starts.forEach { (name, open) -> device(kind = kind, records = arrayOf(record(positionMillis = HALF))) { test(name, open) } }

    @Test fun aStartThatLandsAtZeroNeverOverwritesThePlace() = everyStart { name, open ->
        startsAtZeroInsteadOf(open)
        does { savePosition() }
        clock.pass(20.seconds)
        plays(35_000, 36_000)
        leaves()
        assertEquals(emptyList(), server.writes.snapshot(), name)
        assertEquals(emptyList(), engine.pendingProgress(), name)
        assertEquals(HALF, place(), name)
        assertEquals(0.5, state.home!!.rows.single().cards.single().progress, name)
        assertEquals(HALF, open().positionMillis, "$name opens at the same place again")
    }

    @Test fun watchingOnFromTheBeginningKeepsThePlaceHoweverLongItTakes() = everyStart { name, open ->
        startsAtZeroInsteadOf(open)
        for (position in listOf(60_000L, 300_000L, 600_000L, 685_000L)) {
            clock.pass(20.seconds)
            plays(position, position + 500)
            does { savePosition() }
        }
        leaves()
        assertEquals(emptyList(), server.writes.snapshot(), name)
        assertEquals(emptyList(), engine.pendingProgress(), name)
        assertEquals(HALF, place(), name)
        assertEquals(0.5, state.home!!.rows.single().cards.single().progress, name)
    }

    @Test fun aStartThatPlaysFromTheBeginningSaysSoOnce() = everyStart { name, open ->
        open()
        plays(HALF, HALF, 0, 500)
        assertNull(state.playerNotice, name)
        plays(1_000)
        assertEquals("Couldn't continue from 12:00. Playing from the beginning.", state.playerNotice?.text, name)
        does { dismissPlayerNotice() }
        plays(15_000, 35_000, 60_000)
        assertNull(state.playerNotice, name)
    }

    @Test fun aStartThatReachesItsPlaceSaysNothing() = everyStart { name, open ->
        open()
        plays(0, 0, HALF - 4_000, HALF, HALF + 5_000)
        assertNull(state.playerNotice, name)
    }

    @Test fun startingOverSaysNothing() = device(records = arrayOf(record(positionMillis = HALF))) {
        opens { playDownload(id, startOver = true) }
        plays(0, 1_000, 5_000)
        assertNull(state.playerNotice)
    }

    @Test fun offlineADownloadThatLandsAtZeroNeverOverwritesThePlace() = device(kind = DownloadNetwork.None, records = arrayOf(record(positionMillis = HALF))) {
        startsAtZeroInsteadOf { opens { playDownload(id) } }
        leaves()
        assertEquals(emptyList(), engine.pendingProgress())
        assertEquals(HALF, place())
    }

    @Test fun playingOnToThePlaceSavesAgain() = everyStart { name, open ->
        startsAtZeroInsteadOf(open)
        plays(HALF - 10_000, HALF - 9_500)
        leaves()
        assertEquals(listOf(HALF - 9_500 to false), server.writes.snapshot(), name)
    }

    @Test fun theViewersOwnSeekSavesFromThere() = everyStart { name, open ->
        startsAtZeroInsteadOf(open)
        remote().send(PlayerCommand.Seek(100_000), null)
        plays(100_000, 100_500)
        leaves()
        assertEquals(listOf(100_500L to false), server.writes.snapshot(), name)
    }

    @Test fun seekingBackSavesTheEarlierPlace() = everyStart { name, open ->
        open()
        plays(HALF, HALF + 500)
        remote().send(PlayerCommand.Seek(60_000), null)
        plays(60_000, 60_500)
        leaves()
        assertEquals(listOf(60_500L to false), server.writes.snapshot(), name)
    }

    @Test fun aSeekThatFallsBackToZeroKeepsTheLastPlaceReached() = everyStart { name, open ->
        open()
        plays(HALF, HALF + 500)
        remote().send(PlayerCommand.Seek(1_000_000), null)
        plays(1_000_000, 0, 500, 15_000)
        leaves()
        assertEquals(listOf(HALF + 500 to false), server.writes.snapshot(), name)
    }

    @Test fun skippingTheIntroAfterAMissedStartSavesNothing() = everyStart { name, open ->
        startsAtZeroInsteadOf(open)
        remote().skip(intro)
        plays(90_000, 90_500, 120_000)
        leaves()
        assertEquals(emptyList(), server.writes.snapshot(), name)
        assertEquals(HALF, place(), name)
    }

    @Test fun skippingTheIntroFromTheBeginningSaves() = device(Answer.NoRecord) {
        opens { playDownload(id, startOver = true) }
        plays(0, 500, 10_000)
        remote().skip(intro)
        plays(90_000, 90_500)
        leaves()
        assertEquals(listOf(90_500L to false), server.writes.snapshot())
    }

    @Test fun anEndReachedBeforeThePlaceIsNotFinished() = everyStart { name, open ->
        startsAtZeroInsteadOf(open)
        does { observePlayback(PlayerFact.Status("Ended")) }
        leaves()
        assertEquals(emptyList(), server.writes.snapshot(), name)
        assertEquals(HALF, place(), name)
        assertNull(engine.record(id)!!.watchedAtMillis, name)
    }

    @Test fun goingOnToTheNextEpisodeFinishesTheOneThatMissedItsPlace() =
        device(kind = DownloadNetwork.None, records = arrayOf(record(positionMillis = HALF), record(second))) {
            startsAtZeroInsteadOf { opens { playDownload(id) } }
            clock.until("the next episode") { state.nextEpisode == second }
            does { playEpisode(second) }
            clock.until("the next episode's player") { state.sourceTitle == second && state.playback != null }
            assertEquals(0, state.playback!!.positionMillis)
            assertNotNull(engine.record(id)!!.watchedAtMillis)
            assertTrue(engine.pendingProgress().single { it.card == first }.ended)
        }

    private companion object {
        const val LENGTH = 1_440_000L
        const val HALF = 720_000L
        const val CUT = 750_000L
        const val SAVED_AT = FakeDownloads.NOW - 60_000
        val show = MediaIdentity("show", "series", emptyList())
        val before = episode(1)
        val first = episode(2)
        val second = episode(3)
        val id = downloadId("12", first)
        val intro = TvSkipRange(10_000, 90_000, TvSkipKind.Intro)
        val stream = SourceCandidate("stream", "addon", "1080p")
        val detail = DetailSnapshot(Card(show, provider_id = "catalog", title = "Show", badges = emptyList()), episodes = listOf(before, first, second),
            seasons = listOf(EpisodeSeason(1, 3, 0)))

        fun episode(number: Long) = Card(MediaIdentity("show:1:$number", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, number)),
            provider_id = "catalog", title = "Episode $number", badges = emptyList(), parent_identity = show)

        fun record(card: Card = first, positionMillis: Long = 0) = DownloadRecord(downloadId("12", card), "12", card, "Show", DownloadState.Completed,
            bytesDone = 10, bytesTotal = 10, url = "https://cdn.test/1", addedAtMillis = 1, positionMillis = positionMillis, durationMillis = LENGTH,
            subtitlesFetched = true, segments = emptyList())

        fun home(card: Card) = HomeSnapshot(Scope("viptv:remote", "account", "12", 1), 1, rows = listOf(HomeRow(browse = HomeBrowseAction(HomeBrowseTarget.CONTINUE),
            id = CONTINUE_ROW, title = "Continue Watching", provider_id = "library", state = RowState.READY, cards = listOf(card))), complete = true)
    }
}
