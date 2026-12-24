package org.viptv.app.state

import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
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
import org.viptv.app.downloads.downloadId
import org.viptv.app.downloads.record
import org.viptv.app.parentFixture
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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

    private fun saved(id: String, profile: String = "12") = DownloadRecord(id = downloadId(profile, movie(id)), profileId = profile, card = movie(id),
        state = DownloadState.Completed, bytesDone = 10, bytesTotal = 10, subtitlesFetched = true, segments = emptyList(), addedAtMillis = 1)

    private inner class Server {
        var revisions = base
        var refused = emptySet<String>()
        val requests = EngineRequests<String>()

        fun limitMoves(policy: String, refused: Set<String>) {
            revisions = base + ("policy" to policy)
            this.refused = refused
        }

        suspend fun answer(scope: MockRequestHandleScope, request: HttpRequestData): HttpResponseData = with(scope) {
            val path = request.url.encodedPath
            requests += path
            val title = path.substringAfterLast('/')
            when {
                request.url.host == "cdn.test" -> respond(ByteChannel(autoFlush = true).also { it.writeFully(ByteArray(4)) }, HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentLength, "10"))
                path == "/api/profiles/12/revisions" -> json(revisionsJson().toString())
                path == "/api/bootstrap" -> json(buildJsonObject {
                    put("identity", buildJsonObject {
                        put("profiles", buildJsonArray { add(buildJsonObject { put("id", "12"); put("name", "Child") }) })
                        put("profile_id", "12")
                    })
                    put("integrations", JsonArray(emptyList()))
                    put("profile_management", Json.encodeToJsonElement(management(kids = true)))
                    put("revisions", revisionsJson())
                }.toString())
                path.startsWith("/api/meta/") && title in refused -> json("""{"error":"This title is unavailable in this kids profile"}""", HttpStatusCode.Forbidden)
                path.startsWith("/api/meta/") -> json(Json.encodeToString(DetailSnapshot(item = movie(title), episodes = emptyList())))
                else -> json("{}")
            }
        }

        private fun revisionsJson() = JsonObject(revisions.mapValues { JsonPrimitive(it.value) })
        private fun MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
            respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
    }

    private fun management(kids: Boolean) = parentFixture().copy(profiles = listOf(ServerProfile("12", "Child", kids = kids)))

    private inner class Device(private val clock: ControllerClock, val server: Server, val files: Files) {
        private val time = TestTimeSource()
        private val client = clock.server { request -> server.answer(this, request) }
        val network = MutableStateFlow(DownloadNetwork.Unmetered)
        val engine = DownloadEngine(files, client, network, clock.scope, clock = { FakeDownloads.NOW }, saveDelayMillis = 10)
        val controller = ApplicationController(clock.scope, Store, downloads = engine, freshness = Freshness(time)).also {
            it.connection = RemoteConnection("https://watch.example", Store, client, browserMode = false)
            it.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "12", profileManagement = management(kids = true))
            it.freshness.homeBuilt(server.revisions)
        }
        val state get() = controller.state.value

        init { clock.settle() }

        fun does(action: ApplicationController.() -> Unit) = clock.act { controller.action() }
        fun opensDownloads() { time += 3.seconds; does { navigate(Screen.Downloads) } }
        fun listed() = state.downloads.map { it.card.title }
    }

    private fun device(vararg records: DownloadRecord, server: Server = Server(), settings: DownloadSettings = DownloadSettings(), test: Device.() -> Unit) {
        val files = Files()
        records.forEach { files.write(it.fileName, ByteArray(it.bytesDone.toInt())) }
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records.toList(), settings.record())))
        ControllerClock().use { clock -> Device(clock, server, files).test() }
    }

    @Test fun aDownloadAboveTheNewLimitIsNeitherListedNorPlayable() = device(saved("kite-club"), saved("night-harbour")) {
        assertEquals(listOf("kite-club", "night-harbour"), listed())
        server.limitMoves("4", refused = setOf("night-harbour"))
        opensDownloads()
        assertEquals(listOf("kite-club"), listed())

        does { playDownload(downloadId("12", movie("night-harbour"))) }
        assertNull(state.playback)
        assertEquals(Screen.Downloads, state.screen)

        does { playDownload(downloadId("12", movie("kite-club"))) }
        assertNotNull(state.playback)
    }
}
