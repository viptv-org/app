package org.viptv.app.downloads

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Test
import org.viptv.app.RecordedList
import org.viptv.app.awaitState
import org.viptv.app.connection.ProfilePreferences
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import org.viptv.engine.wire.SubtitleCandidate
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadReplacementTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val profile = ProfilePreferences(preferred_audio_language = "en", preferred_subtitle_language = "en", subtitle_mode = "foreign")
    private val requests = RecordedList<String>()
    private val passed = RecordedList<String>()
    private val rejected = RecordedList<String>()
    private val files = MemoryFiles()
    @Volatile private var clip: String? = null
    @Volatile private var goodFile = CompletableDeferred(Unit)
    private val id = downloadId("p", episode(1))

    private val chinese = release("chinese", 'c')
    private val french = release("french", 'f')
    private val spanish = release("spanish", 's')
    private val good = release("good", 'g')
    private val english = release("english", 'e')
    private val untagged = release("untagged", 'u')
    private val names = mapOf('c' to "chi", 'f' to "fre", 's' to "spa", 'g' to "eng", 'e' to "eng", 'u' to null)

    @After fun close() = scope.cancel()

    @Test fun aFileWithOnlyChineseSubtitlesStaysPlayableUntilItsReplacementIsDone() = runBlocking<Unit> {
        goodFile = CompletableDeferred()
        val engine = engine(listOf(chinese, good))
        engine.enqueue(listOf(request()))
        awaitState(what = "the replacement started") { requests.contains("good") }
        val first = engine.record(id)!!
        assertEquals("chinese", first.source?.id)
        assertEquals('c'.code.toByte(), files.bytes(engine.localFile(id)!!.substringAfterLast('/')).first())
        assertTrue(engine.items.value.single().replacing)
        assertEquals("en", missingSubtitles(engine.items.value.single(), profile))
        goodFile.complete(Unit)
        awaitState(what = "the replacement took over") { engine.record(id)?.source?.id == "good" }
        awaitState(what = "the old file removed") { files.size(first.fileName) == 0L }
        val done = engine.items.value.single()
        assertEquals(DownloadState.Completed to false, done.state to done.replacing)
        assertNull(missingSubtitles(done, profile))
        assertEquals('g'.code.toByte(), files.bytes(engine.localFile(id)!!.substringAfterLast('/')).first())
        awaitState(what = "the good release remembered") { passed.toList() == listOf("good") }
        assertEquals(listOf("chinese"), rejected.toList())
        assertEquals(listOf("chinese"), engine.record(id)!!.unfit.map { it.id })
        assertEquals(done.bytesDone, engine.storage.value.usedBytes)
    }

    @Test fun afterTwoReplacementsThatFailTheFirstFileStays() = runBlocking<Unit> {
        val engine = engine(listOf(chinese, french, spanish, good))
        engine.enqueue(listOf(request()))
        awaitState(what = "both replacements tried") { rejected.size == 3 }
        val item = engine.items.value.single()
        assertEquals("chinese", engine.record(id)!!.source?.id)
        assertEquals(DownloadState.Completed to false, item.state to item.replacing)
        assertEquals("en", missingSubtitles(item, profile))
        assertEquals(listOf("chinese", "french", "spanish"), requests.toList())
        assertEquals(item.bytesDone, engine.storage.value.usedBytes)
        assertTrue(passed.isEmpty())
    }

    @Test fun withNoOtherSourceTheFirstFileStays() = runBlocking<Unit> {
        val engine = engine(listOf(chinese))
        engine.enqueue(listOf(request()))
        awaitState(what = "the search gave up") { rejected.size == 1 && engine.items.value.single().let { it.state == DownloadState.Completed && !it.replacing } }
        assertEquals("en", missingSubtitles(engine.items.value.single(), profile))
        assertTrue(files.size(engine.record(id)!!.fileName) > 0)
    }

    @Test fun aSourceThePersonPickedIsNeverReplaced() = runBlocking<Unit> {
        val engine = engine(listOf(chinese, good))
        engine.enqueue(listOf(DownloadRequest("p", episode(1), "Show", source = chinese), DownloadRequest("p", episode(2), "Show", release = chinese)))
        awaitState(what = "both checked") { rejected.size == 2 }
        assertEquals(listOf("chinese", "chinese"), requests.toList())
        assertEquals(listOf(0, 0), engine.records().map { it.replacements })
        assertEquals(listOf("en", "en"), engine.items.value.map { missingSubtitles(it, profile) })
        assertTrue(engine.records().all { it.unfit.isEmpty() && !it.unchecked })
        assertTrue(passed.isEmpty())
    }

    @Test fun addOnSubtitlesInTheWantedLanguageKeepTheFile() = runBlocking<Unit> {
        val engine = engine(listOf(chinese, good), addOn = "en")
        engine.enqueue(listOf(request()))
        awaitState(what = "the release remembered") { passed.toList() == listOf("chinese") }
        assertEquals(listOf("chinese"), requests.toList())
        assertNull(missingSubtitles(engine.items.value.single(), profile))
    }

    @Test fun aTrackWithoutALanguageKeepsTheFile() = runBlocking<Unit> {
        val engine = engine(listOf(untagged, good))
        engine.enqueue(listOf(request()))
        awaitState(what = "the release remembered") { passed.toList() == listOf("untagged") }
        assertEquals(listOf("untagged"), requests.toList())
        assertNull(missingSubtitles(engine.items.value.single(), profile))
    }

    @Test fun anEarlierDownloadShowsTheMessageAndIsLeftAlone() = runBlocking<Unit> {
        val old = DownloadRecord(id, "p", episode(1), state = DownloadState.Completed, bytesDone = 10, bytesTotal = 10, addedAtMillis = 1,
            source = chinese, subtitlesFetched = true, tracks = listOf(DownloadTrack("audio", "jpn", null, true)))
        files.write(old.fileName, ByteArray(10) { 'c'.code.toByte() })
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(old))))
        val engine = engine(listOf(good))
        awaitState(what = "the tracks read again") { missingSubtitles(engine.items.value.single(), profile) == "en" }
        engine.checkPending()
        assertEquals(0, engine.record(id)!!.replacements)
        assertTrue(requests.isEmpty() && rejected.isEmpty())
        assertEquals(10L, files.size(old.fileName))
    }

    @Test fun aReplacementOverTheDataLimitIsSkipped() = runBlocking<Unit> {
        val engine = engine(listOf(chinese, good, french), sizes = mapOf("good" to MAX_REPLACEMENT_BYTES + 1))
        engine.enqueue(listOf(request()))
        awaitState(what = "both replacements tried") { rejected.size == 2 }
        assertEquals(listOf("chinese", "french"), requests.toList())
        assertEquals("chinese", engine.record(id)!!.source?.id)
    }

    @Test fun aReplacementNeverRemovesAnotherDownload() = runBlocking<Unit> {
        val engine = engine(listOf(good))
        val other = engine.enqueue(listOf(DownloadRequest("p", episode(2), "Show"))).single()
        awaitState(what = "the other download saved") { engine.record(other)?.let { it.state == DownloadState.Completed && !it.unchecked } == true }
        engine.updateSettings(engine.settings.value.copy(storageLimitBytes = PAYLOAD * 2L))
        engine.resolver = resolver(listOf(chinese, good))
        engine.enqueue(listOf(request()))
        awaitState(what = "the search gave up") { "chinese" in rejected && engine.items.value.firstOrNull { it.id == id }?.let { it.state == DownloadState.Completed && !it.replacing } == true }
        assertEquals(setOf(id, other), engine.records().map { it.id }.toSet())
        assertEquals("chinese", engine.record(id)!!.source?.id)
        assertEquals(0, engine.evictionNotice.value)
    }

    @Test fun aFileIsNotSwappedWhileItPlays() = runBlocking<Unit> {
        goodFile = CompletableDeferred()
        val engine = engine(listOf(chinese, good))
        engine.enqueue(listOf(request()))
        awaitState(what = "the replacement started") { requests.contains("good") }
        val first = engine.record(id)!!.fileName
        engine.playing(id)
        goodFile.complete(Unit)
        awaitState(what = "the replacement checked") { engine.record("$id#1")?.let { it.probed && it.subtitlesFetched } == true }
        engine.checkPending()
        assertEquals(first, engine.record(id)!!.fileName)
        assertTrue(files.size(first) > 0)
        engine.playing(null)
        awaitState(what = "the replacement took over") { engine.record(id)?.source?.id == "good" && files.size(first) == 0L }
    }

    @Test fun deletingOrChangingTheSourceEndsTheReplacement() = runBlocking<Unit> {
        goodFile = CompletableDeferred()
        val engine = engine(listOf(chinese, good))
        engine.enqueue(listOf(request()))
        awaitState(what = "the replacement started") { requests.contains("good") }
        engine.replaceSource(id, french)
        awaitState(what = "the chosen source saved") { engine.record(id)?.let { it.source?.id == "french" && it.state == DownloadState.Completed && !it.unchecked } == true }
        assertEquals(PAYLOAD.toLong(), engine.storage.value.usedBytes)
        assertEquals("french", engine.record(id)!!.source?.id)

        engine.delete(id)
        engine.enqueue(listOf(request()))
        awaitState(what = "the next replacement started") { requests.count { it == "good" } == 2 }
        engine.delete(id)
        awaitState(what = "nothing left") { engine.records().isEmpty() && engine.storage.value.usedBytes == 0L }
    }

    @Test fun aPreparationClipIsNotAReplacement() = runBlocking<Unit> {
        clip = "good"
        val engine = engine(listOf(chinese, good, english))
        engine.enqueue(listOf(request()))
        awaitState(what = "the next replacement took over") { engine.record(id)?.source?.id == "english" }
        assertEquals(listOf("chinese", "good", "english"), requests.toList())
        assertEquals(listOf("chinese"), rejected.toList())
        awaitState(what = "the old file removed") { files.size(downloadFileName(id, 0)) == 0L }
        assertEquals(PAYLOAD.toLong(), engine.storage.value.usedBytes)
    }

    @Test fun aReplacementContinuesAfterARestart() = runBlocking<Unit> {
        goodFile = CompletableDeferred()
        val before = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = engine(listOf(chinese, good), owner = before)
        engine.enqueue(listOf(request()))
        awaitState(what = "the replacement started") { requests.contains("good") }
        engine.flush()
        before.cancel()
        goodFile = CompletableDeferred()
        val later = engine(listOf(chinese, good))
        awaitState(what = "the restarted replacement asked for good") { requests.count { it == "good" } == 2 }
        assertEquals("chinese", later.record(id)!!.source?.id)
        assertEquals(DownloadState.Completed, later.items.value.single().state)
        goodFile.complete(Unit)
        awaitState(what = "the replacement took over") { later.record(id)?.source?.id == "good" }
    }

    private fun engine(releases: List<SourceCandidate>, addOn: String? = null, sizes: Map<String, Long> = emptyMap(), owner: CoroutineScope = scope): DownloadEngine {
        val client = HttpClient(MockEngine { request ->
            val name = request.url.toString().substringAfterLast('/')
            requests += name
            if (name == "good") goodFile.await()
            val mark = (listOf(chinese, french, spanish, good, english, untagged).first { it.id == name }).label.last()
            respond(ByteArray(PAYLOAD) { mark.code.toByte() }, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "$PAYLOAD"))
        })
        fun mark(path: String) = files.bytes(path.substringAfterLast('/')).first().toInt().toChar()
        val probe = object : DownloadProbe {
            override suspend fun tracks(path: String) = ProbedTracks(listOf(DownloadTrack("audio", "jpn", null, true),
                DownloadTrack("subtitle", names.getValue(mark(path)), null, true)), subtitlesListed = true)
            override fun durationMillis(path: String) = if (mark(path) == clip?.first()) 30_000L else 1_440_000L
        }
        return DownloadEngine(files, client, MutableStateFlow(DownloadNetwork.Unmetered), owner, retryDelays = listOf(10), saveDelayMillis = 10, probe = probe).also {
            it.subtitleFetcher = object : DownloadSubtitleFetcher {
                override fun accepts(profileId: String) = true
                override suspend fun fetch(record: DownloadRecord) =
                    FetchedSubtitles(listOfNotNull(addOn?.let { language -> SubtitleCandidate("os", "opensubtitles", language, "Add-on") to ByteArray(5) }))
            }
            it.languages = { DownloadLanguages(profile) }
            it.resolver = resolver(releases, sizes)
        }
    }

    private fun resolver(releases: List<SourceCandidate>, sizes: Map<String, Long> = emptyMap()) = object : DownloadResolver {
        override suspend fun resolve(record: DownloadRecord, settings: DownloadSettings): DownloadResolution {
            val row = record.source?.takeIf { record.pinned } ?: record.release?.takeIf { record.replaces == null }
                ?: releases.firstOrNull { it !in record.rejected + record.unfit } ?: throw DownloadUnavailable("No source")
            return DownloadResolution(row, "https://media.test/${row.id}", emptyMap(), "video/x-matroska", sizes[row.id])
        }
        override fun passed(record: DownloadRecord) { passed += record.source!!.id }
        override fun rejected(record: DownloadRecord) { rejected += record.source!!.id }
    }

    private fun request() = DownloadRequest("p", episode(1), "Show")

    private fun release(name: String, mark: Char) = SourceCandidate(name, "addon", "Show $mark", quality_height = 1080, delivery = "http",
        source_fingerprint = name, binge_group = "group-$name", presentation = SourcePresentation(size_bytes = PAYLOAD.toLong()))

    private fun episode(n: Int) = Card(MediaIdentity("tt1:1:$n", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, n.toLong())),
        provider_id = "catalog", title = "Episode $n", badges = emptyList(), parent_identity = MediaIdentity("tt1", "series", emptyList()),
        metadata = CardMetadata(runtime_minutes = 24))

    private companion object { const val PAYLOAD = 20_000 }
}
