package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.viptv.app.FakeDownloads.Companion.NOW
import org.viptv.app.FakeDownloads.Companion.episode
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadSink
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.downloadId
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.backSources
import org.viptv.app.state.changeDownloadSource
import org.viptv.app.state.chooseSource
import org.viptv.app.state.disconnect
import org.viptv.app.state.pickDownloadSource
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import kotlin.test.Test
import kotlin.test.assertEquals

class DownloadSourceReturnTest {
    private class Store : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private class Files : DownloadFiles {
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

    private class Harness(endsAtMillis: Long?) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        private val client = HttpClient(MockEngine {
            respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        private val files = Files()
        val card = episode(1, 3)
        val source = SourceCandidate("s1", "addon:torrentio", "Torrentio 1080p", quality_height = 1080,
            presentation = SourcePresentation(provider_name = "Torrentio", size_bytes = 2L shl 30))
        val engine: DownloadEngine
        val controller: ApplicationController

        init {
            val record = DownloadRecord(downloadId("p1", card), "p1", card, seriesTitle = "Severance",
                state = DownloadState.Completed, bytesDone = 2_000_000, bytesTotal = 2_000_000,
                addedAtMillis = NOW - 3_600_000L, source = source, pinned = true, endsAtMillis = endsAtMillis)
            files.write(record.fileName, ByteArray(record.bytesDone.toInt()))
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(record))))
            engine = DownloadEngine(files, client, MutableStateFlow(DownloadNetwork.Unmetered), scope, clock = { NOW },
                retryDelays = listOf(10, 10, 10), saveDelayMillis = 10)
            controller = ApplicationController(scope, Store(), downloads = engine)
            controller.mutable.value = ApplicationState(screen = Screen.Downloads, profiles = listOf(Profile("p1", "Parent", null)),
                selectedProfile = "p1", downloads = engine.items.value)
        }

        fun close() {
            controller.disconnect()
            scope.cancel()
        }
    }

    private fun harness(endsAtMillis: Long? = null, block: Harness.() -> Unit) = Harness(endsAtMillis).let { harness ->
        try { harness.block() } finally { harness.close() }
    }

    @Test fun changingASourceFromDownloadsReturnsToDownloadsEvenWhenDetailsIsLoaded() = harness {
        controller.mutable.value = controller.mutable.value.copy(detail = DetailSnapshot(item = card, episodes = listOf(card)))
        controller.changeDownloadSource(engine.records().single().id)
        assertEquals(Screen.Downloads, controller.mutable.value.sourceReturnScreen,
            "the picker opened from Downloads returns to Downloads, not the title's Details")
        controller.backSources()
        assertEquals(Screen.Downloads, controller.mutable.value.screen, "Back from the source list returns to Downloads")
    }

    @Test fun pickingADownloadSourceFromDownloadsLeavesTheViewerOnDownloads() = harness {
        controller.mutable.value = controller.mutable.value.copy(screen = Screen.Sources, sourceTitle = card, sources = listOf(source),
            sourcesForDownload = true, downloadableSources = emptyMap(), detail = DetailSnapshot(item = card, episodes = listOf(card)),
            sourceReturnScreen = Screen.Downloads, findingSources = false)
        val picked = source.copy(id = "s2", label = "Comet 1080p", presentation = SourcePresentation(provider_name = "Comet", size_bytes = 2L shl 30))
        controller.mutable.value = controller.mutable.value.copy(sources = listOf(source, picked))
        controller.pickDownloadSource(picked)
        assertEquals(Screen.Downloads, controller.mutable.value.screen)
        assertEquals(DownloadState.Queued, engine.records().single().state)
        assertEquals("s2", engine.records().single().source?.id)
    }

    private fun Harness.picksItsOwnSource() {
        controller.mutable.value = controller.mutable.value.copy(screen = Screen.Sources, sourceTitle = card, sources = listOf(source),
            sourcesForDownload = true, sourceReturnScreen = Screen.Downloads, findingSources = false)
        assertEquals(setOf(source.id), controller.mutable.value.downloadedSources.keys)
        controller.pickDownloadSource(source)
    }

    @Test fun pickingTheSourceOfAnIncompleteDownloadFetchesItAgain() = harness(endsAtMillis = 750_000) {
        picksItsOwnSource()
        assertEquals(Screen.Downloads, controller.mutable.value.screen)
        assertEquals(DownloadState.Queued, engine.records().single().state)
        assertEquals(source, engine.records().single().source)
    }

    @Test fun pickingTheSourceOfAWholeDownloadChangesNothing() = harness {
        picksItsOwnSource()
        assertEquals(Screen.Sources, controller.mutable.value.screen)
        assertEquals(DownloadState.Completed, engine.records().single().state)
    }

    @Test fun choosingASourceFromDetailsStillReturnsToDetails() = harness {
        controller.mutable.value = controller.mutable.value.copy(screen = Screen.Details, detail = DetailSnapshot(item = card, episodes = listOf(card)))
        controller.chooseSource(card, startPlayback = false, forDownload = true)
        assertEquals(Screen.Details, controller.mutable.value.sourceReturnScreen)
        controller.backSources()
        assertEquals(Screen.Details, controller.mutable.value.screen)
    }

}
