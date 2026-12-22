package org.viptv.app.state

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.viptv.app.EngineRequests
import org.viptv.app.FakeDownloads
import org.viptv.app.FakeDownloads.Companion.NOW
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.airAtMillis
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadResolution
import org.viptv.app.downloads.downloadId
import org.viptv.app.downloads.DownloadResolver
import org.viptv.app.downloads.DownloadSettings
import org.viptv.app.downloads.DownloadSink
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.DownloadUnavailable
import org.viptv.app.downloads.record
import org.viptv.app.player.PlaybackInput
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.EpisodeSeason
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import org.viptv.engine.wire.SourceCandidate
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AiringSmartDownloadTest {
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

    private fun seriesCard(id: String) = Card(MediaIdentity(id, "series", emptyList()), provider_id = "catalog", title = "Show $id", badges = emptyList())

    private fun episode(series: String, number: Long, airAt: Long? = null, dateOnly: String? = null,
        season: Long = 1, watched: Boolean = false) = Card(
        MediaIdentity("$series:$season:$number", "series", emptyList(), episode = EpisodeCoordinates("aired", season, number)),
        provider_id = "catalog", title = "Episode $number", badges = if (watched) listOf("Watched") else emptyList(),
        parent_identity = MediaIdentity(series, "series", emptyList()),
        released_at_millis = airAt, released_at_date = dateOnly,
    )

    private inner class Harness(
        val scope: TestScope,
        var now: Long,
        val episodes: MutableMap<String, List<Card>>,
        settings: DownloadSettings,
        records: List<DownloadRecord>,
    ) {
        val searches = EngineRequests<Card>()
        val detailRequests = EngineRequests<String>()
        var maxParallelDetails = 0
        var sourceAvailable: (Card) -> Boolean = { true }
        private var activeDetails = 0
        private val files = MemoryFiles()
        val network = MutableStateFlow(DownloadNetwork.Unmetered)
        val validated = MutableStateFlow(true)
        private val client = HttpClient(MockEngine) {
            engine {
                dispatcher = StandardTestDispatcher(scope.testScheduler)
                addHandler { request ->
                    if (network.value == DownloadNetwork.None) throw java.io.IOException("offline")
                    val json = headersOf(HttpHeaders.ContentType, "application/json")
                    val path = request.url.encodedPath
                    if (path.startsWith("/download/")) {
                        respond(ByteArray(16) { 1 }, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "16"))
                    } else if (path.startsWith("/api/meta/series/")) {
                        val id = path.removePrefix("/api/meta/series/")
                        detailRequests += id
                        activeDetails++
                        maxParallelDetails = maxOf(maxParallelDetails, activeDetails)
                        delay(1)
                        activeDetails--
                        val list = episodes[id].orEmpty()
                        respond(Json.encodeToString(DetailSnapshot.serializer(),
                            DetailSnapshot(seriesCard(id), episodes = list, seasons = listOf(EpisodeSeason(1, list.size.toLong(), 0)))),
                            HttpStatusCode.OK, json)
                    } else if (path.endsWith("/continue/visibility")) {
                        respond("""{"scope":{"connection_id":"server","account_id":"owner","profile_id":"12","revision":1},""" +
                            """"revision":1,"identity":{"id":"tt1","kind":"series","ids":[]},"hidden":true}""", HttpStatusCode.OK, json)
                    } else respond("{}", HttpStatusCode.OK, json)
                }
            }
            configureTransport()
        }
        val engine: DownloadEngine
        val app: ApplicationController
        private val resolver = DownloadResolver { record, _ ->
            searches += record.card
            if (!sourceAvailable(record.card)) throw DownloadUnavailable("No downloadable source found.")
            DownloadResolution(SourceCandidate("source-${record.card.identity.id}", "catalog", "Source"),
                "https://cdn.test/download/${record.card.identity.id}", emptyMap(), "video/mp4", 16)
        }

        init {
            records.forEach { files.write(it.fileName, ByteArray(it.bytesDone.toInt())) }
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records, settings.record())))
            engine = DownloadEngine(files, client, network, scope.backgroundScope, clock = { now }, retryDelays = listOf(10, 10, 10), saveDelayMillis = 10,
                validated = validated)
            app = ApplicationController(scope.backgroundScope, MemoryStore(), downloads = engine).also {
                it.connection = RemoteConnection("https://watch.example", MemoryStore(), client, browserMode = false)
                it.clockMillis = { now }
                it.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "12")
            }
            engine.resolver = resolver
        }

        fun reopenEngine(): DownloadEngine {
            engine.flush()
            return DownloadEngine(files, client, network, scope.backgroundScope, clock = { now }, retryDelays = listOf(10, 10, 10), saveDelayMillis = 10,
                validated = validated).also { it.resolver = resolver }
        }

        fun finish(card: Card, key: String, profile: String = "12") {
            app.noteStreamedProgress(PlaybackInput(key, "https://example/$key", profileId = profile), card, 990_000, 1_000_000, completed = true)
        }

        fun refresh() {
            app.requestQuiet(QuietWork.Refresh)
        }
    }

    private fun Harness.settle() = repeat(200) { scope.runCurrent(); scope.advanceTimeBy(1) }

    private fun Harness.advanceTo(target: Long) {
        val delta = target - now
        if (delta > 0) {
            now = target
            scope.advanceTimeBy(delta)
        }
        settle()
    }

    private fun Harness.advanceBy(millis: Long) = advanceTo(now + millis)

    private fun scenario(
        now: Long = NOW,
        episodes: Map<String, List<Card>>,
        keep: Int = 1,
        settings: DownloadSettings = DownloadSettings(keepNextEpisodes = keep),
        records: List<DownloadRecord> = emptyList(),
        network: DownloadNetwork = DownloadNetwork.Unmetered,
        block: Harness.(TestScope) -> Unit,
    ) = runTest {
        val harness = Harness(this, now, episodes.toMutableMap(), settings, records)
        harness.network.value = network
        if (network == DownloadNetwork.None) harness.validated.value = false
        try {
            harness.block(this)
        } finally {
            harness.app.scope.cancel()
        }
    }

    @Test fun keepOneQueuesOnlyTheFirstAiredEpisodeUntilItIsFinished() = scenario(
        episodes = mapOf("tt1" to listOf(
            episode("tt1", 1, NOW - 2 * day),
            episode("tt1", 2, NOW + day),
            episode("tt1", 3, NOW + 2 * day),
            episode("tt1", 4, NOW + 3 * day),
        )),
    ) {
        val ep1 = episodes.getValue("tt1")[0]
        val ep2 = episodes.getValue("tt1")[1]
        val ep3 = episodes.getValue("tt1")[2]
        finish(ep1, "finish-1")
        settle()
        assertTrue(searches.isEmpty())
        assertEquals(listOf("tt1"), detailRequests)

        now += hour
        refresh()
        settle()
        assertTrue(searches.isEmpty(), "not queued before its air time")
        assertEquals(listOf("tt1"), detailRequests, "a refresh before air time asks for no series")

        now = NOW + day
        refresh()
        settle()
        assertEquals(listOf(ep2.identity.id), searches.map { it.identity.id })
        assertEquals(2, detailRequests.size)

        refresh()
        settle()
        assertEquals(listOf(ep2.identity.id), searches.map { it.identity.id }, "never queued twice")
        assertEquals(2, detailRequests.size, "a refresh before the following air time asks for no series")

        now = NOW + 2 * day
        refresh()
        settle()
        assertEquals(listOf(ep2.identity.id), searches.map { it.identity.id }, "an unwatched window queues no further episode")
        assertEquals(2, detailRequests.size, "a full window remembers no upcoming episode")

        finish(ep2, "finish-2")
        settle()
        assertEquals(listOf(ep2.identity.id, ep3.identity.id), searches.map { it.identity.id })
    }

    @Test fun keepThreeWithAPartlyFullWindowFillsItAndThenStops() = scenario(
        episodes = mapOf("tt1" to listOf(
            episode("tt1", 1, NOW - day),
            episode("tt1", 2, NOW - 2 * hour),
            episode("tt1", 3, NOW - hour),
            episode("tt1", 4, NOW + day),
            episode("tt1", 5, NOW + 2 * day),
        )),
        keep = 3,
    ) {
        val ep2 = episodes.getValue("tt1")[1]
        val ep3 = episodes.getValue("tt1")[2]
        val ep4 = episodes.getValue("tt1")[3]
        val ep5 = episodes.getValue("tt1")[4]
        finish(episodes.getValue("tt1")[0], "finish-1")
        settle()
        assertEquals(listOf(ep2.identity.id, ep3.identity.id), searches.map { it.identity.id })

        now = NOW + day
        refresh()
        settle()
        assertEquals(listOf(ep2.identity.id, ep3.identity.id, ep4.identity.id), searches.map { it.identity.id })

        now = NOW + 2 * day
        refresh()
        settle()
        assertEquals(listOf(ep2.identity.id, ep3.identity.id, ep4.identity.id), searches.map { it.identity.id },
            "the full window queues no episode after it airs")
        assertEquals(2, detailRequests.size)
        assertTrue(ep5.airAtMillis() != null)
    }

    @Test fun finishingWithADownloadedEpisodeAtKeepOneQueuesNothing() = scenario(
        episodes = mapOf("tt1" to listOf(
            episode("tt1", 5, NOW - 2 * day, watched = true),
            episode("tt1", 6, NOW - day),
            episode("tt1", 7, NOW + day),
        )),
        keep = 1,
        records = listOf(
            DownloadRecord(downloadId("12", episode("tt1", 6, NOW - day)), "12", episode("tt1", 6, NOW - day),
                "Show tt1", DownloadState.Completed, addedAtMillis = 1),
        ),
    ) {
        finish(episodes.getValue("tt1")[0], "finish-1")
        settle()
        assertTrue(searches.isEmpty())
        assertEquals(1, engine.records().size)
        now = NOW + day
        refresh()
        settle()
        assertTrue(searches.isEmpty(), "a downloaded episode fills the keep one window; the next one is not queued")
        assertEquals(1, detailRequests.size)
    }

    @Test fun aDeletedEpisodeStaysDeletedOnTheNextAir() = scenario(
        episodes = mapOf("tt1" to listOf(
            episode("tt1", 1, NOW - 3 * day),
            episode("tt1", 2, NOW + day),
            episode("tt1", 3, NOW + 2 * day),
            episode("tt1", 4, NOW + 3 * day),
        )),
        keep = 2,
    ) {
        val ep2 = episodes.getValue("tt1")[1]
        val ep3 = episodes.getValue("tt1")[2]
        finish(episodes.getValue("tt1")[0], "finish-1")
        settle()
        now = NOW + day
        refresh()
        settle()
        assertEquals(listOf(ep2.identity.id), searches.map { it.identity.id })
        engine.delete(downloadId("12", ep2))
        settle()
        assertTrue(engine.records().isEmpty())
        now = NOW + 2 * day
        refresh()
        settle()
        assertEquals(listOf(ep2.identity.id, ep3.identity.id), searches.map { it.identity.id })
        assertEquals(listOf(ep3.identity.id), engine.records().map { it.card.identity.id })
    }

    @Test fun aSmartEpisodeWithoutASourceIsSearchedAgainUntilASourceAppears() = scenario(
        episodes = mapOf("tt1" to listOf(episode("tt1", 1, NOW - day), episode("tt1", 2, NOW + day))),
    ) {
        sourceAvailable = { false }
        val ep2 = episodes.getValue("tt1")[1]
        finish(episodes.getValue("tt1")[0], "finish-1")
        settle()
        val t0 = NOW + day
        now = t0
        refresh()
        settle()
        val id = downloadId("12", ep2)
        assertEquals(listOf(ep2.identity.id), searches.map { it.identity.id })
        assertEquals(DownloadState.Queued, engine.record(id)!!.state)
        assertEquals(t0 + hour, engine.record(id)!!.retryAtMillis)
        advanceTo(t0 + hour)
        assertEquals(2, searches.size)
        assertEquals(DownloadState.Queued, engine.record(id)!!.state)
        assertEquals(t0 + 4 * hour, engine.record(id)!!.retryAtMillis)
        sourceAvailable = { it.identity.id == ep2.identity.id }
        advanceTo(t0 + 2 * hour)
        assertEquals(2, searches.size, "no search between retries")
        advanceTo(t0 + 4 * hour)
        assertEquals(DownloadState.Completed, engine.record(id)!!.state)
        assertEquals(3, searches.size)
    }

    @Test fun aSmartEpisodeWithoutASourceFailsAfterThreeDays() = scenario(
        episodes = mapOf("tt1" to listOf(episode("tt1", 1, NOW - day), episode("tt1", 2, NOW + day))),
    ) {
        sourceAvailable = { false }
        val ep2 = episodes.getValue("tt1")[1]
        finish(episodes.getValue("tt1")[0], "finish-1")
        settle()
        val t0 = NOW + day
        now = t0
        refresh()
        settle()
        val id = downloadId("12", ep2)
        assertEquals(DownloadState.Queued, engine.record(id)!!.state)
        var guard = 0
        while (engine.record(id)?.state == DownloadState.Queued && guard++ < 30) {
            val at = engine.record(id)?.retryAtMillis ?: break
            advanceTo(at)
        }
        assertEquals(DownloadState.Failed, engine.record(id)!!.state)
        assertEquals("No downloadable source found.", engine.record(id)!!.failure)
        assertTrue(now - t0 >= 3 * day)
        assertTrue(now - t0 < 4 * day)
        assertEquals(15, searches.size)
    }

    @Test fun aSmartEpisodeRetryIsPersistedAcrossARestart() = scenario(
        episodes = mapOf("tt1" to listOf(episode("tt1", 1, NOW - day), episode("tt1", 2, NOW + day))),
    ) {
        sourceAvailable = { false }
        val ep2 = episodes.getValue("tt1")[1]
        finish(episodes.getValue("tt1")[0], "finish-1")
        settle()
        val t0 = NOW + day
        now = t0
        refresh()
        settle()
        val id = downloadId("12", ep2)
        val retryAt = engine.record(id)!!.retryAtMillis!!
        assertEquals(1, searches.size)
        now = t0 + 10 * 60_000L
        val reopened = reopenEngine()
        assertEquals(retryAt, reopened.record(id)!!.retryAtMillis)
        settle()
        assertEquals(1, searches.size, "a restart does not search again before retryAtMillis")
    }

    @Test fun aManualDownloadWithoutASourceFailsAtOnce() = scenario(
        episodes = mapOf("tt1" to listOf(episode("tt1", 1, NOW - day), episode("tt1", 2, NOW + day))),
    ) {
        sourceAvailable = { false }
        val ep2 = episodes.getValue("tt1")[1]
        app.downloadTitle(ep2)
        settle()
        val record = engine.record(downloadId("12", ep2))!!
        assertEquals(DownloadState.Failed, record.state)
        assertEquals("No downloadable source found.", record.failure)
        assertEquals(1, searches.size)
    }

    @Test fun airTimeMovedLaterWaitsForTheNewTime() = scenario(
        episodes = mapOf("tt1" to listOf(episode("tt1", 1, NOW - day), episode("tt1", 2, NOW + day))),
    ) {
        finish(episodes.getValue("tt1")[0], "finish-1")
        settle()
        val movedTo = NOW + 3 * day
        episodes["tt1"] = listOf(episode("tt1", 1, NOW - day), episode("tt1", 2, movedTo))
        now = NOW + day
        refresh()
        settle()
        assertTrue(searches.isEmpty(), "an episode whose air time moved later is not queued")
        assertEquals(2, detailRequests.size)
        now = movedTo - hour
        refresh()
        settle()
        assertEquals(2, detailRequests.size, "no series request before the moved air time")
        now = movedTo
        refresh()
        settle()
        assertEquals(listOf("tt1:1:2"), searches.map { it.identity.id })
    }

    @Test fun anAirDateWithoutATimeIsQueuedOnceTheDatePasses() = scenario(
        now = LocalDate.parse("2027-01-14").atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        episodes = mapOf("tt1" to listOf(
            episode("tt1", 1, LocalDate.parse("2027-01-13").atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()),
            episode("tt1", 2, dateOnly = "2027-01-15"),
        )),
    ) {
        finish(episodes.getValue("tt1")[0], "finish-1")
        settle()
        now = LocalDate.parse("2027-01-15").atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() - hour
        refresh()
        settle()
        assertTrue(searches.isEmpty())
        now = LocalDate.parse("2027-01-15").atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        refresh()
        settle()
        assertEquals(listOf("tt1:1:2"), searches.map { it.identity.id })
    }

    @Test fun turningSmartDownloadsOffStopsThePendingEpisode() = scenario(
        episodes = mapOf("tt1" to listOf(episode("tt1", 1, NOW - day), episode("tt1", 2, NOW + day))),
    ) {
        finish(episodes.getValue("tt1")[0], "finish-1")
        settle()
        engine.updateSettings(DownloadSettings(keepNextEpisodes = 0))
        settle()
        engine.updateSettings(DownloadSettings(keepNextEpisodes = 1))
        settle()
        now = NOW + day
        refresh()
        settle()
        assertTrue(searches.isEmpty())
        assertEquals(1, detailRequests.size, "a series with its pending episode cleared is not asked for")
    }

    @Test fun aProfileSwitchDoesNotQueueForTheOtherProfile() = scenario(
        episodes = mapOf("tt1" to listOf(episode("tt1", 1, NOW - day), episode("tt1", 2, NOW + day))),
    ) {
        finish(episodes.getValue("tt1")[0], "finish-1")
        settle()
        now = NOW + day
        app.mutable.value = app.mutable.value.copy(selectedProfile = "13")
        refresh()
        settle()
        assertTrue(searches.isEmpty())
        assertEquals(1, detailRequests.size, "the other profile's due series is not requested")
        app.mutable.value = app.mutable.value.copy(selectedProfile = "12")
        refresh()
        settle()
        assertEquals(listOf("tt1:1:2"), searches.map { it.identity.id })
    }

    @Test fun anAlreadyWatchedOrAlreadyDownloadedEpisodeIsNotQueuedAgain() = scenario(
        episodes = mapOf(
            "tt1" to listOf(episode("tt1", 1, NOW - day), episode("tt1", 2, NOW + day, watched = true)),
            "tt2" to listOf(episode("tt2", 1, NOW - day), episode("tt2", 2, NOW + day)),
        ),
        records = listOf(
            DownloadRecord(org.viptv.app.downloads.downloadId("12", episode("tt2", 2, NOW + day)), "12",
                episode("tt2", 2, NOW + day), "Show tt2", DownloadState.Completed, addedAtMillis = 1),
        ),
    ) {
        finish(episodes.getValue("tt1")[0], "finish-1")
        finish(episodes.getValue("tt2")[0], "finish-2")
        settle()
        now = NOW + day
        refresh()
        settle()
        assertTrue(searches.isEmpty(), "a watched episode and an already downloaded one are not queued")
        assertEquals(1, engine.records().count { it.card.identity.id == "tt2:1:2" })
    }

    @Test fun aSeriesRemovedFromContinueWatchingStopsItsPendingEpisode() = scenario(
        episodes = mapOf("tt1" to listOf(episode("tt1", 1, NOW - day), episode("tt1", 2, NOW + day))),
    ) {
        val series = seriesCard("tt1")
        app.mutable.value = app.mutable.value.copy(home = HomeSnapshot(Scope("server", "owner", "12", 1), 1,
            rows = listOf(HomeRow(id = "continue", title = "Continue Watching", provider_id = "library", state = RowState.READY, cards = listOf(series))),
            complete = true))
        finish(episodes.getValue("tt1")[0], "finish-1")
        settle()
        app.removeFromContinueWatching(series)
        settle()
        now = NOW + day
        refresh()
        settle()
        assertTrue(searches.isEmpty())
        assertEquals(1, detailRequests.size)
    }

    @Test fun undoOfRemoveFromContinueWatchingRestoresThePendingEpisode() = scenario(
        episodes = mapOf("tt1" to listOf(episode("tt1", 1, NOW - day), episode("tt1", 2, NOW + day))),
    ) {
        val series = seriesCard("tt1")
        app.mutable.value = app.mutable.value.copy(home = HomeSnapshot(Scope("server", "owner", "12", 1), 1,
            rows = listOf(HomeRow(id = "continue", title = "Continue Watching", provider_id = "library", state = RowState.READY, cards = listOf(series))),
            complete = true))
        finish(episodes.getValue("tt1")[0], "finish-1")
        settle()
        app.removeFromContinueWatching(series)
        settle()
        app.undoRemoveFromContinueWatching()
        settle()
        now = NOW + day
        refresh()
        settle()
        assertEquals(listOf("tt1:1:2"), searches.map { it.identity.id })
    }

    @Test fun deletingAllDownloadsOfASeriesDropsItsPendingEntry() = scenario(
        episodes = mapOf("tt1" to listOf(episode("tt1", 1, NOW - day), episode("tt1", 2, NOW + day))),
        records = listOf(
            DownloadRecord(downloadId("12", episode("tt1", 1, NOW - day)), "12", episode("tt1", 1, NOW - day),
                "Show tt1", DownloadState.Completed, addedAtMillis = 1),
        ),
    ) {
        finish(episodes.getValue("tt1")[0], "finish-1")
        settle()
        app.deleteSeriesDownloads(engine.items.value)
        settle()
        assertTrue(engine.records().isEmpty())
        now = NOW + day
        refresh()
        settle()
        assertTrue(searches.isEmpty())
        assertEquals(1, detailRequests.size)
    }

    @Test fun deletingOneEpisodeKeepsItsSeriesPendingEntry() = scenario(
        episodes = mapOf("tt1" to listOf(episode("tt1", 1, NOW - day), episode("tt1", 2, NOW + day))),
        records = listOf(
            DownloadRecord(downloadId("12", episode("tt1", 1, NOW - day)), "12", episode("tt1", 1, NOW - day),
                "Show tt1", DownloadState.Completed, addedAtMillis = 1),
        ),
    ) {
        finish(episodes.getValue("tt1")[0], "finish-1")
        settle()
        engine.delete(engine.items.value.single().id)
        settle()
        assertTrue(engine.records().isEmpty())
        now = NOW + day
        refresh()
        settle()
        assertEquals(listOf("tt1:1:2"), searches.map { it.identity.id })
    }

    @Test fun severalSeriesDueAtOnceAreQueuedOneAfterAnother() = scenario(
        episodes = mapOf(
            "tt1" to listOf(episode("tt1", 1, NOW - day), episode("tt1", 2, NOW + day)),
            "tt2" to listOf(episode("tt2", 1, NOW - day), episode("tt2", 2, NOW + day)),
        ),
    ) {
        finish(episodes.getValue("tt1")[0], "finish-1")
        finish(episodes.getValue("tt2")[0], "finish-2")
        settle()
        maxParallelDetails = 0
        now = NOW + day
        refresh()
        settle()
        assertEquals(setOf("tt1:1:2", "tt2:1:2"), searches.map { it.identity.id }.toSet())
        assertEquals(1, maxParallelDetails, "due series are asked for one after another")
        assertEquals(listOf("tt1", "tt2"), detailRequests.drop(2))
    }

    @Test fun aQueuedSmartEpisodeStillWaitsForWifi() = scenario(
        episodes = mapOf("tt1" to listOf(episode("tt1", 1, NOW - day), episode("tt1", 2, NOW + day))),
        network = DownloadNetwork.Metered,
    ) {
        finish(episodes.getValue("tt1")[0], "finish-1")
        settle()
        now = NOW + day
        refresh()
        settle()
        assertTrue(searches.isEmpty(), "metered network with Wi-Fi only does not start the download")
        val record = engine.records().single()
        assertEquals("tt1:1:2", record.card.identity.id)
        assertTrue(record.state != DownloadState.Completed && record.state != DownloadState.Downloading && record.state != DownloadState.Resolving)
        network.value = DownloadNetwork.Unmetered
        settle()
        assertEquals(listOf("tt1:1:2"), searches.map { it.identity.id })
    }

    @Test fun noNetworkAtAirTimeKeepsThePendingEpisodeForTheNextRefresh() = scenario(
        episodes = mapOf("tt1" to listOf(episode("tt1", 1, NOW - day), episode("tt1", 2, NOW + day))),
    ) {
        finish(episodes.getValue("tt1")[0], "finish-1")
        settle()
        now = NOW + day
        validated.value = false
        network.value = DownloadNetwork.None
        refresh()
        settle()
        assertTrue(searches.isEmpty())
        assertTrue(engine.records().isEmpty(), "nothing is queued without a network")
        validated.value = true
        network.value = DownloadNetwork.Unmetered
        refresh()
        settle()
        assertEquals(listOf("tt1:1:2"), searches.map { it.identity.id })
    }
}
