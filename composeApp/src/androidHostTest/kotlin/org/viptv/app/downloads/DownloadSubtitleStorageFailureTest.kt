package org.viptv.app.downloads

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.IOException
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.io.path.exists
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Test
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import org.viptv.engine.wire.SubtitleCandidate
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DownloadSubtitleStorageFailureTest {
    private val turns = StandardTestDispatcher()
    private val crashes = mutableListOf<Throwable>()
    private val scope = CoroutineScope(SupervisorJob() + turns + CoroutineExceptionHandler { _, error -> crashes += error })
    private val files = FailingFiles()
    private var asks = 0
    private val id = downloadId("p", episode(1))

    @After fun close() = scope.cancel()

    @Test fun aSubtitleThatCannotBeStoredLeavesTheDownloadPlayableAndAsksAgainLater() {
        val engine = engine()
        engine.enqueue(listOf(DownloadRequest("p", episode(1), "Show")))
        run(3_000)
        val done = engine.record(id)!!
        assertEquals(DownloadState.Completed, done.state)
        assertEquals(1, asks)
        assertTrue(done.subtitles.isEmpty())
        assertFalse(done.subtitlesFetched)
        assertTrue(crashes.isEmpty(), "A failed subtitle write did not crash: $crashes")
        assertNotNull(engine.localFile(id))
        assertEquals(PAYLOAD.toLong(), files.size(done.fileName))
        assertTrue(files.names().none { it.endsWith(".sub") }, "No half-written subtitle is left behind")

        run(300_000)
        assertEquals(1, asks, "The engine does not keep asking while storage stays full")

        files.failWrites = { _, _ -> false }
        engine.wakeUp()
        run(3_000)
        val stored = engine.record(id)!!
        assertEquals(2, asks)
        assertEquals(listOf("en"), stored.subtitles.map { it.language })
        assertTrue(stored.subtitlesFetched)
        assertTrue(files.names().any { it.endsWith(".sub") })
        assertTrue(files.names().none { it.endsWith(".tmp") })
    }

    @Test fun aFailedRewriteKeepsASubtitleAlreadyStored() {
        var failA = false
        files.failWrites = { _, bytes ->
            when (bytes.decodeToString()) {
                "A" -> failA
                "B" -> true
                else -> false
            }
        }
        val engine = engine {
            FetchedSubtitles(listOf(
                SubtitleCandidate("os-en", "opensubtitles", "en", "English") to "A".encodeToByteArray(),
                SubtitleCandidate("os-fr", "opensubtitles", "fr", "French") to "B".encodeToByteArray(),
            ))
        }
        engine.enqueue(listOf(DownloadRequest("p", episode(1), "Show")))
        run(3_000)
        val first = engine.record(id)!!
        assertEquals(listOf("en"), first.subtitles.map { it.language }, "A was stored before B failed")
        assertFalse(first.subtitlesFetched)
        assertContentEquals("A".encodeToByteArray(), engine.subtitleBytes(id, "os-en"))

        failA = true
        engine.wakeUp()
        run(3_000)
        val retried = engine.record(id)!!
        assertFalse(retried.subtitlesFetched)
        assertEquals(listOf("en"), retried.subtitles.map { it.language })
        assertContentEquals("A".encodeToByteArray(), engine.subtitleBytes(id, "os-en"),
            "A good stored subtitle survives a failed rewrite")
        assertTrue(crashes.isEmpty())
    }

    @Test fun aFailedFileWriteKeepsTheOldFileAndLeavesNoTempFile() {
        val directory = createTempDirectory("viptv-download-files")
        try {
            val files = FileDownloadFiles(directory.toFile())
            files.write("subtitle.sub", "old".encodeToByteArray())
            Files.createDirectories(directory.resolve("subtitle.sub.tmp"))
            assertFailsWith<IOException> { files.write("subtitle.sub", "new".encodeToByteArray()) }
            assertContentEquals("old".encodeToByteArray(), files.read("subtitle.sub"))
            assertFalse(directory.resolve("subtitle.sub.tmp").exists(), "No .tmp file is left behind")
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    private fun run(millis: Long) {
        turns.scheduler.advanceTimeBy(millis)
        turns.scheduler.runCurrent()
    }

    private fun engine(answer: suspend () -> FetchedSubtitles = ::english): DownloadEngine {
        val client = HttpClient(MockEngine) {
            engine {
                dispatcher = turns
                addHandler {
                    respond(ByteArray(PAYLOAD), HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "$PAYLOAD"))
                }
            }
        }
        return DownloadEngine(files, client, MutableStateFlow(DownloadNetwork.Unmetered), scope).also { engine ->
            engine.resolver = DownloadResolver { _, _ ->
                DownloadResolution(source, "https://media.test/video", emptyMap(), "video/mp4", PAYLOAD.toLong())
            }
            engine.subtitleFetcher = object : DownloadSubtitleFetcher {
                override fun accepts(profileId: String) = true
                override suspend fun fetch(record: DownloadRecord): FetchedSubtitles {
                    asks++
                    return answer()
                }
            }
        }
    }

    private fun english() = FetchedSubtitles(listOf(SubtitleCandidate("os-en", "opensubtitles", "en", "English") to
        "1\n00:00:01,000 --> 00:00:02,000\nHi".encodeToByteArray()))

    private fun episode(n: Long) = Card(MediaIdentity("tt1:1:$n", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, n)),
        provider_id = "catalog", title = "Episode $n", badges = emptyList(), parent_identity = MediaIdentity("tt1", "series", emptyList()))

    private val source = SourceCandidate("s1", "addon", "Show.S01E01.1080p", quality_height = 1080, delivery = "http",
        source_fingerprint = "fp", presentation = SourcePresentation(size_bytes = PAYLOAD.toLong()))

    private class FailingFiles : DownloadFiles {
        private val stored = mutableMapOf<String, ByteArray>()
        private var book: String? = null
        var failWrites: (String, ByteArray) -> Boolean = { _, _ -> true }

        override fun size(name: String): Long = stored[name]?.size?.toLong() ?: 0L

        override fun open(name: String, append: Boolean): DownloadSink {
            if (!append) stored[name] = ByteArray(0)
            return object : DownloadSink {
                override fun write(bytes: ByteArray, count: Int) {
                    stored[name] = (stored[name] ?: ByteArray(0)) + bytes.copyOf(count)
                }
                override fun close() {}
            }
        }

        override fun write(name: String, bytes: ByteArray) {
            if (failWrites(name, bytes)) throw IOException("No space left on device")
            stored[name] = bytes
        }

        override fun read(name: String): ByteArray? = stored[name]
        override fun delete(name: String) { stored.remove(name) }
        override fun path(name: String) = "/downloads/$name"
        override fun freeBytes() = 1L shl 40
        override fun readBook() = book
        override fun writeBook(text: String) { book = text }
        fun names(): Set<String> = stored.keys.toSet()
    }

    private companion object { const val PAYLOAD = 20_000 }
}
