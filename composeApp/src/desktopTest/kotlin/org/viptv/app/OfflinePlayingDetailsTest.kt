package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadRequest
import org.viptv.app.downloads.DownloadResolution
import org.viptv.app.downloads.DownloadResolver
import org.viptv.app.downloads.DownloadSink
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.downloadId
import org.viptv.app.player.PlayerFact
import org.viptv.app.state.AppNotice
import org.viptv.app.state.backendOutcome
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.PlaybackSegments
import org.viptv.app.state.Screen
import org.viptv.app.state.closePlayer
import org.viptv.app.state.currentPlayback
import org.viptv.app.state.navigateBack
import org.viptv.app.state.observePlaybackFor
import org.viptv.app.state.playDownload
import org.viptv.app.state.playEpisode
import org.viptv.app.state.playTitle
import org.viptv.app.state.restore
import org.viptv.app.state.saveProgress
import org.viptv.app.state.updateState
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.EpisodeSeason
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class OfflinePlayingDetailsTest {
    private val series = MediaIdentity("tt1", "series", emptyList())
    private val episodes = (1..4).map { number ->
        Card(MediaIdentity("tt1:1:$number", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, number.toLong())),
            provider_id = "catalog", title = "Episode $number", badges = emptyList(), parent_identity = series)
    }
    private val show = Card(series, provider_id = "catalog", title = "Show", badges = emptyList())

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

    private inner class Harness(
        initialNetwork: DownloadNetwork = DownloadNetwork.None,
        savedSession: Boolean = false,
        connectRemote: Boolean = true,
    ) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val network = MutableStateFlow(initialNetwork)
        val detailRequests = EngineRequests<Int>()
        val progressWrites = EngineRequests<String>()
        @Volatile var firstDetailGate: CompletableDeferred<Unit>? = null
        @Volatile var detailRequestSeen: (Int) -> Unit = {}
        @Volatile var detailAnswers: (Int) -> List<Card> = { episodes }
        @Volatile var detailItem: () -> Card = { show }
        @Volatile var detailFail: (Int) -> Boolean = { false }
        @Volatile var bootstrapProfile: String = "12"
        @Volatile var bigPayload: ByteArray? = null
        private val store = object : RemoteSessionStore {
            override suspend fun read() = if (savedSession) SavedRemoteSession("https://watch.example", "r1") else null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        private val client = HttpClient(MockEngine { request ->
            val body = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            when (request.url.encodedPath) {
                "/api/auth/device/refresh" -> respond("""{"access_token":"a1","refresh_token":"r1"}""", HttpStatusCode.OK, json)
                "/api/bootstrap" -> respond("""{"identity":{"profiles":[{"id":"12","name":"Me"},{"id":"13","name":"Kids"}],"profile_id":"${bootstrapProfile}"},"home":null}""", HttpStatusCode.OK, json)
                "/api/meta/series/tt1" -> {
                    val index = detailRequests.size + 1
                    detailRequests += index
                    detailRequestSeen(index)
                    if (index == 1) firstDetailGate?.await()
                    if (detailFail(index)) respond("{}", HttpStatusCode.InternalServerError, json)
                    else {
                        val cards = detailAnswers(index)
                        respond(Json.encodeToString(DetailSnapshot.serializer(),
                            DetailSnapshot(detailItem(), episodes = cards, seasons = listOf(EpisodeSeason(1, cards.size.toLong(), 0)))), HttpStatusCode.OK, json)
                    }
                }
                "/big-download" -> {
                    val payload = requireNotNull(bigPayload)
                    respond(payload, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, payload.size.toString()))
                }
                "/api/resume" -> respond("""{"position_seconds":0.0,"reason":"no_record"}""", HttpStatusCode.OK, json)
                "/api/segments" -> respond("""{"segments":[]}""", HttpStatusCode.OK, json)
                "/api/profiles/12/continue/next" -> respond("""{"status":"Unavailable"}""", HttpStatusCode.OK, json)
                "/api/profiles/12/playback-events" -> respond("""{"state":"recorded","action":"start","completed":false}""", HttpStatusCode.OK, json)
                "/api/profiles/12/progress" -> { progressWrites += body; respond("{}", HttpStatusCode.OK, json) }
                else -> if (request.url.encodedPath.startsWith("/api/subtitles/"))
                    respond("""{"scope":{"connection_id":"c1","account_id":"a1","profile_id":"12","revision":1},"candidates":[],"providers":[],"complete":true}""", HttpStatusCode.OK, json)
                else respond("{}", HttpStatusCode.OK, json)
            }
        }) { configureTransport() }
        private val files = MemoryFiles()
        private val records = episodes.map { DownloadRecord(downloadId("12", it), "12", it, "Show", DownloadState.Completed,
            bytesDone = 10, bytesTotal = 10, url = "https://cdn.test/1", addedAtMillis = 1) }
        init {
            records.forEach { files.write(it.fileName, ByteArray(10)) }
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records)))
        }
        val engine = DownloadEngine(files, client, network, scope, retryDelays = listOf(10, 10, 10), saveDelayMillis = 10)
        val app = ApplicationController(scope, store,
            remoteFactory = { origin, storage -> RemoteConnection(origin, storage, client, browserMode = false) },
            downloads = engine).also {
            if (connectRemote) it.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
            if (connectRemote) it.mutable.value = ApplicationState(screen = Screen.Downloads, selectedProfile = "12")
        }

        suspend fun awaitOffline() = awaitState(what = "the offline state") { app.state.value.offline }
        suspend fun awaitPlaying() {
            awaitState(what = "playback") { app.state.value.playback != null && app.state.value.screen == Screen.Player }
        }
        suspend fun awaitDetails() = awaitState(what = "the playing title's Details") {
            app.state.value.detail?.takeIf { !app.state.value.detailShell } != null
        }
        suspend fun awaitDownloadSegments() = awaitState(what = "the downloads to finish fetching after going online") {
            engine.records().all { it.segments != null }
        }
        suspend fun awaitServerQuiet(allSegments: Boolean = false) {
            if (allSegments) awaitDownloadSegments()
            awaitState(what = "the playback's next episode lookup") {
                app.nextEpisodeJob?.isActive != true && app.state.value.nextEpisodeStatus != null && !app.state.value.nextEpisodeLoading
            }
            awaitState(what = "the playback's skip segments") {
                app.playbackSegmentsJob?.isActive != true && app.state.value.playbackSegments != PlaybackSegments()
            }
            awaitState(what = "the playback's subtitle lookup") {
                app.subtitleDiscovery != null && app.subtitleDiscovery?.isActive != true
            }
            awaitState(what = "the downloaded subtitle lists") {
                app.state.value.preferences == null || engine.records().all { it.subtitlesFetched || it.subtitlesUnanswered }
            }
        }
        suspend fun close() {
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin()
            client.close()
        }
    }

    @Test fun aDownloadOpenedOfflineShowsItsDetailsOnBackAfterTheNetworkReturns() = runBlocking<Unit> {
        val h = Harness()
        try {
            h.awaitOffline()
            h.app.playDownload(downloadId("12", episodes[0]))
            h.awaitPlaying()
            val playing = h.app.state.value
            h.app.observePlaybackFor(playing.playback, PlayerFact.Progress(600_000, 1_000_000))
            h.app.saveProgress(false)
            assertEquals(600_000, h.engine.pendingProgress().single().positionMillis)
            assertEquals(0, h.detailRequests.size)

            h.network.value = DownloadNetwork.Unmetered
            h.awaitDetails()
            val shown = h.app.state.value
            assertSame(playing.playback, shown.playback)
            assertEquals(episodes[0], shown.sourceTitle)
            awaitState(what = "the offline progress synced") { h.engine.pendingProgress().isEmpty() }
            val sent = Json.parseToJsonElement(h.progressWrites.single()).jsonObject
            assertEquals(600_000, sent.getValue("record").jsonObject.getValue("position_millis").jsonPrimitive.long)
            assertEquals("tt1:1:1", sent.getValue("record").jsonObject.getValue("identity").jsonObject.getValue("id").jsonPrimitive.content)

            h.app.closePlayer()
            assertEquals(Screen.Details, h.app.state.value.screen)
            h.app.navigateBack()
            assertEquals(Screen.Downloads, h.app.state.value.screen)
        } finally { h.close() }
    }

    @Test fun offlineForTheWholePlaybackGoesStraightToDownloads() = runBlocking<Unit> {
        val h = Harness()
        try {
            h.awaitOffline()
            h.app.playDownload(downloadId("12", episodes[0]))
            h.awaitPlaying()
            assertEquals(0, h.detailRequests.size)
            h.app.closePlayer()
            assertEquals(Screen.Downloads, h.app.state.value.screen)
            assertNull(h.app.state.value.detail)
        } finally { h.close() }
    }

    @Test fun networkDropAndReturnTwiceRequestsDetailsOnceWhileMissing() = runBlocking<Unit> {
        val h = Harness()
        val gate = CompletableDeferred<Unit>()
        h.firstDetailGate = gate
        val closeRefresh = CompletableDeferred<Unit>()
        h.detailRequestSeen = { if (it == 2) closeRefresh.complete(Unit) }
        try {
            h.awaitOffline()
            h.app.playDownload(downloadId("12", episodes[0]))
            h.awaitPlaying()

            h.network.value = DownloadNetwork.Unmetered
            awaitState(what = "the first Details request") { h.detailRequests.size == 1 }
            h.awaitServerQuiet(allSegments = true)
            h.app.backendOutcome(false)
            awaitState(what = "offline again while the answer is in flight") { h.app.state.value.offline }
            h.app.backendOutcome(true)
            awaitState(what = "online again while the answer is in flight") { !h.app.state.value.offline }
            gate.complete(Unit)
            h.awaitDetails()
            assertEquals(1, h.detailRequests.size, "Details are requested once while one request is in flight")

            h.awaitServerQuiet()
            h.app.backendOutcome(false)
            awaitState(what = "offline again after Details loaded") { h.app.state.value.offline }
            h.app.backendOutcome(true)
            awaitState(what = "online again after Details loaded") { !h.app.state.value.offline }
            assertEquals(1, h.detailRequests.size, "loaded Details are never refetched")
            h.app.closePlayer()
            withTimeout(WAIT_TIMEOUT) { closeRefresh.await() }
            assertEquals(2, h.detailRequests.size, "closing the player refreshes the shown Details once")
        } finally { h.close() }
    }

    @Test fun theNextDownloadedEpisodeKeepsItsOwnDetailsAndProgressAfterTheLateAnswer() = runBlocking<Unit> {
        val h = Harness()
        val gate = CompletableDeferred<Unit>()
        h.firstDetailGate = gate
        h.detailAnswers = { index -> if (index == 1) listOf(episodes[0]) else listOf(episodes[1]) }
        try {
            h.awaitOffline()
            h.app.playDownload(downloadId("12", episodes[0]))
            h.awaitPlaying()
            h.network.value = DownloadNetwork.Unmetered
            awaitState(what = "the first episode's Details request") { h.detailRequests.size == 1 }

            h.app.playEpisode(episodes[1])
            awaitState(what = "the next downloaded episode plays with its own Details") {
                val state = h.app.state.value
                state.sourceTitle?.identity?.id == episodes[1].identity.id &&
                    state.currentPlayback().input != null &&
                    state.detail?.episodes?.map { it.identity.id } == listOf(episodes[1].identity.id)
            }
            val playing = h.app.state.value
            assertEquals(episodes[1], playing.sourceTitle)

            gate.complete(Unit)
            h.app.updateState { it.copy(notice = AppNotice("tick")) }
            awaitState(what = "the late answer has had its turn") { h.app.state.value.notice?.text == "tick" }
            val after = h.app.state.value
            assertSame(playing.playback, after.playback)
            assertEquals(episodes[1], after.sourceTitle)
            assertEquals(listOf(episodes[1].identity.id), after.detail?.episodes?.map { it.identity.id })

            h.progressWrites.clear()
            h.app.observePlaybackFor(after.playback, PlayerFact.Progress(500_000, 1_000_000))
            h.app.saveProgress(false)?.join()
            val write = h.progressWrites.lastOrNull { it.contains("\"tt1:1:2\"") }
            assertNotNull(write, "progress after the late answer is saved for the playing episode: ${h.progressWrites.snapshot()}")
            val record = Json.parseToJsonElement(write).jsonObject.getValue("record").jsonObject
            assertEquals("tt1:1:2", record.getValue("identity").jsonObject.getValue("id").jsonPrimitive.content)
            assertEquals(500_000, record.getValue("position_millis").jsonPrimitive.long)
        } finally { h.close() }
    }

    @Test fun everyWayPlaybackStartsOfflineLoadsDetailsWhenTheServerReturns() = runBlocking<Unit> {
        run {
            val h = Harness()
            try {
                h.awaitOffline()
                h.app.playDownload(downloadId("12", episodes[0]))
                h.awaitPlaying()
                h.network.value = DownloadNetwork.Unmetered
                h.awaitDetails()
                h.app.closePlayer()
                assertEquals(Screen.Details, h.app.state.value.screen, "Downloads")
                h.app.navigateBack()
                assertEquals(Screen.Downloads, h.app.state.value.screen, "Downloads")
            } finally { h.close() }
        }
        run {
            val h = Harness()
            try {
                h.awaitOffline()
                h.app.playTitle(episodes[0])
                h.awaitPlaying()
                h.network.value = DownloadNetwork.Unmetered
                h.awaitDetails()
                h.app.closePlayer()
                assertEquals(Screen.Details, h.app.state.value.screen, "title page")
                h.app.navigateBack()
                assertEquals(Screen.Downloads, h.app.state.value.screen, "title page")
            } finally { h.close() }
        }
        run {
            val h = Harness()
            try {
                h.awaitOffline()
                h.app.playDownload(downloadId("12", episodes[0]))
                h.awaitPlaying()
                h.app.playEpisode(episodes[1])
                awaitState(what = "the next episode plays offline") {
                    val state = h.app.state.value
                    state.sourceTitle?.identity?.id == episodes[1].identity.id && state.currentPlayback().input != null
                }
                h.network.value = DownloadNetwork.Unmetered
                h.awaitDetails()
                h.app.closePlayer()
                assertEquals(Screen.Details, h.app.state.value.screen, "next episode")
                h.app.navigateBack()
                assertEquals(Screen.Downloads, h.app.state.value.screen, "next episode")
            } finally { h.close() }
        }
        run {
            val h = Harness(savedSession = true, connectRemote = false)
            try {
                h.app.restore()
                awaitState(what = "the offline landing") { h.app.state.value.screen == Screen.Downloads && h.app.state.value.offline && !h.app.state.value.starting }
                h.app.playDownload(downloadId("12", episodes[0]))
                h.awaitPlaying()
                h.network.value = DownloadNetwork.Unmetered
                awaitState(what = "the playing title's Details during the offline start") {
                    h.app.state.value.detail?.takeIf { !h.app.state.value.detailShell } != null
                }
                assertNull(h.app.connection, "the restore still waits for local playback to end")
                h.app.closePlayer()
                awaitState(what = "the reconnect after local playback") { h.app.state.value.selectedProfile == "12" }
                assertEquals(Screen.Details, h.app.state.value.screen, "offline start")
                assertEquals(episodes[0], h.app.state.value.sourceTitle, "offline start keeps the playing title")
                h.app.navigateBack()
                assertEquals(Screen.Downloads, h.app.state.value.screen, "offline start")
            } finally { h.close() }
        }
    }

    @Test fun aDetailThatNeverOwnsTheCardIsRequestedOnceAcrossFiftyDownloadSteps() = runBlocking<Unit> {
        val h = Harness(initialNetwork = DownloadNetwork.Unmetered)
        try {
            h.detailItem = { Card(MediaIdentity("other", "series", emptyList()), provider_id = "catalog", title = "Other", badges = emptyList()) }
            h.detailAnswers = { emptyList() }
            h.app.playDownload(downloadId("12", episodes[0]))
            h.awaitPlaying()
            awaitState(what = "the first Details read") { h.detailRequests.size == 1 }
            awaitState(what = "the first Details read to finish") { h.app.playingDetailJob?.isActive != true }

            val payload = ByteArray(53 * 512 * 1024)
            h.bigPayload = payload
            val movie = Card(MediaIdentity("tt9", "movie", emptyList()), provider_id = "catalog", title = "Movie", badges = emptyList())
            h.engine.resolver = DownloadResolver { record, _ ->
                DownloadResolution(SourceCandidate("big-${record.card.identity.id}", "addon", "Big"), "https://cdn.test/big-download",
                    emptyMap(), "video/mp4", payload.size.toLong())
            }
            h.engine.enqueue(listOf(DownloadRequest("12", movie, "Movie")))
            awaitState(what = "the other download's 50 progress steps") {
                val item = h.app.state.value.downloads.firstOrNull { it.card.identity.id == "tt9" }
                item?.state == DownloadState.Completed && item.bytesDone == payload.size.toLong()
            }
            assertEquals(1, h.detailRequests.size)
        } finally { h.close() }
    }

    @Test fun aFailedDetailsReadIsRequestedOnceMoreWhenTheServerReturns() = runBlocking<Unit> {
        val h = Harness(initialNetwork = DownloadNetwork.Unmetered)
        try {
            h.detailFail = { index -> index == 1 }
            h.app.playDownload(downloadId("12", episodes[0]))
            h.awaitPlaying()
            awaitState(what = "the failed Details read") { h.detailRequests.size == 1 }
            awaitState(what = "the failed Details read to finish") { h.app.playingDetailJob?.isActive != true }
            assertNull(h.app.state.value.detail)
            h.awaitServerQuiet()
            h.app.backendOutcome(false)
            awaitState(what = "offline") { h.app.state.value.offline }
            h.app.backendOutcome(true)
            awaitState(what = "online") { !h.app.state.value.offline }
            h.awaitDetails()
            assertEquals(2, h.detailRequests.size)
        } finally { h.close() }
    }

    @Test fun offlineStartDropsDetailsWhenTheRestoredProfileIsAnother() = runBlocking<Unit> {
        val h = Harness(savedSession = true, connectRemote = false)
        try {
            h.bootstrapProfile = "13"
            h.app.restore()
            awaitState(what = "the offline landing") { h.app.state.value.screen == Screen.Downloads && h.app.state.value.offline && !h.app.state.value.starting }
            h.app.playDownload(downloadId("12", episodes[0]))
            h.awaitPlaying()
            h.network.value = DownloadNetwork.Unmetered
            awaitState(what = "the playing title's Details during the offline start") {
                h.app.state.value.detail?.takeIf { !h.app.state.value.detailShell } != null
            }
            assertNull(h.app.connection, "the restore still waits for local playback to end")
            h.app.closePlayer()
            awaitState(what = "the reconnect for another profile") { h.app.state.value.selectedProfile == "13" }
            assertEquals(Screen.Downloads, h.app.state.value.screen)
            assertNull(h.app.state.value.detail)
        } finally { h.close() }
    }
}
