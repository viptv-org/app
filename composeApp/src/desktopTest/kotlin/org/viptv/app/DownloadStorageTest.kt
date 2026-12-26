package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.MutableStateFlow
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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadStorageTest {
    private val capacity = 10L shl 30
    private val now = 1_000_000_000L
    private val network = MutableStateFlow(DownloadNetwork.Unmetered)

    private fun runtime(seed: (ControllerClock) -> Harness, block: (Harness) -> Unit) = ControllerClock().use { clock ->
        val harness = seed(clock)
        try { block(harness) } finally { harness.engine.flush() }
    }

    private inner class Harness(clock: ControllerClock, records: List<DownloadRecord> = emptyList(), initial: Map<String, ByteArray> = emptyMap()) {
        val files = TrackingFiles(capacity, initial)
        val engine: DownloadEngine

        init {
            this.files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records)))
            val client = HttpClient(MockEngine { request ->
                respond(payload, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, payload.size.toString()))
            }) { configureTransport() }
            engine = DownloadEngine(files, client, network, clock.scope, clock = { now }, retryDelays = listOf(10, 10, 10), saveDelayMillis = 10)
        }

        fun assertStorageMatchesFiles() {
            assertEquals(DownloadStorage(engine.records().sumOf { it.storedBytes }, files.freeBytes()), engine.storage.value)
        }
    }

    private val payload = ByteArray(2_000_000) { (it % 251).toByte() }

    private fun completed(id: String, bytes: Int, watchedAt: Long? = null) = DownloadRecord(id, "p", episode(1),
        state = DownloadState.Completed, bytesDone = bytes.toLong(), bytesTotal = bytes.toLong(), addedAtMillis = 1, watchedAtMillis = watchedAt)

    @Test fun deletingADownloadPublishesTheSpaceItFreed() = runtime({ clock ->
        val a = completed("a", 4_000_000)
        val b = completed("b", 1_000_000)
        Harness(clock, listOf(a, b), mapOf(a.fileName to ByteArray(4_000_000), b.fileName to ByteArray(1_000_000)))
    }) { harness ->
        harness.assertStorageMatchesFiles()
        assertEquals(capacity - 5_000_000, harness.engine.storage.value.freeBytes)

        harness.engine.delete("a")

        harness.assertStorageMatchesFiles()
        assertEquals(capacity - 1_000_000, harness.engine.storage.value.freeBytes)
    }

    @Test fun deletingSeveralExpiredDownloadsPublishesAllTheSpaceTheyFreed() = runtime({ clock ->
        val old = now - 2 * 86_400_000L
        val a = completed("a", 2_000_000, watchedAt = old)
        val b = completed("b", 3_000_000, watchedAt = old)
        Harness(clock, listOf(a, b), mapOf(a.fileName to ByteArray(2_000_000), b.fileName to ByteArray(3_000_000)))
    }) { harness ->
        harness.engine.sweep()

        assertTrue(harness.engine.records().isEmpty())
        harness.assertStorageMatchesFiles()
        assertEquals(capacity, harness.engine.storage.value.freeBytes)
    }

    @Test fun replacingAPartialSourcePublishesTheSpaceItFreed() = runtime({ clock ->
        val partial = DownloadRecord("a", "p", episode(1), state = DownloadState.Queued, bytesDone = 1_500_000, addedAtMillis = 1)
        Harness(clock, listOf(partial), mapOf(partial.fileName to ByteArray(1_500_000)))
    }) { harness ->
        val id = harness.engine.records().single().id
        val file = harness.engine.records().single().fileName

        assertTrue(harness.engine.replaceSource(id, source))

        assertEquals(0L, harness.files.size(file))
        harness.assertStorageMatchesFiles()
        assertEquals(capacity, harness.engine.storage.value.freeBytes)
    }

    @Test fun evictingADownloadToMakeSpacePublishesTheSpaceItFreed() = ControllerClock().use { clock ->
        val first = completed("a", 2_000_000).copy(source = source, url = "https://media.test/a")
        val settings = DownloadSettings(storageLimitBytes = 3_500_000, deleteWatchedAfterMillis = null).record()
        val files = TrackingFiles(capacity, mapOf(first.fileName to ByteArray(2_000_000)))
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(first), settings)))
        val client = clock.server { request ->
            respond(payload, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, payload.size.toString()))
        }
        val engine = DownloadEngine(files, client, network, clock.scope, clock = { now }, retryDelays = listOf(10, 10, 10), saveDelayMillis = 10)
        try {
            engine.resolver = DownloadResolver { _, _ -> DownloadResolution(source, "https://media.test/b", emptyMap(), "video/mp4", payload.size.toLong()) }
            val id = engine.enqueue(listOf(DownloadRequest("p", episode(2), "Show"))).single()
            clock.until("the completed replacement") { engine.items.value.any { it.id == id && it.state == DownloadState.Completed } }
            assertNull(engine.record(first.id))
            assertEquals(1, engine.evictionNotice.value)
            assertEquals(DownloadStorage(engine.records().sumOf { it.storedBytes }, files.freeBytes()), engine.storage.value)
            assertEquals(capacity - payload.size.toLong(), engine.storage.value.freeBytes)
        } finally { engine.flush() }
    }

    private fun downloadsAgain(status: HttpStatusCode, from: SourceCandidate? = source, ask: (DownloadEngine) -> Unit = { it.downloadAgain("a") },
        test: (DownloadEngine, TrackingFiles, ControllerClock) -> Unit) = ControllerClock().use { clock ->
        val cut = completed("a", 1_500_000).copy(source = from, positionMillis = 500_000, keep = true, endsAtMillis = 750_000, rejected = listOf(source))
        val files = TrackingFiles(capacity, mapOf(cut.fileName to ByteArray(1_500_000)))
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(cut))))
        val client = clock.server { respond(payload, status, headersOf(HttpHeaders.ContentLength, payload.size.toString())) }
        val engine = DownloadEngine(files, client, network, clock.scope, clock = { now }, retryDelays = listOf(10, 10, 10), saveDelayMillis = 10)
        engine.resolver = DownloadResolver { record, _ ->
            assertEquals(from, record.source)
            assertEquals(from != null, record.pinned)
            if (from == null) assertTrue(record.rejected.isEmpty(), "every source may be tried again")
            DownloadResolution(source, "https://media.test/again", emptyMap(), "video/mp4", payload.size.toLong())
        }
        try {
            ask(engine)
            assertEquals(1_500_000, files.size(cut.fileName), "the file on the device stays while the new one is fetched")
            clock.until("the end of the new download") { engine.record("a")!!.let { it.state == DownloadState.Completed && it.previous == null } }
            test(engine, files, clock)
            val after = engine.record("a")!!
            assertEquals(500_000, after.positionMillis)
            assertTrue(after.keep)
            assertEquals(1, engine.records().size)
        } finally { engine.flush() }
    }

    @Test fun downloadingACutFileAgainReplacesItOnceItIsComplete() = downloadsAgain(HttpStatusCode.OK) { engine, files, _ ->
        val after = engine.record("a")!!
        assertNull(after.endsAtMillis)
        assertNull(after.failure)
        assertEquals(payload.size.toLong(), files.size(after.fileName))
        assertEquals(capacity - payload.size, files.freeBytes(), "the cut file is gone")
    }

    @Test fun aCutFileStaysWhenItCannotBeDownloadedAgain() = downloadsAgain(HttpStatusCode.Forbidden) { engine, files, _ ->
        val after = engine.record("a")!!
        assertEquals(750_000, after.endsAtMillis)
        assertTrue(after.failure!!.startsWith("Couldn't download again: "), "${after.failure}")
        assertEquals(1_500_000, files.size(after.fileName))
    }

    @Test fun pickingTheSameReleaseFetchesACutFileAgain() =
        downloadsAgain(HttpStatusCode.OK, ask = { assertTrue(it.replaceSource("a", source)) }) { engine, files, _ ->
            val after = engine.record("a")!!
            assertNull(after.endsAtMillis)
            assertEquals(payload.size.toLong(), files.size(after.fileName))
        }

    @Test fun pickingTheSameReleaseKeepsACutFileWhenItCannotBeFetched() =
        downloadsAgain(HttpStatusCode.Forbidden, ask = { assertTrue(it.replaceSource("a", source)) }) { engine, files, _ ->
            val after = engine.record("a")!!
            assertEquals(750_000, after.endsAtMillis)
            assertTrue(after.failure!!.startsWith("Couldn't download again: "), "${after.failure}")
            assertEquals(1_500_000, files.size(after.fileName))
        }

    @Test fun aCutFileWithoutASavedSourceLooksForOne() = downloadsAgain(HttpStatusCode.OK, from = null) { engine, files, _ ->
        val after = engine.record("a")!!
        assertEquals(source, after.source)
        assertNull(after.endsAtMillis)
        assertEquals(payload.size.toLong(), files.size(after.fileName))
    }

    @Test fun pickingTheSameReleaseLeavesAWholeFileAlone() = runtime({ clock ->
        val whole = completed("a", 1_500_000).copy(source = source)
        Harness(clock, listOf(whole), mapOf(whole.fileName to ByteArray(1_500_000)))
    }) { harness ->
        val before = harness.engine.record("a")
        assertFalse(harness.engine.replaceSource("a", source))
        assertEquals(before, harness.engine.record("a"))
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
