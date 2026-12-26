package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headers
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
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
import org.junit.After
import org.junit.Test
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadResolution
import org.viptv.app.downloads.DownloadResolver
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.MatroskaFile
import org.viptv.app.downloads.SOURCE_STOPPED
import org.viptv.app.downloads.downloadId
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class DownloadTransferIntegrityTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val requests = EngineRequests<HttpRequestData>()
    private val payload = ByteArray(300_000) { (it % 251).toByte() }
    private val other = ByteArray(300_000) { ((it * 7 + 3) % 241).toByte() }
    private val card = FakeDownloads.episode(1, 1)
    private val source = SourceCandidate("s1", "addon:torrentio", "Torrentio 1080p", quality_height = 1080,
        source_fingerprint = "fp", presentation = SourcePresentation(provider_name = "Torrentio", size_bytes = payload.size.toLong()))
    private var now = 1_000_000L

    @After fun close() = scope.cancel()

    @Test fun anExpiredLinkResumesAgainstTheServersTotalNotTheClaimedSize() = runBlocking<Unit> {
        val files = partialFiles(payload.copyOf(100_000), serverTotal = payload.size.toLong())
        val engine = engine(files, { DownloadResolution(source, "https://cdn.test/file/2", emptyMap(), "video/mp4", sizeBytes = payload.size + 3L) }) { request ->
            when {
                request.url.encodedPath == "/file/1" -> respond("", HttpStatusCode.Forbidden)
                request.headers[HttpHeaders.Range] == null -> respond(payload, HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentLength, payload.size.toString()))
                else -> respondRange(payload, request.rangeStart()!!, etag = "\"another-node\"")
            }
        }
        val id = recordId()
        val done = engine.awaitState(id, DownloadState.Completed)
        assertEquals(payload.size.toLong(), done.bytesDone)
        assertContentEquals(payload, files.read(done.fileName))
        assertEquals(payload.size.toLong(), done.serverTotal)
        assertEquals("bytes=34464-", requests[1].headers[HttpHeaders.Range])
    }

    @Test fun aDifferentOverlapStartsOverAndCompletes() = runBlocking<Unit> {
        val files = partialFiles(payload.copyOf(100_000))
        val engine = engine(files, { resolution() }) { request ->
            if (request.headers[HttpHeaders.Range] == null) respondWhole(other)
            else respondRange(other, request.rangeStart()!!)
        }
        val id = recordId()
        val done = engine.awaitState(id, DownloadState.Completed)
        assertContentEquals(other, files.read(done.fileName))
        assertEquals("bytes=34464-", requests[0].headers[HttpHeaders.Range])
        assertNull(requests[1].headers[HttpHeaders.Range])
    }

    @Test fun aRangeThatStartsPastWhatIsOnDiskStartsOverAndCompletes() = runBlocking<Unit> {
        val files = partialFiles(payload.copyOf(100_000))
        val engine = engine(files, { resolution() }) { request ->
            if (request.headers[HttpHeaders.Range] == null) respondWhole(payload)
            else respond(payload.copyOfRange(100_005, payload.size), HttpStatusCode.PartialContent,
                headersOf(HttpHeaders.ContentRange, "bytes 100005-${payload.size - 1}/${payload.size}"))
        }
        val id = recordId()
        val done = engine.awaitState(id, DownloadState.Completed)
        assertContentEquals(payload, files.read(done.fileName))
        assertNull(requests[1].headers[HttpHeaders.Range])
    }

    @Test fun aRangeThatStartsEarlierIsAcceptedWhenItMatches() = runBlocking<Unit> {
        val files = partialFiles(payload.copyOf(100_000))
        val engine = engine(files, { resolution() }) { request ->
            if (request.headers[HttpHeaders.Range] == null) respondWhole(payload)
            else respond(payload, HttpStatusCode.PartialContent,
                headersOf(HttpHeaders.ContentRange, "bytes 0-${payload.size - 1}/${payload.size}"))
        }
        val id = recordId()
        val done = engine.awaitState(id, DownloadState.Completed)
        assertContentEquals(payload, files.read(done.fileName))
        assertEquals(1, requests.size)
    }

    @Test fun anotherServerTotalStartsOverAndCompletes() = runBlocking<Unit> {
        val files = partialFiles(payload.copyOf(100_000), serverTotal = payload.size.toLong())
        val longer = ByteArray(360_000) { ((it * 5 + 11) % 239).toByte() }
        val engine = engine(files, { resolution() }) { request ->
            if (request.headers[HttpHeaders.Range] == null) respondWhole(longer)
            else respondRange(longer, request.rangeStart()!!)
        }
        val id = recordId()
        val done = engine.awaitState(id, DownloadState.Completed)
        assertEquals(longer.size.toLong(), done.bytesDone)
        assertContentEquals(longer, files.read(done.fileName))
        assertNull(requests[1].headers[HttpHeaders.Range])
    }

    @Test fun aTwoHundredWithOnlyTheRestAsksAgainWithoutARange() = runBlocking<Unit> {
        val files = partialFiles(payload.copyOf(100_000))
        val rest = payload.copyOfRange(100_000, payload.size)
        val engine = engine(files, { resolution() }) { request ->
            if (request.headers[HttpHeaders.Range] == null) respondWhole(payload)
            else respond(rest, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, rest.size.toString()))
        }
        val id = recordId()
        val done = engine.awaitState(id, DownloadState.Completed)
        assertContentEquals(payload, files.read(done.fileName))
        assertEquals("bytes=34464-", requests[0].headers[HttpHeaders.Range])
        assertNull(requests[1].headers[HttpHeaders.Range])
    }

    @Test fun aTwoHundredWithTheWholeFileStartsFromZero() = runBlocking<Unit> {
        val files = partialFiles(payload.copyOf(100_000))
        val engine = engine(files, { resolution() }) { request ->
            if (request.headers[HttpHeaders.Range] == null) respondWhole(other)
            else respondWhole(other)
        }
        val id = recordId()
        val done = engine.awaitState(id, DownloadState.Completed)
        assertContentEquals(other, files.read(done.fileName))
    }

    @Test fun aDamagedStartOverFailsAndRetryWorks() = runBlocking<Unit> {
        val files = partialFiles(payload.copyOf(100_000))
        var damaged = true
        val engine = engine(files, { DownloadResolution(source, "https://cdn.test/file/2", emptyMap(), "video/mp4", payload.size.toLong()) }) { request ->
            when {
                !damaged && request.headers[HttpHeaders.Range] == null -> respondWhole(other)
                !damaged -> respondRange(other, request.rangeStart()!!)
                request.headers[HttpHeaders.Range] == null -> respond(other.copyOfRange(5, other.size), HttpStatusCode.PartialContent,
                    headersOf(HttpHeaders.ContentRange, "bytes 5-${other.size - 1}/${other.size}"))
                else -> respondRange(other, request.rangeStart()!!)
            }
        }
        val id = recordId()
        val failed = engine.awaitState(id, DownloadState.Failed)
        assertEquals(SOURCE_STOPPED, failed.failure)
        assertEquals(0L, failed.bytesDone)
        assertNull(files.read(failed.fileName))
        damaged = false
        engine.resume(id)
        val done = engine.awaitState(id, DownloadState.Completed)
        assertContentEquals(other, files.read(done.fileName))
        assertNull(requests[2].headers[HttpHeaders.Range])
    }

    @Test fun aProcessDeathBeforeTheRestartKeepsNoStaleBytes() = runBlocking<Unit> {
        val files = MemoryDownloadFiles()
        val stale = seededRecord(bytesDone = 100_000, serverTotal = payload.size.toLong())
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(stale))))
        val engine = engine(files, { resolution() }) { request ->
            if (request.headers[HttpHeaders.Range] == null) respondWhole(other)
            else respondRange(other, request.rangeStart()!!)
        }
        val id = stale.id
        val done = engine.awaitState(id, DownloadState.Completed)
        assertContentEquals(other, files.read(done.fileName))
        assertNull(requests[0].headers[HttpHeaders.Range])
    }

    @Test fun allBytesOnDiskAfterAProcessDeathCompleteWithoutAnotherRequest() = runBlocking<Unit> {
        val files = MemoryDownloadFiles()
        val record = seededRecord(bytesDone = payload.size.toLong(), serverTotal = payload.size.toLong())
        files.write(record.fileName, payload)
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(record))))
        val kept = files.stored.getValue(record.fileName)
        val engine = engine(files, { resolution() }) { request ->
            if (request.headers[HttpHeaders.Range] == null) respondWhole(payload)
            else respondRange(payload, request.rangeStart()!!)
        }
        val done = engine.awaitState(record.id, DownloadState.Completed)
        assertEquals(1, requests.size)
        assertEquals("bytes=${payload.size - 64 * 1024}-", requests[0].headers[HttpHeaders.Range])
        assertSame(kept, files.stored[done.fileName], "no byte written")
        assertContentEquals(payload, files.read(done.fileName))
    }

    @Test fun allBytesOnDiskWithADifferentOverlapStartsOverAndCompletes() = runBlocking<Unit> {
        val files = MemoryDownloadFiles()
        val record = seededRecord(bytesDone = payload.size.toLong(), serverTotal = payload.size.toLong())
        files.write(record.fileName, payload)
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(record))))
        val engine = engine(files, { resolution() }) { request ->
            if (request.headers[HttpHeaders.Range] == null) respondWhole(other)
            else respondRange(other, request.rangeStart()!!)
        }
        val done = engine.awaitState(record.id, DownloadState.Completed)
        assertContentEquals(other, files.read(done.fileName))
        assertEquals("bytes=${payload.size - 64 * 1024}-", requests[0].headers[HttpHeaders.Range])
        assertNull(requests[1].headers[HttpHeaders.Range])
    }

    @Test fun aNoRangeAnswerCoveringWhatIsOnDiskFinishesWithoutWriting() = runBlocking<Unit> {
        val files = MemoryDownloadFiles()
        val half = payload.copyOf(100_000)
        val record = seededRecord(bytesDone = half.size.toLong(), serverTotal = half.size.toLong())
        files.write(record.fileName, half)
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(record))))
        val kept = files.stored.getValue(record.fileName)
        val engine = engine(files, { resolution() }) { request ->
            if (request.headers[HttpHeaders.Range] == null) respond(half, HttpStatusCode.PartialContent,
                headersOf(HttpHeaders.ContentRange, "bytes 0-${half.size - 1}/${half.size}"))
            else respond(half, HttpStatusCode.PartialContent, headersOf(HttpHeaders.ContentType, "video/mp4"))
        }
        val done = engine.awaitState(record.id, DownloadState.Completed)
        assertEquals(2, requests.size)
        assertNull(requests[1].headers[HttpHeaders.Range])
        assertSame(kept, files.stored[done.fileName], "no byte written")
        assertContentEquals(half, files.read(done.fileName))
    }

    @Test fun aServerThatKeepsAnsweringTheSamePartStopsAfterOneContinue() = runBlocking<Unit> {
        val files = partialFiles(payload.copyOf(100_000))
        val engine = engine(files, { resolution() }) { request ->
            if (request.headers[HttpHeaders.Range] == null) respondWhole(payload)
            else respond(payload.copyOfRange(0, 100_000), HttpStatusCode.PartialContent,
                headersOf(HttpHeaders.ContentRange, "bytes 0-99999/${payload.size}"))
        }
        val id = recordId()
        val done = engine.awaitState(id, DownloadState.Completed)
        assertContentEquals(payload, files.read(done.fileName))
        assertEquals(3, requests.size)
        assertEquals("bytes=34464-", requests[0].headers[HttpHeaders.Range])
        assertEquals("bytes=100000-", requests[1].headers[HttpHeaders.Range])
        assertNull(requests[2].headers[HttpHeaders.Range])
    }

    @Test fun aFragmentedMp4WithMoreThan256BoxesCompletes() = runBlocking<Unit> {
        val file = mp4Box("ftyp", ByteArray(8)) + mp4Box("moov", ByteArray(8)) +
            (1..260).fold(ByteArray(0)) { acc, _ -> acc + mp4Box("free", ByteArray(4)) } + mp4Box("mdat", ByteArray(1000))
        val files = MemoryDownloadFiles()
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(seededRecord(bytesDone = 0, serverTotal = null)))))
        val engine = engine(files, { resolution() }) { respondRaw(file) }
        val id = recordId()
        val done = engine.awaitState(id, DownloadState.Completed)
        assertContentEquals(file, files.read(done.fileName))
    }

    @Test fun trailingBytesAfterAMatroskaSegmentComplete() = runBlocking<Unit> {
        val file = sizedMatroska(1000) + ByteArray(200) { (it + 1).toByte() }
        val files = MemoryDownloadFiles()
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(seededRecord(bytesDone = 0, serverTotal = null)))))
        val engine = engine(files, { resolution() }) { respondRaw(file) }
        val id = recordId()
        val done = engine.awaitState(id, DownloadState.Completed)
        assertContentEquals(file, files.read(done.fileName))
    }

    @Test fun anUnknownEndCompletes() = runBlocking<Unit> {
        val files = MemoryDownloadFiles()
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(seededRecord(bytesDone = 0, serverTotal = null)))))
        val engine = engine(files, { resolution() }) { respondRaw(payload) }
        val id = recordId()
        val done = engine.awaitState(id, DownloadState.Completed)
        assertContentEquals(payload, files.read(done.fileName))
    }

    @Test fun anMp4WithoutMoovIsDamaged() = runBlocking<Unit> {
        val file = mp4Box("ftyp", ByteArray(8)) + mp4Box("mdat", ByteArray(1000))
        val files = MemoryDownloadFiles()
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(seededRecord(bytesDone = 0, serverTotal = null)))))
        val engine = engine(files, { resolution() }) { respondRaw(file) }
        val id = recordId()
        val failed = engine.awaitState(id, DownloadState.Failed)
        assertEquals(SOURCE_STOPPED, failed.failure)
        assertEquals(0L, failed.bytesDone)
        assertNull(files.read(failed.fileName))
    }

    @Test fun anEarlyEndOfAMatroskaFileIsDamaged() = runBlocking<Unit> {
        val file = sizedMatroska(1000)
        val files = MemoryDownloadFiles()
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(seededRecord(bytesDone = 0, serverTotal = null)))))
        val engine = engine(files, { resolution() }) { respondRaw(file.copyOf(600)) }
        val id = recordId()
        val failed = engine.awaitState(id, DownloadState.Failed)
        assertEquals(SOURCE_STOPPED, failed.failure)
        assertEquals(0L, failed.bytesDone)
        assertNull(files.read(failed.fileName))
    }

    private fun recordId() = downloadId("p", card)

    private fun resolution() = DownloadResolution(source, "https://cdn.test/file/1", emptyMap(), "video/mp4", payload.size.toLong())

    private fun seededRecord(bytesDone: Long, serverTotal: Long?) = DownloadRecord(
        id = recordId(), profileId = "p", card = card, seriesTitle = "Show", state = DownloadState.Queued, bytesDone = bytesDone,
        bytesTotal = serverTotal, source = source, pinned = true, url = "https://cdn.test/file/1", addedAtMillis = 1,
        serverTotal = serverTotal)

    private fun partialFiles(prefix: ByteArray, serverTotal: Long? = payload.size.toLong()): MemoryDownloadFiles {
        val files = MemoryDownloadFiles()
        val record = seededRecord(prefix.size.toLong(), serverTotal)
        files.write(record.fileName, prefix)
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(record))))
        return files
    }

    private fun engine(files: MemoryDownloadFiles, resolve: () -> DownloadResolution,
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> io.ktor.client.request.HttpResponseData): DownloadEngine {
        val client = HttpClient(MockEngine { request -> requests += request; handler(request) })
        return DownloadEngine(files, client, MutableStateFlow(DownloadNetwork.Unmetered), scope, clock = { now },
            retryDelays = listOf(10, 10, 10), saveDelayMillis = 10).also {
            it.resolver = DownloadResolver { _, _ -> resolve() }
        }
    }

    private suspend fun DownloadEngine.awaitState(id: String, state: DownloadState): DownloadRecord {
        withTimeout(WAIT_TIMEOUT) { items.first { list -> list.any { it.id == id && it.state == state } } }
        return record(id) ?: error("no record $id")
    }

    private fun HttpRequestData.rangeStart(): Int? =
        headers[HttpHeaders.Range]?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull()

    private fun MockRequestHandleScope.respondWhole(bytes: ByteArray) =
        respond(bytes, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, bytes.size.toString()))

    private fun MockRequestHandleScope.respondRange(bytes: ByteArray, start: Int, etag: String? = null) =
        respond(bytes.copyOfRange(start, bytes.size), HttpStatusCode.PartialContent, headers {
            append(HttpHeaders.ContentRange, "bytes $start-${bytes.size - 1}/${bytes.size}")
            if (etag != null) append(HttpHeaders.ETag, etag)
        })

    private fun MockRequestHandleScope.respondRaw(bytes: ByteArray) =
        respond(ByteReadChannel(bytes), HttpStatusCode.OK, headers { })

    private fun mp4Box(type: String, content: ByteArray): ByteArray {
        val size = 8 + content.size
        return byteArrayOf((size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte()) +
            type.encodeToByteArray() + content
    }

    private fun sizedMatroska(media: Int): ByteArray {
        val content = MatroskaFile.element("1F43B675", ByteArray(media))
        val size = byteArrayOf(0x01) + ByteArray(7) { (content.size.toLong() ushr (8 * (6 - it))).toByte() }
        return MatroskaFile.EBML + MatroskaFile.hex("18538067") + size + content
    }
}
