package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedPlace
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.connection.savedPlace
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadSink
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.OfflineProgress
import org.viptv.app.downloads.downloadId
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.BackEntry
import org.viptv.app.state.navigateBack
import org.viptv.app.state.Screen
import org.viptv.app.state.playDownload
import org.viptv.app.state.playTitle
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadResumeTest {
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

    private data class RecordedRequest(val method: HttpMethod, val path: String, val body: String)

    private class Fixture(
        val scope: CoroutineScope,
        initialNetwork: DownloadNetwork,
        record: DownloadRecord,
        pending: List<OfflineProgress> = emptyList(),
        initialProgressStatus: HttpStatusCode = HttpStatusCode.OK,
    ) {
        val network = MutableStateFlow(initialNetwork)
        val requests = EngineRequests<RecordedRequest>()
        @Volatile var resumeAnswer: Pair<HttpStatusCode, String> =
            HttpStatusCode.OK to """{"position_seconds":0.0,"reason":"no_record"}"""
        @Volatile var progressStatus: HttpStatusCode = initialProgressStatus

        val client = HttpClient(MockEngine { request ->
            val body = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
            requests += RecordedRequest(request.method, request.url.encodedPath, body)
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            when (request.url.encodedPath) {
                "/api/resume" -> respond(resumeAnswer.second, resumeAnswer.first, json)
                "/api/segments" -> respond("""{"segments":[]}""", HttpStatusCode.OK, json)
                "/api/profiles/12/progress" -> respond("{}", progressStatus, json)
                else -> respond("{}", HttpStatusCode.OK, json)
            }
        }) { configureTransport() }

        val remote = RemoteConnection("https://watch.example", MemoryStore(), client, browserMode = false)
        val engine: DownloadEngine
        val controller: ApplicationController

        init {
            val files = MemoryFiles()
            files.write(record.fileName, ByteArray(record.bytesDone.toInt()))
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(record), progress = pending)))
            engine = DownloadEngine(files, client, network, scope, clock = { FakeDownloads.NOW }, retryDelays = listOf(10, 10, 10), saveDelayMillis = 10)
            controller = ApplicationController(scope, MemoryStore(), downloads = engine).also {
                it.connection = remote
                it.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "12")
            }
        }
    }

    private fun scenario(
        network: DownloadNetwork = DownloadNetwork.Unmetered,
        record: DownloadRecord = completed(episode, positionMillis = 120_000),
        pending: List<OfflineProgress> = emptyList(),
        progressStatus: HttpStatusCode = HttpStatusCode.OK,
        block: suspend Fixture.() -> Unit,
    ) = runBlocking {
        val owner = SupervisorJob()
        val scope = CoroutineScope(owner + Dispatchers.Default)
        try {
            val fixture = Fixture(scope, network, record, pending, progressStatus)
            try { fixture.block() } finally { fixture.remote.close() }
        } finally {
            owner.cancel()
        }
    }

    @Test fun onlineFoundUsesResumeEndpointPositionAndNeverPagesHistory() = scenario {
        resumeAnswer = HttpStatusCode.OK to """{"position_seconds":300.25,"reason":"found"}"""
        controller.playTitle(episode)
        val playing = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null } }
        assertTrue(playing.playback!!.uri.startsWith("file://"))
        assertEquals(300_250L, playing.playback!!.positionMillis)
        val seen = requests.snapshot()
        val resume = seen.single { it.path == "/api/resume" }
        assertEquals(HttpMethod.Post, resume.method)
        val payload = Json.parseToJsonElement(resume.body).jsonObject
        assertEquals(setOf("card"), payload.keys)
        assertEquals(episode, Json.decodeFromJsonElement<Card>(payload.getValue("card")))
        assertTrue(seen.none { it.path.endsWith("/history") })
    }

    @Test fun onlyATitleTheAccountStartsOverBeatsTheRecordPosition() = runBlocking {
        for ((reason, expected) in listOf("not_resumable" to 0L, "key_mismatch" to 120_000L, "no_record" to 120_000L)) {
            scenario(record = completed(episode, positionMillis = 120_000)) {
                resumeAnswer = HttpStatusCode.OK to """{"position_seconds":45.0,"reason":"$reason"}"""
                controller.playDownload(downloadId("12", episode))
                val playing = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null } }
                assertEquals(expected, playing.playback!!.positionMillis, reason)
                val seen = requests.snapshot()
                assertEquals(1, seen.count { it.path == "/api/resume" }, reason)
                assertTrue(seen.none { it.path.endsWith("/history") }, reason)
            }
        }
    }

    @Test fun unsyncedOfflineProgressTakesPrecedenceOverAccountPosition() = runBlocking {
        scenario(
            record = completed(episode, positionMillis = 100_000),
            pending = listOf(OfflineProgress("12", episode, positionMillis = 450_000, durationMillis = 1_000_000, ended = false, atMillis = 10)),
            progressStatus = HttpStatusCode.ServiceUnavailable,
        ) {
            resumeAnswer = HttpStatusCode.OK to """{"position_seconds":300.0,"reason":"found"}"""
            controller.playDownload(downloadId("12", episode))
            val playing = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null } }
            assertEquals(450_000L, playing.playback!!.positionMillis)
            val seen = requests.snapshot()
            assertTrue(seen.none { it.path == "/api/resume" || it.path.endsWith("/history") })
        }

        scenario(
            record = completed(episode, positionMillis = 100_000),
            pending = listOf(OfflineProgress("12", episode, positionMillis = 990_000, durationMillis = 1_000_000, ended = true, atMillis = 10)),
            progressStatus = HttpStatusCode.ServiceUnavailable,
        ) {
            resumeAnswer = HttpStatusCode.OK to """{"position_seconds":300.0,"reason":"found"}"""
            controller.playDownload(downloadId("12", episode))
            val playing = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null } }
            assertEquals(0L, playing.playback!!.positionMillis)
            val seen = requests.snapshot()
            assertTrue(seen.none { it.path == "/api/resume" || it.path.endsWith("/history") })
        }
    }

    @Test fun onlineResumeFailureFallsBackToRecordPosition() = runBlocking {
        for (answer in listOf(
            HttpStatusCode.InternalServerError to """{"error":"boom"}""",
            HttpStatusCode.NotFound to """{"error":"not found"}""",
            HttpStatusCode.TooManyRequests to """{"error":"rate limited"}""",
            HttpStatusCode.OK to "{}",
        )) {
            scenario(record = completed(episode, positionMillis = 120_000)) {
                resumeAnswer = answer
                controller.playDownload(downloadId("12", episode))
                val playing = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null } }
                assertEquals(120_000L, playing.playback!!.positionMillis)
                val seen = requests.snapshot()
                assertTrue(seen.none { it.path.endsWith("/history") })
            }
        }
    }

    @Test fun offlinePlaybackUsesDownloadRecordWithoutNetworkCalls() = runBlocking {
        scenario(network = DownloadNetwork.None, record = completed(episode, positionMillis = 120_000)) {
            resumeAnswer = HttpStatusCode.OK to """{"position_seconds":300.0,"reason":"found"}"""
            controller.playDownload(downloadId("12", episode))
            val playing = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null } }
            assertEquals(120_000L, playing.playback!!.positionMillis)
            val seen = requests.snapshot()
            assertTrue(seen.none { it.path == "/api/resume" || it.path.endsWith("/history") })
        }

        scenario(network = DownloadNetwork.None, record = completed(episode, positionMillis = 120_000, watchedAtMillis = FakeDownloads.NOW)) {
            controller.playDownload(downloadId("12", episode))
            val playing = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null } }
            assertEquals(0L, playing.playback!!.positionMillis)
            val seen = requests.snapshot()
            assertTrue(seen.none { it.path == "/api/resume" || it.path.endsWith("/history") })
        }
    }

    @Test fun startOverOpensAtZeroWithoutCallingResumeOrHistory() = scenario(record = completed(episode, positionMillis = 120_000)) {
        resumeAnswer = HttpStatusCode.OK to """{"position_seconds":300.0,"reason":"found"}"""
        controller.playDownload(downloadId("12", episode), startOver = true)
        val playing = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null } }
        assertEquals(0L, playing.playback!!.positionMillis)
        val seen = requests.snapshot()
        assertTrue(seen.none { it.path == "/api/resume" || it.path.endsWith("/history") })
    }

    @Test fun aDownloadResumedFromDetailsReturnsThroughThePickerToDetailsAndDetailsBackStillLeaves() = scenario {
        val show = Card(series, provider_id = "catalog", title = "Show", badges = emptyList())
        controller.mutable.value = controller.state.value.copy(screen = Screen.Details, detail = DetailSnapshot(show, episodes = listOf(episode)),
            detailReturnScreen = Screen.Home, navBack = listOf(BackEntry(Screen.Home)))
        controller.playTitle(episode)
        assertEquals(Screen.Sources, controller.state.value.screen, "the downloaded copy is offered in the picker first")
        withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null && it.screen == Screen.Player } }
        assertEquals(Screen.Home, controller.state.value.detailReturnScreen, "playing a download never makes Details its own return")
        controller.navigateBack()
        assertEquals(Screen.Sources, controller.state.value.screen, "Back from the player returns to the picker")
        controller.navigateBack()
        assertEquals(Screen.Details, controller.state.value.screen, "Back from the picker returns to Details")
        controller.navigateBack()
        assertEquals(Screen.Home, controller.state.value.screen, "Back from Details leaves Details")
    }

    @Test fun savedPlaceParsesContractAndRejectsUnknownReason() = scenario {
        resumeAnswer = HttpStatusCode.OK to """{"position_seconds":41.0,"reason":"found"}"""
        assertEquals(SavedPlace(41_000), remote.savedPlace(episode))
        resumeAnswer = HttpStatusCode.OK to """{"position_seconds":0.0,"reason":"not_resumable"}"""
        assertEquals(SavedPlace(0), remote.savedPlace(episode))
        resumeAnswer = HttpStatusCode.OK to """{"position_seconds":0.0,"reason":"not_resumable","saved_at_millis":1700}"""
        assertEquals(SavedPlace(0, savedAtMillis = 1_700), remote.savedPlace(episode))
        resumeAnswer = HttpStatusCode.OK to """{"position_seconds":0.0,"reason":"key_mismatch"}"""
        assertNull(remote.savedPlace(episode))
        resumeAnswer = HttpStatusCode.OK to """{"position_seconds":0.0,"reason":"no_record"}"""
        assertNull(remote.savedPlace(episode))
        resumeAnswer = HttpStatusCode.OK to """{"position_seconds":10.0,"reason":"unexpected"}"""
        assertNull(remote.savedPlace(episode))
    }

    private companion object {
        val series = MediaIdentity("tt1", "series", emptyList())
        val episode = Card(
            MediaIdentity("tt1:1:1", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, 1)),
            provider_id = "catalog",
            title = "Episode 1",
            badges = emptyList(),
            parent_identity = series,
        )

        fun completed(card: Card, positionMillis: Long = 0, watchedAtMillis: Long? = null) = DownloadRecord(
            id = downloadId("12", card),
            profileId = "12",
            card = card,
            seriesTitle = "Show",
            state = DownloadState.Completed,
            bytesDone = 10,
            bytesTotal = 10,
            url = "https://cdn.test/1",
            addedAtMillis = 1,
            positionMillis = positionMillis,
            watchedAtMillis = watchedAtMillis,
        )
    }
}
