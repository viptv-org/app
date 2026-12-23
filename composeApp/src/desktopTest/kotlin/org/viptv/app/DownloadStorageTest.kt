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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
import org.viptv.app.downloads.DownloadSettings
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.DownloadStorage
import org.viptv.app.downloads.record
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadStorageTest {
    private val capacity = 10L shl 30
    private val now = 1_000_000_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val network = MutableStateFlow(DownloadNetwork.Unmetered)

    private fun runtime(seed: () -> Harness, block: (Harness) -> Unit) = runBlocking {
        val harness = seed()
        try { block(harness) } finally { harness.engine.flush(); scope.cancel() }
    }

    private inner class Harness(records: List<DownloadRecord> = emptyList(), initial: Map<String, ByteArray> = emptyMap()) {
        val files = TrackingFiles(capacity, initial)
        val engine: DownloadEngine

        init {
            this.files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records)))
            val client = HttpClient(MockEngine { request ->
                respond(payload, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, payload.size.toString()))
            }) { configureTransport() }
            engine = DownloadEngine(files, client, network, scope, clock = { now }, retryDelays = listOf(10, 10, 10), saveDelayMillis = 10)
        }

        fun assertStorageMatchesFiles() {
            assertEquals(DownloadStorage(engine.records().sumOf { it.storedBytes }, files.freeBytes()), engine.storage.value)
        }
    }

    private val payload = ByteArray(2_000_000) { (it % 251).toByte() }

    private fun completed(id: String, bytes: Int, watchedAt: Long? = null) = DownloadRecord(id, "p", episode(1),
        state = DownloadState.Completed, bytesDone = bytes.toLong(), bytesTotal = bytes.toLong(), addedAtMillis = 1, watchedAtMillis = watchedAt)

    @Test fun deletingADownloadPublishesTheSpaceItFreed() = runtime({
        val a = completed("a", 4_000_000)
        val b = completed("b", 1_000_000)
        Harness(listOf(a, b), mapOf(a.fileName to ByteArray(4_000_000), b.fileName to ByteArray(1_000_000)))
    }) { harness ->
        harness.assertStorageMatchesFiles()
        assertEquals(capacity - 5_000_000, harness.engine.storage.value.freeBytes)

        harness.engine.delete("a")

        harness.assertStorageMatchesFiles()
        assertEquals(capacity - 1_000_000, harness.engine.storage.value.freeBytes)
    }

    @Test fun deletingSeveralExpiredDownloadsPublishesAllTheSpaceTheyFreed() = runtime({
        val old = now - 2 * 86_400_000L
        val a = completed("a", 2_000_000, watchedAt = old)
        val b = completed("b", 3_000_000, watchedAt = old)
        Harness(listOf(a, b), mapOf(a.fileName to ByteArray(2_000_000), b.fileName to ByteArray(3_000_000)))
    }) { harness ->
        harness.engine.sweep()

        assertTrue(harness.engine.records().isEmpty())
        harness.assertStorageMatchesFiles()
        assertEquals(capacity, harness.engine.storage.value.freeBytes)
    }

    @Test fun replacingAPartialSourcePublishesTheSpaceItFreed() = runtime({
        val partial = DownloadRecord("a", "p", episode(1), state = DownloadState.Queued, bytesDone = 1_500_000, addedAtMillis = 1)
        Harness(listOf(partial), mapOf(partial.fileName to ByteArray(1_500_000)))
    }) { harness ->
        val id = harness.engine.records().single().id
        val file = harness.engine.records().single().fileName

        assertTrue(harness.engine.replaceSource(id, source))

        assertEquals(0L, harness.files.size(file))
        harness.assertStorageMatchesFiles()
        assertEquals(capacity, harness.engine.storage.value.freeBytes)
    }

    @Test fun evictingADownloadToMakeSpacePublishesTheSpaceItFreed() = runBlocking<Unit> {
        val first = completed("a", 2_000_000).copy(source = source, url = "https://media.test/a")
        val settings = DownloadSettings(storageLimitBytes = 3_500_000, deleteWatchedAfterMillis = null).record()
        val files = TrackingFiles(capacity, mapOf(first.fileName to ByteArray(2_000_000)))
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(first), settings)))
        val client = HttpClient(MockEngine { request ->
            respond(payload, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, payload.size.toString()))
        }) { configureTransport() }
        val engine = DownloadEngine(files, client, network, scope, clock = { now }, retryDelays = listOf(10, 10, 10), saveDelayMillis = 10)
        try {
            engine.resolver = DownloadResolver { _, _ -> DownloadResolution(source, "https://media.test/b", emptyMap(), "video/mp4", payload.size.toLong()) }
            val id = engine.enqueue(listOf(DownloadRequest("p", episode(2), "Show"))).single()
            withTimeout(WAIT_TIMEOUT) { engine.items.first { list -> list.any { it.id == id && it.state == DownloadState.Completed } } }
            assertNull(engine.record(first.id))
            assertEquals(1, engine.evictionNotice.value)
            assertEquals(DownloadStorage(engine.records().sumOf { it.storedBytes }, files.freeBytes()), engine.storage.value)
            assertEquals(capacity - payload.size.toLong(), engine.storage.value.freeBytes)
        } finally { engine.flush() }
    }

    private val source = SourceCandidate("s1", "addon", "Show.S01E02.1080p", quality_height = 1080, delivery = "http",
        source_fingerprint = "fp", presentation = SourcePresentation(size_bytes = payload.size.toLong()))

    private fun episode(n: Int) = Card(MediaIdentity("tt1:1:$n", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, n.toLong())),
        provider_id = "catalog", title = "Episode $n", badges = emptyList(), parent_identity = MediaIdentity("tt1", "series", emptyList()))

    private class TrackingFiles(private val capacity: Long, initial: Map<String, ByteArray>) : DownloadFiles {
        private val stored = initial.toMutableMap()
        private var book: String? = null

        override fun size(name: String) = stored[name]?.size?.toLong() ?: 0L
        override fun open(name: String, append: Boolean): DownloadSink {
            if (!append) stored[name] = ByteArray(0)
            return object : DownloadSink {
                override fun write(bytes: ByteArray, count: Int) { stored[name] = (stored[name] ?: ByteArray(0)) + bytes.copyOf(count) }
                override fun close() {}
            }
        }
        override fun write(name: String, bytes: ByteArray) { stored[name] = bytes }
        override fun read(name: String) = stored[name]
        override fun delete(name: String) { stored.remove(name) }
        override fun path(name: String) = "/downloads/$name"
        override fun freeBytes() = capacity - stored.values.sumOf { it.size.toLong() }
        override fun readBook() = book
        override fun writeBook(text: String) { book = text }
    }
}
