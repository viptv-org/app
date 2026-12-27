package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import org.viptv.app.connection.DeviceCapability
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.NativeLocalConnection
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.Profile
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.ServerIdentity
import org.viptv.app.connection.configureTransport
import org.viptv.app.downloads.DOWNLOAD_ONLY_STREAMS
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadOwner
import org.viptv.app.downloads.DownloadPhase
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadRequest
import org.viptv.app.downloads.DownloadSettings
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.SOURCE_STOPPED
import org.viptv.app.downloads.downloadId
import org.viptv.app.player.ProviderSubtitleDiscovery
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.chooseDownloadSource
import org.viptv.app.state.disconnect
import org.viptv.app.state.downloadTitle
import org.viptv.app.state.pickDownloadSource
import org.viptv.app.state.playDownload
import org.viptv.app.state.selectProfile
import org.viptv.app.state.useLocal
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class DownloadsWithoutAccountTest {
    private val bytes = ByteArray(4096) { (it % 251).toByte() }
    private val captions = "1\n00:00:01,000 --> 00:00:02,000\nThe tide is out.\n".encodeToByteArray()
    private val film = Card(identity = MediaIdentity("tt9100001", "movie", emptyList()), provider_id = "addon:fixture", title = "Harbor Lights", badges = emptyList())
    private val show = MediaIdentity("tt9100002", "series", emptyList())
    private val episodes = (1L..3L).map { number ->
        Card(MediaIdentity("tt9100002:1:$number", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, number)),
            provider_id = "addon:fixture", title = "Episode $number", badges = emptyList(), parent_identity = show)
    }
    private val plain = stream("Fixture 1080p", "film.mkv")
    private val small = stream("Fixture 720p", "small.mkv")

    private fun stream(name: String, file: String, more: String = "") = """{"name":"$name","url":"https://media.example/$file"$more}"""

    private class Store : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private inner class Device(vararg streams: String, book: DownloadBook? = null, started: Boolean = true,
        private val media: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { file() }) : AutoCloseable {
        @Volatile var listed = streams.toList()
        @Volatile var addonAnswers = true
        val clock = ControllerClock()
        val asked = EngineRequests<String>()
        val fetched = EngineRequests<HttpRequestData>()
        val files = MemoryDownloadFiles().also { files -> book?.let { files.writeBook(Json.encodeToString(DownloadBook.serializer(), it)) } }
        private val directory = java.nio.file.Files.createTempDirectory("viptv-downloads-without-account-")
        private val secrets = object : uniffi.viptv_core.SecretStore {
            private val values = mutableMapOf<String, String>()
            override fun get(key: String) = values[key]
            override fun put(key: String, value: String) { values[key] = value }
            override fun remove(key: String) { values.remove(key) }
        }
        private val addon = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            asked += path
            when {
                path == "/manifest.json" -> respond("""{"id":"fixture","name":"Fixture","version":"1","resources":["stream","subtitles"],"types":["movie","series"]}""")
                !addonAnswers -> respondError(HttpStatusCode.BadGateway)
                path.startsWith("/stream/") -> respond("""{"streams":[${listed.joinToString()}]}""")
                path.startsWith("/subtitles/") -> respond("""{"subtitles":[{"id":"one","lang":"eng","url":"https://addon.example/one.srt"}]}""")
                path == "/one.srt" -> respond(captions)
                else -> respondError(HttpStatusCode.NotFound)
            }
        }) { configureTransport() }
        val native = NativeLocalConnection(storeWithoutSeededAddons(directory.resolve("local.sqlite").toString(), secrets), secrets, addon)
        val local: LocalConnection = clock.waitingFor(native)
        private val transport = clock.server { request -> fetched += request; media(request) }
        val engine = DownloadEngine(files, transport, MutableStateFlow(DownloadNetwork.Unmetered), clock.scope,
            clock = { FakeDownloads.NOW + clock.now.inWholeMilliseconds }, retryDelays = listOf(10), saveDelayMillis = 10)
        val controller = ApplicationController(clock.scope, Store(), downloads = engine, localFactory = { local }).also {
            it.clockMillis = { FakeDownloads.NOW + clock.now.inWholeMilliseconds }
            it.capability = { DeviceCapability() }
        }

        init {
            clock.act { local.installAddon("default", "https://addon.example/manifest.json") }
            if (started) {
                controller.local = local
                controller.mutable.value = ApplicationState(screen = Screen.Home, localMode = true, selectedProfile = "default", profiles = listOf(Profile("default", "Me", null)),
                    preferences = PreferencesSnapshot(preferences = ProfilePreferences(preferred_audio_language = "en", preferred_subtitle_language = "en")))
                engine.open(ServerIdentity.Device, mapOf("default" to DownloadOwner("Me", kids = false)))
            }
        }

        fun record(card: Card = film) = assertNotNull(engine.record(downloadId("default", card)))

        fun ends(state: DownloadState, card: Card = film): DownloadRecord {
            clock.pass(10.minutes)
            return record(card).also { assertEquals(state, it.state, "failure ${it.failure}, asked ${asked.toList()}, fetched ${fetched.map { request -> request.url.encodedPath }}") }
        }

        override fun close() {
            controller.disconnect()
            clock.close()
            addon.close(); transport.close(); native.close()
            directory.toFile().deleteRecursively()
        }
    }

    private fun MockRequestHandleScope.file(content: ByteArray = bytes) =
        respond(content, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, content.size.toString()))

    @Test fun aFilmFromAnAddonWithAPlainAddressDownloads() = Device(plain).use { device ->
        device.controller.downloadTitle(film)
        val record = device.ends(DownloadState.Completed)
        assertContentEquals(bytes, device.files.read(record.fileName))
        assertNull(record.failure)
    }

    @Test fun theAddressIsAskedWithTheHeadersTheAddonNames() =
        Device(stream("Fixture 1080p", "film.mkv", ""","behaviorHints":{"proxyHeaders":{"request":{"Referer":"https://pages.example/"}}}""")).use { device ->
            device.controller.downloadTitle(film)
            device.ends(DownloadState.Completed)
            assertEquals(listOf<String?>("https://pages.example/"), device.fetched.map { it.headers[HttpHeaders.Referrer] }.distinct())
        }

    @Test fun episodesDownloadAndSoDoSmartDownloads() = Device(plain).use { device ->
        device.controller.downloadTitle(episodes[0])
        device.engine.enqueue(listOf(DownloadRequest("default", episodes[1], "Show", smart = true)))
        device.ends(DownloadState.Completed, episodes[0])
        assertTrue(device.ends(DownloadState.Completed, episodes[1]).smart)
        assertTrue(device.asked.any { "tt9100002" in it && it.endsWith("1.json") } && device.asked.any { "tt9100002" in it && it.endsWith("2.json") })
    }

    @Test fun downloadsLeftQueuedByAnOlderVersionStartByThemselves() {
        val stuck = listOf(DownloadRecord(downloadId("default", film), "default", film, addedAtMillis = 1),
            DownloadRecord(downloadId("default", episodes[0]), "default", episodes[0], "Show", addedAtMillis = 2, smart = true))
        val hold = CompletableDeferred<Unit>()
        Device(plain, book = DownloadBook(stuck, server = ServerIdentity.Device), started = false, media = { hold.await(); file() }).use { device ->
            device.controller.useLocal("device.sqlite")
            device.clock.settle()
            if (device.controller.state.value.selectedProfile == null) device.controller.selectProfile("default")
            device.clock.settle()
            assertEquals(DownloadPhase.Ready, device.engine.demand.value.phase, "the background worker may run them")
            hold.complete(Unit)
            device.ends(DownloadState.Completed)
            device.ends(DownloadState.Completed, episodes[0])
        }
    }

    @Test fun thePickedSourceIsTheOneThatIsSaved() = Device(plain, small).use { device ->
        device.controller.chooseDownloadSource(film)
        device.clock.pass(1.minutes)
        val rows = device.controller.state.value.sources
        device.controller.pickDownloadSource(rows.single { "720p" in it.label })
        val record = device.ends(DownloadState.Completed)
        assertTrue(record.pinned)
        assertEquals(listOf("/small.mkv"), device.fetched.map { it.url.encodedPath }.distinct())
    }

    @Test fun addonSubtitlesAreSavedWithTheFilm() = Device(plain).use { device ->
        device.controller.downloadTitle(film)
        val record = device.ends(DownloadState.Completed)
        val saved = record.subtitles.single()
        assertEquals("eng", saved.language)
        assertContentEquals(captions, device.engine.subtitleBytes(record.id, saved.candidate().id))
        assertTrue(record.subtitlesFetched)
    }

    @Test fun aSavedFilmPlaysWithTheAddonSubtitlesTheDeviceFinds() = Device(plain).use { device ->
        device.engine.updateSettings(DownloadSettings(downloadSubtitles = false))
        device.controller.downloadTitle(film)
        val record = device.ends(DownloadState.Completed)
        assertTrue(record.subtitles.isEmpty())
        device.controller.playDownload(record.id)
        device.clock.settle()
        val input = assertNotNull(device.controller.state.value.playback)
        assertEquals(ProviderSubtitleDiscovery.Ready, input.providerDiscovery.value, "asked ${device.asked.toList()}")
        val found = input.providerSubtitles.value.single()
        assertContentEquals(captions, device.clock.act { requireNotNull(input.subtitleContent)(found.id) })
    }

    @Test fun aSeasonOfDownloadsLeavesTheFilmThatPlaysItsSubtitles() =
        Device(*Array(70) { stream("Fixture ${it + 1}", "film-$it.mkv") }).use { device ->
            val rows = device.clock.act { device.local.sources("default", film) }.candidates
            val playing = device.clock.act { device.local.openSource(rows.first().id) }
            rows.drop(1).forEach { row -> device.clock.act { device.local.downloadSource(row.id) } }
            assertTrue(rows.size > 65, "${rows.size} sources")
            val subtitle = device.clock.act { device.local.subtitles("default", film) }.candidates.single()
            assertContentEquals(captions, device.clock.act { device.local.subtitleContent(subtitle.id, playing) })
        }

    @Test fun aLinkThatExpiredIsLookedUpAgain() {
        var lookups = { 0 }
        Device(plain, media = { if (lookups() < 2) respondError(HttpStatusCode.Forbidden) else file() }).use { device ->
            lookups = { device.asked.count { it.startsWith("/stream/") } }
            device.controller.downloadTitle(film)
            device.ends(DownloadState.Completed)
        }
    }

    @Test fun aSourceThatOnlyStreamsIsNotOfferedAndIsPassedOver() = Device(stream("Fixture 1080p", "live/film.m3u8?token=1"), small).use { device ->
        device.controller.chooseDownloadSource(film)
        device.clock.pass(1.minutes)
        val state = device.controller.state.value
        assertEquals(mapOf("Fixture 1080p" to DOWNLOAD_ONLY_STREAMS, "Fixture 720p" to null), state.sources.associate { it.label to state.downloadableSources[it.id] })
        device.controller.pickDownloadSource(state.sources.single { "1080p" in it.label })
        assertNull(device.engine.record(downloadId("default", film)))
        assertEquals(DOWNLOAD_ONLY_STREAMS, device.controller.state.value.notice?.text)
        device.controller.downloadTitle(film)
        device.ends(DownloadState.Completed)
        assertEquals(listOf("/small.mkv"), device.fetched.map { it.url.encodedPath }.distinct())
    }

    @Test fun aFilmThatOnlyStreamsFailsWithAReason() = Device(stream("Fixture 1080p", "film.m3u8"), stream("Fixture 720p", "film.mpd")).use { device ->
        device.controller.downloadTitle(film)
        assertEquals("No source for this title can be downloaded to this device.", device.ends(DownloadState.Failed).failure)
        assertTrue(device.fetched.isEmpty())
    }

    @Test fun aPlaylistOrAWebPageIsNeverSavedAsTheFilm() {
        val pages = mapOf("#EXTM3U\n#EXTINF:4,\none.ts\n" to DOWNLOAD_ONLY_STREAMS,
            "\uFEFF<?xml version=\"1.0\"?>\n<MPD type=\"static\"></MPD>" to DOWNLOAD_ONLY_STREAMS,
            "\n<!DOCTYPE html><html><body>Sign in</body></html>" to SOURCE_STOPPED)
        for ((page, reason) in pages) {
            Device(stream("Fixture 1080p", "opaque"), small, media = { if (it.url.encodedPath == "/opaque") file(page.encodeToByteArray()) else file() }).use { device ->
                device.controller.downloadTitle(film)
                assertContentEquals(bytes, device.files.read(device.ends(DownloadState.Completed).fileName), "the next source is saved")
                assertTrue(device.fetched.any { it.url.encodedPath == "/opaque" })
            }
            Device(stream("Fixture 1080p", "opaque"), media = { file(page.encodeToByteArray()) }).use { device ->
                device.controller.downloadTitle(film)
                assertEquals(reason, device.ends(DownloadState.Failed).failure)
                assertEquals(1, device.asked.count { it.startsWith("/stream/") } - 1, "the page is not saved a second time")
            }
        }
    }

    @Test fun withoutASourceTheDownloadFailsAndSaysSo() = Device().use { device ->
        device.controller.downloadTitle(film)
        assertEquals("No source for this title can be downloaded at this quality.", device.ends(DownloadState.Failed).failure)
        device.addonAnswers = false
        device.controller.downloadTitle(episodes[0])
        assertTrue(device.ends(DownloadState.Failed, episodes[0]).failure != null)
    }
}
