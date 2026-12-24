package org.viptv.app.state

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.viptv.app.ControllerClock
import org.viptv.app.EngineRequests
import org.viptv.app.FakeDownloads
import org.viptv.app.MemoryDownloadFiles
import org.viptv.app.connection.DeviceCapability
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedNavigation
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.ServerProfile
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadSettings
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.PendingNext
import org.viptv.app.downloads.downloadId
import org.viptv.app.downloads.record
import org.viptv.app.parentFixture
import org.viptv.app.player.PlayerFact
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class DownloadServerTest {
    private val movie = FakeDownloads.movie("night-harbour", "night-harbour")
    private val id = downloadId("12", movie)
    private val record = DownloadRecord(id, "12", movie, state = DownloadState.Completed, bytesDone = 10, bytesTotal = 10,
        subtitlesFetched = true, segments = emptyList(), addedAtMillis = 1)

    private class Store : RemoteSessionStore {
        var saved: SavedRemoteSession? = null
        var last: Profile? = null
        override suspend fun read() = saved
        override suspend fun save(session: SavedRemoteSession) { saved = session }
        override suspend fun clear() { saved = null; last = null }
        override suspend fun lastProfile() = last
        override suspend fun saveLastProfile(profile: Profile) { last = profile }
    }

    private class Server(var id: String?, val viewer: String) {
        val requests = EngineRequests<Pair<String, String>>()
        val progress get() = requests.filter { it.first == "/api/profiles/12/progress" }
            .map { Json.parseToJsonElement(it.second).jsonObject.getValue("record").jsonObject.getValue("position_millis").jsonPrimitive.long }

        fun answer(scope: MockRequestHandleScope, request: HttpRequestData): HttpResponseData = with(scope) {
            val path = request.url.encodedPath
            requests += path to (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
            val (body, status) = when (path) {
                "/api/auth/device/login" -> """{"access_token":"a0","refresh_token":"r0","session_id":"s"}""" to HttpStatusCode.OK
                "/api/auth/device/refresh" -> """{"access_token":"a1","refresh_token":"r1","session_id":"s"}""" to HttpStatusCode.OK
                "/api/v4/boot" -> "{}" to HttpStatusCode.NotFound
                "/api/bootstrap" -> buildJsonObject {
                    put("identity", buildJsonObject {
                        put("profiles", buildJsonArray { add(buildJsonObject { put("id", "12"); put("name", viewer) }) })
                        put("profile_id", "12")
                    })
                    put("profile_management", Json.encodeToJsonElement(parentFixture().copy(profiles = listOf(ServerProfile("12", viewer, kids = false)))))
                    id?.let { put("server_id", it) }
                }.toString() to HttpStatusCode.OK
                else -> "{}" to HttpStatusCode.OK
            }
            respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
        }
    }

    private inner class Device(val clock: ControllerClock, val servers: Map<String, Server>, book: DownloadBook) {
        val files = MemoryDownloadFiles().also { files ->
            files.write(record.fileName, ByteArray(10))
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), book))
        }
        val store = Store()
        val network = MutableStateFlow(DownloadNetwork.Unmetered)
        val engine = DownloadEngine(files, HttpClient(MockEngine { throw IOException("no transfer") }), network, clock.scope, saveDelayMillis = 10)
        val controller = controller(engine)
        val state get() = controller.state.value

        fun controller(downloads: DownloadEngine) = ApplicationController(clock.scope, store, downloads = downloads, reconnectDelays = listOf(5_000L),
            remoteFactory = { origin, storage ->
                val server = servers.getValue(origin)
                RemoteConnection(origin, storage, clock.server { request ->
                    if (network.value == DownloadNetwork.None) throw IOException("offline")
                    server.answer(this, request)
                }, browserMode = false)
            }).also { it.capability = { DeviceCapability() } }

        fun does(action: ApplicationController.() -> Unit) = clock.act { controller.action() }
        fun signsIn(origin: String) { does { connect(origin, "viewer", "password") }; clock.pass(1.seconds); assertEquals("12", state.selectedProfile) }
        fun signsOut() { does { signOut() }; clock.pass(1.seconds); assertEquals(Screen.Connect, state.screen) }
        fun changes(kind: DownloadNetwork) { network.value = kind; clock.pass(1.seconds) }
        fun listed() = state.downloads.map { it.id }

        fun watchesOffline(positionMillis: Long) {
            changes(DownloadNetwork.None)
            does { playDownload(id) }
            assertNotNull(state.playback)
            does { observePlayback(PlayerFact.Progress(positionMillis, 1_000_000)) }
            does { saveProgress(false) }
            does { closePlayer() }
            assertEquals(positionMillis, engine.pendingProgress().last().positionMillis)
        }
    }

    private fun device(home: Server = Server("id-home", "Ada"), away: Server = Server("id-away", "Ben"), extra: Map<String, Server> = emptyMap(),
        book: DownloadBook = DownloadBook(listOf(record)), test: Device.() -> Unit) =
        ControllerClock().use { clock -> Device(clock, mapOf(HOME to home, AWAY to away) + extra, book).test() }

    @Test fun anotherServersProfileWithTheSameNumberNeverListsPlaysOrSyncsADownload() {
        val home = Server("id-home", "Ada")
        val away = Server("id-away", "Ben")
        val series = FakeDownloads.movie("lantern-road", "lantern-road")
        val next = PendingNext("12", series, "lantern-road", anchor = series, airAtMillis = 9_000_000_000_000)
        device(home, away, book = DownloadBook(listOf(record), settings = DownloadSettings(keepNextEpisodes = 1).record(), pendingNext = listOf(next))) {
            signsIn(HOME)
            assertEquals(listOf(id), listed())
            watchesOffline(600_000)
            signsOut()

            changes(DownloadNetwork.Unmetered)
            signsIn(AWAY)
            clock.pass(30.seconds)
            assertEquals(emptyList(), listed())
            assertEquals(emptyList(), engine.pendingProgress())
            assertEquals(emptyList(), engine.pendingNext())
            assertNull(engine.localFile(id))
            does { playDownload(id) }
            assertNull(state.playback)
            assertEquals(emptyList(), away.progress)
            assertEquals(10, files.size(record.fileName))
            assertEquals(1, engine.overview.value.otherServers?.count)
            signsOut()

            signsIn(HOME)
            clock.pass(30.seconds)
            assertEquals(listOf(id), listed())
            assertEquals(listOf(600_000L), home.progress)
            assertEquals(emptyList(), engine.pendingProgress())
            assertEquals(listOf(next), engine.pendingNext())
            assertEquals(emptyList(), away.progress)
            does { playDownload(id) }
            assertNotNull(state.playback)
        }
    }

    @Test fun theSameTitleSavedOnBothServersStaysTwoDownloads() = device {
        signsIn(HOME)
        signsOut()
        signsIn(AWAY)
        does { downloadTitle(movie) }
        val saved = state.downloads.single()
        assertTrue(saved.id != id, "the second server's download took over the first one's id")
        does { downloads!!.delete(saved.id) }
        clock.pass(1.seconds)
        assertEquals(10, files.size(record.fileName))
        signsOut()
        signsIn(HOME)
        assertEquals(listOf(id), listed())
    }

    @Test fun anOfflineStartOpensOnlyTheSavedServersDownloads() = device {
        signsIn(HOME)
        signsOut()
        signsIn(AWAY)
        clock.pass(1.seconds)
        does { disconnect() }
        changes(DownloadNetwork.None)
        assertNotNull(store.saved)

        val restarted = controller(DownloadEngine(files, HttpClient(MockEngine { throw IOException("no transfer") }), network, clock.scope, saveDelayMillis = 10))
        clock.act { restarted.restore() }
        clock.pass(1.seconds)
        assertEquals(emptyList(), restarted.state.value.downloads)
        assertTrue(restarted.state.value.screen != Screen.Downloads, "opened another server's downloads")
        clock.act { restarted.disconnect() }
    }

    @Test fun anOfflineStartListsTheLastProfilesDownloads() = device {
        signsIn(HOME)
        clock.pass(1.seconds)
        does { disconnect() }
        changes(DownloadNetwork.None)

        val restarted = controller(DownloadEngine(files, HttpClient(MockEngine { throw IOException("no transfer") }), network, clock.scope, saveDelayMillis = 10))
        clock.act { restarted.restore() }
        clock.pass(1.seconds)
        assertEquals(Screen.Downloads, restarted.state.value.screen)
        assertEquals(listOf(id), restarted.state.value.downloads.map { it.id })
        assertEquals("Ada", restarted.state.value.currentProfile?.name)

        clock.act { restarted.changeServer() }
        assertEquals(KeptServer(HOME, device = false, restricted = false), restarted.heldSession.value?.server)
        assertEquals(emptyList(), restarted.state.value.downloads)
        clock.act { restarted.returnToServer() }
        assertEquals(Screen.Downloads, restarted.state.value.screen)
        assertEquals(listOf(id), restarted.state.value.downloads.map { it.id })
        clock.act { restarted.disconnect() }
    }

    @Test fun changingServerLeavesTheDownloadsWithTheOldOne() = device {
        signsIn(HOME)
        does { changeServer() }
        assertEquals(Screen.Connect, state.screen)
        assertEquals(emptyList(), listed())
        does { playDownload(id) }
        assertNull(state.playback)
        does { returnToServer() }
        assertEquals(listOf(id), listed())
        assertNull(engine.overview.value.otherServers)

        does { changeServer() }
        signsIn(AWAY)
        assertEquals(emptyList(), listed())
        assertEquals(1, engine.overview.value.otherServers?.count)
        does { playDownload(id) }
        assertNull(state.playback)

        does { changeServer() }
        signsIn(HOME)
        assertEquals(listOf(id), listed())
        assertNull(engine.overview.value.otherServers)
    }

    @Test fun changingToTheSameServersNewAddressKeepsWhatTheProfilesRemembered() {
        val home = Server("id-home", "Ada")
        device(home, extra = mapOf(MOVED to home)) {
            signsIn(HOME)
            does { sourceMemory.rememberChannel("12", "channel-1") }
            does { changeServer() }
            signsIn(MOVED)
            assertEquals(listOf("channel-1"), controller.sourceMemory.recentChannels("12"))
            assertEquals(listOf(id), listed())

            does { changeServer() }
            signsIn(AWAY)
            assertEquals(emptyList(), controller.sourceMemory.recentChannels("12"))
        }
    }

    @Test fun aServerThatStartsSendingAnIdKeepsItsDownloads() {
        val home = Server(null, "Ada")
        device(home, extra = mapOf(MOVED to home)) {
            signsIn(HOME)
            watchesOffline(300_000)
            signsOut()
            changes(DownloadNetwork.Unmetered)
            signsIn(AWAY)
            assertEquals(1, engine.overview.value.otherServers?.count)
            signsOut()

            home.id = "id-home"
            for (address in listOf(HOME, MOVED)) {
                signsIn(address)
                clock.pass(30.seconds)
                assertEquals(listOf(id), listed(), address)
                assertNull(engine.overview.value.otherServers, address)
                assertEquals(listOf(300_000L), home.progress, address)
                signsOut()
            }
        }
    }

    @Test fun aServerThatMovedKeepsItsDownloads() {
        val home = Server("id-home", "Ada")
        device(home, extra = mapOf(MOVED to home)) {
            signsIn(HOME)
            watchesOffline(300_000)
            signsOut()
            changes(DownloadNetwork.Unmetered)
            signsIn(MOVED)
            clock.pass(30.seconds)
            assertEquals(listOf(id), listed())
            assertNull(engine.overview.value.otherServers)
            assertEquals(listOf(300_000L), home.progress)
        }
    }

    @Test fun aServerWithoutAnIdIsKnownByItsAddress() = device(home = Server(null, "Ada"), away = Server(null, "Ben")) {
        signsIn(HOME)
        assertEquals(listOf(id), listed())
        signsOut()
        signsIn(AWAY)
        assertEquals(emptyList(), listed())
        signsOut()
        signsIn(HOME)
        assertEquals(listOf(id), listed())
    }

    @Test fun signingInElsewhereAfterAnExpiredSessionClearsWhatTheProfilesRemembered() = device {
        signsIn(HOME)
        does { sourceMemory.rememberChannel("12", "channel-1") }
        does { expireSession(connection, null) }
        signsIn(HOME)
        assertEquals(listOf("channel-1"), controller.sourceMemory.recentChannels("12"))

        does { expireSession(connection, null) }
        signsIn(AWAY)
        assertEquals(emptyList(), controller.sourceMemory.recentChannels("12"))
    }

    @Test fun thePageToReopenAfterAnUpdateStaysWithItsServer() = device {
        val route = Json.encodeToString(ReopenRoute.serializer(), ReopenRoute("12", SavedNavigation(Screen.Search.name, search = "lantern")))
        signsIn(HOME)
        does { expireSession(connection, null) }
        does { reopenAfterUpdate(route) }
        signsIn(HOME)
        does { resumeNavigation() }
        assertEquals("lantern", state.searchTerm)

        does { expireSession(connection, null) }
        does { reopenAfterUpdate(route) }
        signsIn(AWAY)
        does { resumeNavigation() }
        assertEquals(Screen.Home, state.screen)
        assertEquals("", state.searchTerm)
    }

    private companion object {
        const val HOME = "https://home.example"
        const val AWAY = "https://away.example"
        const val MOVED = "https://new-home.example"
    }
}
