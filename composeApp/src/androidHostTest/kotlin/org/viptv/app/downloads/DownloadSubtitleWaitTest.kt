package org.viptv.app.downloads

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Test
import org.viptv.app.EngineRequests
import org.viptv.app.RecordedList
import org.viptv.app.connection.ProfilePreferences
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import org.viptv.engine.wire.SubtitleCandidate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadSubtitleWaitTest {
    private val turns = StandardTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + turns)
    private val profile = ProfilePreferences(preferred_audio_language = "en", preferred_subtitle_language = "en", subtitle_mode = "foreign")
    private val files = MemoryFiles()
    private val downloaded = EngineRequests<String>()
    private val asks = RecordedList<Pair<String, Long>>()
    private val messages = RecordedList<String>()
    private var answer: suspend () -> FetchedSubtitles = ::dead
    private var signedIn = true
    private var goodFile = CompletableDeferred(Unit)
    private var broken: SourceCandidate? = null
    private val id = downloadId("p", episode(1))

    private val chinese = release("chinese")
    private val french = release("french")
    private val spanish = release("spanish")
    private val good = release("good")
    private val spoken = mapOf('c' to "chi", 'f' to "fre", 's' to "spa", 'g' to "eng")

    @After fun close() = scope.cancel()

    @Test fun anAddOnThatFailsIsAskedAgainBeforeTheDecision() {
        val engine = engine(chinese, good)
        answer = { if (asks.size < 3) dead() else english() }
        engine.enqueue(listOf(request(1)))
        run(3_000)
        assertEquals(DownloadState.Completed, engine.record(id)!!.state)
        assertFalse(engine.record(id)!!.subtitlesFetched)
        run(60_000)
        val done = engine.record(id)!!
        assertEquals(listOf("en"), done.subtitles.map { it.language })
        assertTrue(done.subtitlesFetched && !done.unchecked)
        assertEquals(3, asks.size)
        assertEquals(listOf("chinese"), downloaded)
        assertTrue(messages.isEmpty())
    }

    @Test fun aDeadAddOnIsWaitedForOnceAndNotAgainForEachCandidate() {
        val engine = engine(chinese, french, spanish, good)
        engine.enqueue(listOf(request(1)))
        run(55_000)
        assertEquals(listOf("chinese"), downloaded)
        assertTrue(messages.isEmpty())
        run(300_000)
        assertEquals(listOf("chinese", "french", "spanish"), downloaded)
        assertEquals(mapOf(id to 4, "$id#1" to 1, "$id#2" to 1), asks.groupingBy { it.first }.eachCount())
        val decided = asks.first { it.first != id }.second - asks.first().second
        val waited = asks.last().second + ANSWER_MILLIS - asks.first().second
        assertTrue(decided <= 60_000, "the first decision took $decided ms")
        assertTrue(waited <= 65_000, "all three candidates took $waited ms")
        val kept = engine.record(id)!!
        assertEquals("chinese", kept.source?.id)
        assertFalse(kept.subtitlesFetched)
        assertEquals("en", message(engine))
    }

    @Test fun otherDownloadsGoOnWhileAnAddOnIsAsked() {
        val engine = engine(chinese)
        engine.enqueue(listOf(request(1), request(2)))
        run(3_000)
        assertEquals(listOf("chinese", "chinese"), downloaded)
        assertTrue(engine.records().all { it.state == DownloadState.Completed && it.unchecked })
    }

    @Test fun aLateAnswerRemovesTheMessageAndEndsTheReplacement() {
        goodFile = CompletableDeferred()
        val engine = engine(chinese, good)
        engine.enqueue(listOf(request(1)))
        run(70_000)
        assertEquals("en", message(engine))
        assertTrue(engine.items.value.single().replacing)
        answer = ::english
        engine.wakeUp()
        run(3_000)
        assertNull(message(engine))
        assertFalse(engine.items.value.single().replacing)
        assertNull(engine.record("$id#1"))
        goodFile.complete(Unit)
        run(300_000)
        assertEquals("chinese", engine.record(id)!!.source?.id)
        assertEquals(listOf("en"), engine.record(id)!!.subtitles.map { it.language })
        assertEquals(PAYLOAD.toLong(), engine.storage.value.usedBytes)
    }

    @Test fun afterARestartTheAddOnIsAskedOnceMore() {
        val first = CoroutineScope(SupervisorJob() + turns)
        engine(chinese, owner = first).run { enqueue(listOf(request(1))); run(70_000); flush() }
        first.cancel()
        asks.clear()
        val second = CoroutineScope(SupervisorJob() + turns)
        engine(chinese, good, owner = second).run { run(300_000); assertEquals("en", message(this)); flush() }
        second.cancel()
        assertEquals(1, asks.size)
        answer = ::english
        val engine = engine(chinese, good)
        run(3_000)
        assertNull(message(engine))
        assertTrue(engine.record(id)!!.subtitlesFetched)
        assertEquals(2, asks.size)
        assertEquals(listOf("chinese"), downloaded)
    }

    @Test fun aFileThatPassesDoesNotWaitButItsAddOnIsAskedAgainLater() {
        val engine = engine(good)
        engine.enqueue(listOf(request(1)))
        run(120_000)
        val done = engine.record(id)!!
        assertFalse(done.unchecked)
        assertFalse(done.subtitlesFetched)
        assertEquals(1, asks.size)
        answer = ::english
        engine.wakeUp()
        run(3_000)
        assertTrue(engine.record(id)!!.subtitlesFetched)
    }

    @Test fun anotherProfileIsNeverAsked() {
        val engine = engine(chinese)
        engine.enqueue(listOf(request(1)))
        run(3_000)
        signedIn = false
        run(120_000)
        assertEquals(1, asks.size)
        assertTrue(engine.record(id)!!.unchecked)
        signedIn = true
        engine.wakeUp()
        run(70_000)
        assertEquals("en", message(engine))
    }

    @Test fun anUnreachableServerIsNotADecision() {
        val engine = engine(chinese, good)
        answer = { error("offline") }
        engine.enqueue(listOf(request(1)))
        run(300_000)
        assertTrue(engine.record(id)!!.let { it.unchecked && !it.subtitlesFetched && !it.subtitlesUnanswered })
        assertEquals(listOf("chinese"), downloaded)
        assertTrue(messages.isEmpty())
    }

    @Test fun aFailedSourceChangeKeepsTheMessage() {
        val engine = engine(chinese)
        engine.enqueue(listOf(request(1)))
        run(70_000)
        broken = french
        engine.replaceSource(id, french)
        run(1_000)
        assertEquals("chinese", engine.record(id)!!.source?.id)
        assertEquals("en", message(engine))
    }

    private fun run(millis: Long) {
        turns.scheduler.advanceTimeBy(millis)
        turns.scheduler.runCurrent()
    }

    private fun message(engine: DownloadEngine) = missingSubtitles(engine.items.value.single(), profile)

    private suspend fun dead() = FetchedSubtitles(emptyList(), complete = false)

    private suspend fun english() = FetchedSubtitles(listOf(SubtitleCandidate("os", "opensubtitles", "en", "Add-on") to ByteArray(5)))

    private fun engine(vararg releases: SourceCandidate, owner: CoroutineScope = scope): DownloadEngine {
        val client = HttpClient(MockEngine) {
            engine {
                dispatcher = turns
                addHandler { request ->
                    val name = request.url.toString().substringAfterLast('/')
                    downloaded += name
                    if (name == "good") goodFile.await()
                    respond(ByteArray(PAYLOAD) { name.first().code.toByte() }, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "$PAYLOAD"))
                }
            }
        }
        val probe = DownloadProbe { path ->
            val language = spoken.getValue(files.bytes(path.substringAfterLast('/')).first().toInt().toChar())
            ProbedTracks(listOf(DownloadTrack("audio", "jpn", null, true), DownloadTrack("subtitle", language, null, true)), subtitlesListed = true)
        }
        return DownloadEngine(files, client, MutableStateFlow(DownloadNetwork.Unmetered), owner, probe = probe).also { engine ->
            engine.languages = { DownloadLanguages(profile) }
            engine.subtitleFetcher = object : DownloadSubtitleFetcher {
                override fun accepts(profileId: String) = signedIn
                override suspend fun fetch(record: DownloadRecord): FetchedSubtitles {
                    asks += record.id to turns.scheduler.currentTime
                    delay(ANSWER_MILLIS)
                    return answer()
                }
            }
            engine.resolver = DownloadResolver { record, _ ->
                val row = record.source?.takeIf { record.pinned } ?: releases.firstOrNull { it !in record.unfit }
                if (row == null || row == broken) throw DownloadUnavailable("No source")
                DownloadResolution(row, "https://media.test/${row.id}", emptyMap(), "video/x-matroska", null)
            }
            owner.launch { engine.items.collect { items -> messages += items.mapNotNull { missingSubtitles(it, profile) } } }
        }
    }

    private fun request(n: Int) = DownloadRequest("p", episode(n), "Show")

    private fun release(name: String) = SourceCandidate(name, "addon", "Show $name", quality_height = 1080, delivery = "http",
        source_fingerprint = name, binge_group = "group-$name", presentation = SourcePresentation(size_bytes = PAYLOAD.toLong()))

    private fun episode(n: Int) = Card(MediaIdentity("tt1:1:$n", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, n.toLong())),
        provider_id = "catalog", title = "Episode $n", badges = emptyList(), parent_identity = MediaIdentity("tt1", "series", emptyList()))

    private companion object {
        const val PAYLOAD = 20_000
        const val ANSWER_MILLIS = 2_000L
    }
}
