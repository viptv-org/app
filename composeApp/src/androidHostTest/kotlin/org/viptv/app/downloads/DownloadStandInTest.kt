package org.viptv.app.downloads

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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.viptv.app.RecordedList
import org.viptv.app.awaitState
import org.viptv.app.connection.RankedSources
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DownloadStandInTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val clip = ByteArray(1_000)
    private val episode = ByteArray(5_000)
    private val files = MemoryFiles()
    private val requested = RecordedList<String>()
    @Volatile private var ready = setOf("d")
    @Volatile private var episodeMillis: Long? = 1_440_000L
    @Volatile private var offered = listOf("a", "b", "c", "d").map { source(it) }

    @After fun close() = scope.cancel()

    private fun source(id: String, cached: Boolean? = null) =
        SourceCandidate(id, "addon:$id", "Source $id", delivery = "direct", source_fingerprint = "fp-$id", debrid_cached = cached)

    private fun card(number: Long, minutes: Long? = 24) = Card(
        MediaIdentity("tt1:1:$number", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, number)), provider_id = "catalog",
        title = "Episode $number", badges = emptyList(), parent_identity = MediaIdentity("tt1", "series", emptyList()),
        metadata = minutes?.let { CardMetadata(runtime_minutes = it) })

    private val engine by lazy {
        val probe = object : DownloadProbe {
            override suspend fun tracks(path: String) = ProbedTracks(emptyList())
            override fun durationMillis(path: String) = if (files.size(path.removePrefix("/downloads/")) == clip.size.toLong()) 30_000L else episodeMillis
        }
        val client = HttpClient(MockEngine { request ->
            val id = request.url.encodedPath.removePrefix("/")
            requested += id
            val body = if (id in ready) episode else clip
            respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, body.size.toString()))
        })
        DownloadEngine(files, client, MutableStateFlow(DownloadNetwork.Unmetered), scope, retryDelays = listOf(10, 10, 10), saveDelayMillis = 10, probe = probe).also {
            it.resolver = DownloadResolver { record, settings ->
                val source = record.source?.takeIf { record.pinned } ?: downloadChoices(RankedSources(offered), record, settings.maxQualityHeight).first()
                DownloadResolution(source, "https://media.test/${source.id}", emptyMap(), "video/mp4", null)
            }
        }
    }

    private fun download(card: Card = card(11), picked: SourceCandidate? = null) =
        engine.enqueue(listOf(DownloadRequest("p", card, "Show", source = picked))).single()

    private suspend fun settled(id: String, state: DownloadState, failed: Boolean = state == DownloadState.Failed): DownloadRecord {
        awaitState(what = "$state") { engine.record(id)?.let { it.state == state && (it.failure != null) == failed } == true }
        return engine.record(id)!!
    }

    private fun DownloadRecord.assertWholeEpisode(from: String) {
        assertEquals(from, source?.id)
        assertEquals(episode.size.toLong(), bytesDone)
        assertEquals(episode.size.toLong(), files.size(fileName))
    }

    @Test fun anAutomaticDownloadMovesOnToTheNextSource() = runBlocking<Unit> {
        ready = setOf("b")
        settled(download(), DownloadState.Completed).assertWholeEpisode("b")
        assertEquals(listOf("a", "b"), requested.snapshot())
    }

    @Test fun threeStandInsFailWithTheReasonAndTryAgainStartsFresh() = runBlocking<Unit> {
        val id = download()
        val failed = settled(id, DownloadState.Failed)
        assertEquals("This source isn’t ready yet.", failed.failure)
        assertEquals(0L, files.size(failed.fileName), "no clip stays on the device")
        assertEquals(0L, engine.storage.value.usedBytes)
        assertEquals(listOf("a", "b", "c"), requested.snapshot())
        ready = setOf("a")
        engine.resume(id)
        settled(id, DownloadState.Completed).assertWholeEpisode("a")
        assertEquals("a", requested.last())
    }

    @Test fun aPickedSourceFailsAndTryAgainAsksTheSameSource() = runBlocking<Unit> {
        val id = download(picked = source("a"))
        val failed = settled(id, DownloadState.Failed)
        assertEquals("This source isn’t ready yet.", failed.failure)
        assertEquals(0L, files.size(failed.fileName))
        assertEquals(listOf("a"), requested.snapshot(), "another source is the person's choice")
        ready = setOf("a")
        engine.resume(id)
        settled(id, DownloadState.Completed).assertWholeEpisode("a")
    }

    @Test fun switchingToAStandInKeepsTheOldFile() = runBlocking<Unit> {
        ready = setOf("a")
        val id = download()
        val before = settled(id, DownloadState.Completed)
        assertTrue(engine.replaceSource(id, source("b")))
        val after = settled(id, DownloadState.Completed, failed = true)
        after.assertWholeEpisode("a")
        assertEquals(before.fileName, after.fileName)
        assertTrue(after.failure!!.contains("This source isn’t ready yet"), after.failure)
    }

    @Test fun aRealShortEpisodeInALongSeasonIsKept() = runBlocking<Unit> {
        ready = setOf("a")
        settled(download(card(1)), DownloadState.Completed)
        for ((number, minutes) in listOf(2L to 3L, 3L to null)) {
            episodeMillis = 180_000
            settled(download(card(number, minutes)), DownloadState.Completed).assertWholeEpisode("a")
        }
        assertEquals(listOf("a", "a", "a"), requested.snapshot())
    }

    @Test fun theRestOfTheSeasonRevealsAStandInWithoutAListedRuntime() = runBlocking<Unit> {
        ready = setOf("a")
        settled(download(card(1)), DownloadState.Completed)
        ready = setOf("b")
        settled(download(card(2, minutes = null)), DownloadState.Completed).assertWholeEpisode("b")
    }

    @Test fun aFileWhoseLengthCannotBeReadIsKept() = runBlocking<Unit> {
        ready = setOf("a")
        episodeMillis = null
        settled(download(), DownloadState.Completed).assertWholeEpisode("a")
    }

    @Test fun sourcesMarkedNotCachedAreNeverDownloadedAutomatically() = runBlocking<Unit> {
        offered = listOf(source("a", cached = false), source("d"))
        settled(download(card(1)), DownloadState.Completed).assertWholeEpisode("d")
        offered = listOf(source("a", cached = false))
        assertEquals("This source isn’t ready yet.", assertNotNull(settled(download(card(2)), DownloadState.Failed).failure))
        assertEquals(listOf("d"), requested.snapshot())
    }
}
