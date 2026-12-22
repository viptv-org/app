package org.viptv.app.state

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.EpisodeSeason
import org.viptv.engine.wire.MediaIdentity
import org.viptv.app.FakeDownloads
import org.viptv.app.FakeDownloads.Companion.NOW
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadResolver
import org.viptv.app.downloads.DownloadSettings
import org.viptv.app.downloads.DownloadSink
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.DownloadUnavailable
import org.viptv.app.downloads.downloadId
import org.viptv.app.downloads.record
import org.viptv.app.features.downloads.SeriesDownloadPlan
import org.viptv.app.player.PlaybackInput
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class UpcomingEpisodeDownloadTest {
    private val series = MediaIdentity("tt1", "series", emptyList())
    private val seriesCard = Card(series, provider_id = "catalog", title = "Show", badges = emptyList())
    private val hour = 3_600_000L
    private val day = 24 * hour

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

    private inner class Harness(
        val scope: TestScope,
        var now: Long,
        val episodes: List<Card>,
        settings: DownloadSettings,
        records: List<DownloadRecord>,
    ) {
        val searches = mutableListOf<Card>()
        private val files = MemoryFiles()
        private val network = kotlinx.coroutines.flow.MutableStateFlow(DownloadNetwork.Unmetered)
        private val client = HttpClient(MockEngine) {
            engine {
                dispatcher = StandardTestDispatcher(scope.testScheduler)
                addHandler { request ->
                    val json = headersOf(HttpHeaders.ContentType, "application/json")
                    val path = request.url.encodedPath
                    if (path == "/api/meta/series/tt1") respond(Json.encodeToString(DetailSnapshot.serializer(),
                        DetailSnapshot(seriesCard, episodes = episodes, seasons = listOf(EpisodeSeason(1, episodes.size.toLong(), 0)))),
                        HttpStatusCode.OK, json)
                    else respond("{}", HttpStatusCode.OK, json)
                }
            }
            configureTransport()
        }
        val engine: DownloadEngine
        val app: ApplicationController

        init {
            records.forEach { files.write(it.fileName, ByteArray(it.bytesDone.toInt())) }
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records, settings.record())))
            engine = DownloadEngine(files, client, network, scope.backgroundScope, clock = { now }, retryDelays = listOf(10, 10, 10), saveDelayMillis = 10)
            app = ApplicationController(scope.backgroundScope, MemoryStore(), downloads = engine).also {
                it.connection = RemoteConnection("https://watch.example", MemoryStore(), client, browserMode = false)
                it.clockMillis = { now }
                it.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "12")
            }
            engine.resolver = DownloadResolver { record, _ ->
                searches += record.card
                throw DownloadUnavailable("No downloadable source found.")
            }
        }

        fun finish(card: Card, key: String) {
            app.noteStreamedProgress(PlaybackInput(key, "https://example/$key", profileId = "12"), card, 990_000, 1_000_000, completed = true)
        }
    }

    private fun Harness.settle() = repeat(30) { scope.runCurrent(); scope.advanceTimeBy(1) }

    private fun scenario(
        now: Long = NOW,
        episodes: List<Card>,
        keep: Int,
        records: List<DownloadRecord> = emptyList(),
        block: Harness.() -> Unit,
    ) = runTest {
        val harness = Harness(this, now, episodes, DownloadSettings(keepNextEpisodes = keep), records)
        try {
            harness.block()
        } finally {
            harness.app.scope.cancel()
        }
    }

    private fun episode(number: Long, airAt: Long? = null, season: Long = 1, watched: Boolean = false) = Card(
        MediaIdentity("tt1:$season:$number", "series", emptyList(), episode = EpisodeCoordinates("aired", season, number)),
        provider_id = "catalog", title = "Episode $number", badges = if (watched) listOf("Watched") else emptyList(),
        parent_identity = series, released_at_millis = airAt,
    )

    @Test fun manualPlanSkipsLaterTodayAndNoDateAfterTheLastReleasedEpisode() {
        val episodes = listOf(
            episode(1, NOW - day),
            episode(2, NOW + hour),
            episode(3),
        )
        val plan = SeriesDownloadPlan(episodes, emptyMap(), NOW)
        assertEquals(listOf("tt1:1:1"), plan.series().map { it.identity.id })
        assertEquals(listOf("tt1:1:1"), plan.season(1).map { it.identity.id })
    }

    @Test fun manualPlanKeepsNoDateEpisodesWhenNoEpisodeHasAReleaseDate() {
        val episodes = listOf(episode(1), episode(2), episode(3))
        val plan = SeriesDownloadPlan(episodes, emptyMap(), NOW)
        assertEquals(listOf("tt1:1:1", "tt1:1:2", "tt1:1:3"), plan.series().map { it.identity.id })
    }

    @Test fun manualPlanSkipsTheUnairedNextSeasonAfterASeasonsLastAiredEpisode() {
        val episodes = listOf(
            episode(1, NOW - 2 * day, season = 1),
            episode(2, NOW - day, season = 1),
            episode(1, NOW + day, season = 2),
        )
        val plan = SeriesDownloadPlan(episodes, emptyMap(), NOW)
        assertEquals(listOf("tt1:1:1", "tt1:1:2"), plan.season(1).map { it.identity.id })
        assertTrue(plan.season(2).isEmpty())
        assertEquals(listOf("tt1:1:1", "tt1:1:2"), plan.series().map { it.identity.id })
    }

    @Test fun manualPlanKeepsOnlyTheAiredOfSeveralNextEpisodes() {
        val episodes = listOf(
            episode(1, NOW - 3 * day, watched = true),
            episode(2, NOW - hour),
            episode(3, NOW + hour),
            episode(4, NOW + day),
        )
        val plan = SeriesDownloadPlan(episodes, emptyMap(), NOW)
        assertEquals(listOf("tt1:1:2"), plan.next(3).map { it.identity.id })
    }

    @Test fun finishingAnEpisodeSkipsEpisodesAiringLaterToday() = scenario(
        episodes = listOf(episode(1, NOW - day), episode(2, NOW + hour)),
        keep = 1,
    ) {
        finish(episodes[0], "finish-1")
        settle()
        assertTrue(searches.isEmpty(), "an episode airing later today is neither queued nor searched")
        assertTrue(engine.records().isEmpty())
    }

    @Test fun anEpisodeAiringBetweenTwoFinishesIsQueuedOnTheSecondFinish() = scenario(
        episodes = listOf(episode(1, NOW - day), episode(2, NOW + hour), episode(3, NOW + 2 * day)),
        keep = 2,
    ) {
        finish(episodes[0], "finish-1")
        settle()
        assertTrue(searches.isEmpty(), "nothing is queued before the next episode airs")
        now += 2 * hour
        finish(episodes[0], "finish-2")
        settle()
        assertEquals(listOf("tt1:1:2"), searches.map { it.identity.id })
    }

    @Test fun finishingASeasonsLastAiredEpisodeDoesNotQueueTheUnairedNextSeason() = scenario(
        episodes = listOf(
            episode(1, NOW - 2 * day, season = 1),
            episode(2, NOW - day, season = 1),
            episode(1, NOW + day, season = 2),
        ),
        keep = 1,
    ) {
        finish(episodes[1], "finish-1")
        settle()
        assertTrue(searches.isEmpty(), "the next season's first episode is still upcoming")
        assertTrue(engine.records().isEmpty())
    }

    @Test fun severalKeptEpisodesQueueOnlyTheAiredOnes() = scenario(
        episodes = listOf(
            episode(1, NOW - 3 * day),
            episode(2, NOW - hour),
            episode(3, NOW + hour),
            episode(4, NOW + day),
        ),
        keep = 3,
    ) {
        finish(episodes[0], "finish-1")
        settle()
        assertEquals(listOf("tt1:1:2"), searches.map { it.identity.id })
        assertEquals(listOf(episodes[1].identity.id), engine.records().map { it.card.identity.id })
    }

    @Test fun anEpisodeWithoutAirDateAfterTheLastReleasedOneIsUpcoming() = scenario(
        episodes = listOf(episode(1, NOW - day), episode(2)),
        keep = 1,
    ) {
        finish(episodes[0], "finish-1")
        settle()
        assertTrue(searches.isEmpty(), "a no-date episode after the last released one counts as upcoming")
        assertTrue(engine.records().isEmpty())
    }

    @Test fun aSeriesWithNoAirDatesStillQueuesItsNextEpisodes() = scenario(
        episodes = listOf(episode(1), episode(2), episode(3)),
        keep = 2,
    ) {
        finish(episodes[0], "finish-1")
        settle()
        assertEquals(listOf("tt1:1:2", "tt1:1:3"), searches.map { it.identity.id })
    }

    @Test fun aFailedDownloadForAnUnairedEpisodeIsNotQueuedAgainOnEveryFinish() {
        val failed = {
            val episodes = listOf(episode(1, NOW - day), episode(2, NOW + day))
            DownloadRecord(downloadId("12", episodes[1]), "12", episodes[1], "Show", DownloadState.Failed,
                failure = "No downloadable source found.", addedAtMillis = 7)
        }()
        scenario(
            episodes = listOf(episode(1, NOW - day), episode(2, NOW + day)),
            keep = 1,
            records = listOf(failed),
        ) {
            finish(episodes[0], "finish-1")
            settle()
            finish(episodes[0], "finish-2")
            settle()
            assertTrue(searches.isEmpty(), "the failed upcoming episode is never queued or searched again")
            val record = engine.record(failed.id)!!
            assertEquals(DownloadState.Failed, record.state)
            assertEquals("No downloadable source found.", record.failure)
            assertEquals(7, record.addedAtMillis)
            assertEquals(listOf(failed.id), engine.records().map { it.id })
        }
    }

    @Test fun downloadNextSkipsUnairedEpisodes() = scenario(
        episodes = listOf(
            episode(1, NOW - 3 * day, watched = true),
            episode(2, NOW - hour),
            episode(3, NOW + hour),
            episode(4, NOW + day),
        ),
        keep = 0,
    ) {
        app.downloadNext(seriesCard, 3)
        settle()
        assertEquals(listOf("tt1:1:2"), searches.map { it.identity.id })
    }

    @Test fun downloadSeasonSkipsUnairedEpisodes() = scenario(
        episodes = listOf(
            episode(1, NOW - 2 * day),
            episode(2, NOW + hour),
        ),
        keep = 0,
    ) {
        app.downloadSeason(seriesCard, 1)
        settle()
        assertEquals(listOf("tt1:1:1"), searches.map { it.identity.id })
    }

    @Test fun downloadSeriesSkipsUnairedEpisodes() = scenario(
        episodes = listOf(
            episode(1, NOW - 2 * day),
            episode(2, NOW + hour),
        ),
        keep = 0,
    ) {
        app.downloadSeries(seriesCard)
        settle()
        assertEquals(listOf("tt1:1:1"), searches.map { it.identity.id })
    }
}
