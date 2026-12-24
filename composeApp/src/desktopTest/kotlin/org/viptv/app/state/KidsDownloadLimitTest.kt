package org.viptv.app.state

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import org.viptv.app.ControllerClock
import org.viptv.app.EngineRequests
import org.viptv.app.FakeDownloads
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.ServerProfile
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadSettings
import org.viptv.app.downloads.DownloadSink
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.DownloadVerdict
import org.viptv.app.downloads.downloadId
import org.viptv.app.downloads.record
import org.viptv.app.parentFixture
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.EpisodeSeason
import org.viptv.engine.wire.MediaIdentity
import java.io.IOException
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class KidsDownloadLimitTest {
    private val base = mapOf("library" to "4", "configuration" to "2", "addons" to "a1", "policy" to "3", "preferences" to "1",
        "profiles" to "7.0", "home" to "h1")

    private object Store : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private class Files : DownloadFiles {
        val stored = mutableMapOf<String, ByteArray>()
        private var book: String? = null
        override fun size(name: String) = stored[name]?.size?.toLong() ?: 0L
        override fun open(name: String, append: Boolean) = object : DownloadSink {
            init { if (!append) stored[name] = ByteArray(0) }
            override fun write(bytes: ByteArray, count: Int) { stored[name] = stored.getValue(name) + bytes.copyOf(count) }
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

    private fun movie(id: String) = Card(MediaIdentity(id, "movie", emptyList()), provider_id = "catalog", title = id, badges = emptyList())

    private val series = Card(MediaIdentity("lantern-road", "series", emptyList()), provider_id = "catalog", title = "lantern-road", badges = emptyList())

    private fun episode(number: Long) = Card(
        MediaIdentity("lantern-road:1:$number", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, number)),
        provider_id = "catalog", title = "episode-$number", badges = emptyList(), parent_identity = series.identity)

    private fun saved(id: String, profile: String = "12") = saved(movie(id), profile)

    private fun saved(card: Card, profile: String = "12") = DownloadRecord(id = downloadId(profile, card), profileId = profile, card = card,
        state = DownloadState.Completed, bytesDone = 10, bytesTotal = 10, subtitlesFetched = true, segments = emptyList(), addedAtMillis = 1)

    private fun unfinished(id: String) = saved(id).copy(state = DownloadState.Queued, bytesDone = 0, url = "https://cdn.test/$id")

    private inner class Server {
        var revisions = base
        var refused = emptySet<String>()
        var silent = emptySet<String>()
        var episodes = emptyList<Card>()
        var kids = true
        var away = false
        var drifts = false
        val requests = EngineRequests<String>()

        fun limitMoves(policy: String, refused: Set<String>) {
            revisions = base + ("policy" to policy)
            this.refused = refused
        }

        suspend fun answer(scope: MockRequestHandleScope, request: HttpRequestData): HttpResponseData = with(scope) {
            val path = request.url.encodedPath
            requests += path
            if (away) throw IOException("offline")
            if (drifts && path == "/api/profiles/12/revisions") revisions = base + ("policy" to "${revisions.getValue("policy")}1")
            val title = path.substringAfterLast('/')
            when {
                request.url.host == "cdn.test" && request.headers[HttpHeaders.Range] == "bytes=4-" -> respond(ByteArray(6), HttpStatusCode.PartialContent,
                    headersOf(HttpHeaders.ContentRange, "bytes 4-9/10"))
                request.url.host == "cdn.test" -> respond(ByteChannel(autoFlush = true).also { it.writeFully(ByteArray(4)) }, HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentLength, "10"))
                path == "/api/profiles/12/revisions" -> json(revisionsJson().toString())
                path == "/api/bootstrap" -> json(buildJsonObject {
                    put("identity", buildJsonObject {
                        put("profiles", buildJsonArray { add(buildJsonObject { put("id", "12"); put("name", "Child") }) })
                        put("profile_id", "12")
                    })
                    put("integrations", JsonArray(emptyList()))
                    put("profile_management", Json.encodeToJsonElement(management(kids)))
                    put("revisions", revisionsJson())
                }.toString())
                path.startsWith("/api/meta/") && title in silent -> json("{}", HttpStatusCode.BadGateway)
                path.startsWith("/api/meta/") && title in refused -> json("""{"error":"This title is unavailable in this kids profile"}""", HttpStatusCode.Forbidden)
                path.startsWith("/api/meta/series/") -> json(Json.encodeToString(DetailSnapshot(item = series, episodes = episodes,
                    seasons = listOf(EpisodeSeason(1, episodes.size.toLong(), 0)))))
                path.startsWith("/api/meta/") -> json(Json.encodeToString(DetailSnapshot(item = movie(title), episodes = emptyList())))
                else -> json("{}")
            }
        }

        private fun revisionsJson() = JsonObject(revisions.mapValues { JsonPrimitive(it.value) })
        private fun MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
            respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
    }

    private fun management(kids: Boolean) = parentFixture().copy(profiles = listOf(ServerProfile("12", "Child", kids = kids), ServerProfile("13", "Parent")))

    private inner class Device(private val clock: ControllerClock, val server: Server, val files: Files) {
        private val time = TestTimeSource()
        private val client = clock.server { request -> server.answer(this, request) }
        private val transfers = HttpClient(MockEngine) {
            engine { dispatcher = clock.scope.coroutineContext[ContinuationInterceptor] as CoroutineDispatcher; addHandler { server.answer(this, it) } }
        }
        val network = MutableStateFlow(if (server.away) DownloadNetwork.None else DownloadNetwork.Unmetered)
        var wallClock = FakeDownloads.NOW
        val engine = DownloadEngine(files, transfers, network, clock.scope, clock = { wallClock }, saveDelayMillis = 10)
        val controller = ApplicationController(clock.scope, Store, downloads = engine, freshness = Freshness(time)).also {
            it.connection = RemoteConnection("https://watch.example", Store, client, browserMode = false)
            it.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "12", profileManagement = management(server.kids))
            it.freshness.homeBuilt(server.revisions)
        }
        val state get() = controller.state.value

        init { clock.settle() }

        fun does(action: ApplicationController.() -> Unit) = clock.act { controller.action() }
        fun waits(duration: Duration) { time += duration; wallClock += duration.inWholeMilliseconds; clock.pass(duration) }
        fun opensDownloads() { waits(3.seconds); does { navigate(Screen.Home) }; does { navigate(Screen.Downloads) } }
        fun plays(id: String) = does { playDownload(downloadId("12", movie(id))) }
        fun listed() = state.downloads.map { it.card.title }
        fun asked(id: String) = server.requests.count { it.startsWith("/api/meta/") && it.endsWith("/$id") }
        fun fetched(id: String) = server.requests.count { it == "/$id" }
        fun kept(id: String) = files.stored[saved(id).fileName]?.size
    }

    private fun store(vararg records: DownloadRecord, settings: DownloadSettings = DownloadSettings(), limited: Map<String, String> = emptyMap()) = Files().also { files ->
        records.forEach { files.write(it.fileName, ByteArray(it.bytesDone.toInt())) }
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records.toList(), settings.record(), limited = limited)))
    }

    private fun Files.device(server: Server = Server(), test: Device.() -> Unit): Unit =
        ControllerClock().use { clock -> Device(clock, server, this).test() }

    private fun device(vararg records: DownloadRecord, server: Server = Server(), settings: DownloadSettings = DownloadSettings(),
        limited: Map<String, String> = emptyMap(), test: Device.() -> Unit): Unit =
        store(*records, settings = settings, limited = limited).device(server, test)

    @Test fun aDownloadAboveTheNewLimitIsNeitherListedNorPlayable() = device(saved("kite-club"), saved("night-harbour")) {
        assertEquals(listOf("kite-club", "night-harbour"), listed())
        server.limitMoves("4", refused = setOf("night-harbour"))
        opensDownloads()
        assertEquals(listOf("kite-club"), listed())

        plays("night-harbour")
        assertNull(state.playback)
        assertEquals(Screen.Downloads, state.screen)

        plays("kite-club")
        assertNotNull(state.playback)
    }

    @Test fun raisingTheLimitBringsTheDownloadBackWithoutAnotherTransfer() = device(saved("night-harbour")) {
        server.limitMoves("4", refused = setOf("night-harbour"))
        opensDownloads()
        assertEquals(emptyList(), listed())
        assertEquals(10, kept("night-harbour"))

        server.limitMoves("5", refused = emptySet())
        waits(20.seconds)
        opensDownloads()
        assertEquals(listOf("night-harbour"), listed())
        assertEquals(0, fetched("night-harbour"))
        plays("night-harbour")
        assertNotNull(state.playback)
    }

    @Test fun aRunningDownloadStopsWithoutLosingItsBytesAndGoesOnOnceAllowed() = device(unfinished("night-harbour")) {
        assertEquals(1, fetched("night-harbour"))
        assertEquals(DownloadState.Downloading, state.downloads.single().state)

        server.limitMoves("4", refused = setOf("night-harbour"))
        waits(31.seconds)
        assertEquals(emptyList(), listed())
        assertTrue(engine.withheld(saved("night-harbour").id))
        waits(2.minutes)
        assertEquals(4, kept("night-harbour"))
        assertEquals(1, fetched("night-harbour"))

        server.limitMoves("5", refused = emptySet())
        opensDownloads()
        assertEquals(DownloadState.Completed, state.downloads.single().state)
        assertEquals(10, kept("night-harbour"))
        assertEquals(2, fetched("night-harbour"))
    }

    @Test fun aPlayingDownloadClosesOnceTheTitleIsRefused() = device(saved("kite-club"), saved("night-harbour")) {
        opensDownloads()
        plays("night-harbour")
        assertEquals(Screen.Player, state.screen)
        waits(1.minutes)
        assertEquals(Screen.Player, state.screen)

        server.limitMoves("4", refused = setOf("night-harbour"))
        waits(31.seconds)
        assertEquals(Screen.Downloads, state.screen)
        assertNull(state.playback)
        assertNull(state.detail)
        assertEquals(DOWNLOAD_NOT_ALLOWED, state.notice?.text)
        does { navigateBack() }
        assertTrue(state.screen !in setOf(Screen.Player, Screen.Details, Screen.Sources), "Back opened ${state.screen}")
    }

    @Test fun aRefusedTitlePlayedFromItsPageClosesToThePageBeforeIt() = device(saved("night-harbour")) {
        opensDownloads()
        does { open(movie("night-harbour")) }
        assertEquals(Screen.Details, state.screen)
        plays("night-harbour")
        waits(1.seconds)
        assertEquals(Screen.Player, state.screen)

        server.limitMoves("4", refused = setOf("night-harbour"))
        waits(31.seconds)
        assertEquals(Screen.Downloads, state.screen)
        assertNull(state.detail)
        assertEquals(DOWNLOAD_NOT_ALLOWED, state.notice?.text)
    }

    @Test fun aPlayingDownloadThatStaysAllowedPlaysOn() = device(saved("kite-club"), saved("night-harbour")) {
        opensDownloads()
        plays("kite-club")
        val playing = assertNotNull(state.playback)

        server.limitMoves("4", refused = setOf("night-harbour"))
        waits(2.minutes)
        assertEquals(playing.id, state.playback?.id)
        assertEquals(Screen.Player, state.screen)
        assertEquals(listOf("kite-club"), listed())
    }

    @Test fun theLastKnownLimitHoldsOfflineAfterARestart() {
        val files = store(saved("kite-club"), saved("night-harbour"))
        files.device {
            server.limitMoves("4", refused = setOf("night-harbour"))
            opensDownloads()
            waits(1.seconds)
        }
        files.device(Server().apply { away = true }) {
            assertEquals(listOf("kite-club"), listed())
            opensDownloads()
            waits(1.minutes)
            assertEquals(listOf("kite-club"), listed())
            plays("night-harbour")
            assertNull(state.playback)
            plays("kite-club")
            assertNotNull(state.playback)
        }
    }

    @Test fun withoutAnAnswerTheLastVerdictStaysAndTheTitleIsAskedAgain() = device(saved("night-harbour")) {
        server.limitMoves("4", refused = emptySet())
        opensDownloads()
        assertEquals(1, asked("night-harbour"))

        server.limitMoves("5", refused = setOf("night-harbour"))
        server.silent = setOf("night-harbour")
        waits(20.seconds)
        opensDownloads()
        assertEquals(listOf("night-harbour"), listed())

        server.silent = emptySet()
        waits(1.minutes)
        assertEquals(emptyList(), listed())
    }

    @Test fun aTitleTheServerNeverAnsweredForStaysOffAKidsProfile() = device(saved("kite-club"), saved("night-harbour"),
        server = Server().apply { silent = setOf("night-harbour") }) {
        opensDownloads()
        assertEquals(listOf("kite-club"), listed())
        assertEquals(10, kept("night-harbour"))

        server.silent = emptySet()
        waits(1.minutes)
        assertEquals(listOf("kite-club", "night-harbour"), listed())
    }

    @Test fun anUnlimitedProfileKeepsItsPageAndAsksNothing() = device(saved("kite-club"), saved("night-harbour"),
        server = Server().apply { kids = false }) {
        server.limitMoves("4", refused = setOf("night-harbour"))
        opensDownloads()
        waits(1.minutes)
        assertEquals(listOf("kite-club", "night-harbour"), listed())
        assertEquals(0, asked("night-harbour"))
        plays("night-harbour")
        assertNotNull(state.playback)
    }

    @Test fun aProfileWithoutALimitStillSeesWhatTheKidsProfileMayNotWatch() = device(saved("kite-club"), saved("night-harbour")) {
        server.limitMoves("4", refused = setOf("night-harbour"))
        opensDownloads()
        assertEquals(listOf("kite-club"), listed())

        does { updateState { it.copy(selectedProfile = "13") } }
        assertEquals(listOf("kite-club", "night-harbour"), listed())
        does { updateState { it.copy(selectedProfile = "12") } }
        assertEquals(listOf("kite-club"), listed())
    }

    @Test fun aProfileThatStopsBeingAKidsProfileGetsEveryDownloadBack() = device(saved("night-harbour")) {
        server.limitMoves("4", refused = setOf("night-harbour"))
        opensDownloads()
        assertEquals(emptyList(), listed())

        server.kids = false
        server.limitMoves("5", refused = emptySet())
        opensDownloads()
        assertEquals(listOf("night-harbour"), listed())
    }

    @Test fun theWatchedCleanUpLeavesAWithheldFileAlone() = device(saved("night-harbour").copy(watchedAtMillis = FakeDownloads.NOW),
        settings = DownloadSettings(deleteWatchedAfterMillis = 1.days.inWholeMilliseconds)) {
        server.limitMoves("4", refused = setOf("night-harbour"))
        opensDownloads()
        wallClock += 30.days.inWholeMilliseconds
        waits(2.minutes)
        assertEquals(10, kept("night-harbour"))

        server.limitMoves("5", refused = emptySet())
        opensDownloads()
        waits(2.minutes)
        assertEquals(listOf("night-harbour"), listed())
        assertEquals(10, kept("night-harbour"))
    }

    @Test fun aNewDownloadNeverTakesTheSpaceOfAWithheldFile() = device(
        saved("night-harbour").copy(watchedAtMillis = FakeDownloads.NOW, verdict = DownloadVerdict("3", allowed = false)),
        unfinished("kite-club").copy(verdict = DownloadVerdict("3", allowed = true)), limited = mapOf("12" to "3"), settings = DownloadSettings(storageLimitBytes = 12)) {
        waits(1.minutes)
        assertEquals(DownloadState.WaitingForSpace, state.downloads.single().state)
        assertEquals(10, kept("night-harbour"))
    }

    @Test fun onlyTheRefusedEpisodesOfASeriesLeave() = device(saved(episode(1)), saved(episode(2)), saved(episode(3)),
        server = Server().apply { episodes = listOf(episode(1), episode(2), episode(3)) }) {
        opensDownloads()
        assertEquals(listOf("episode-1", "episode-2", "episode-3"), listed())

        server.episodes = listOf(episode(1), episode(3))
        server.limitMoves("4", refused = emptySet())
        waits(20.seconds)
        opensDownloads()
        assertEquals(listOf("episode-1", "episode-3"), listed())
    }

    @Test fun aPolicyThatKeepsMovingIsAskedAboutLessAndLess() = device(saved("night-harbour"), server = Server().apply { drifts = true }) {
        opensDownloads()
        waits(5.minutes)
        assertTrue(asked("night-harbour") in 3..7, "asked ${asked("night-harbour")} times")
        assertEquals(listOf("night-harbour"), listed())
    }
}
