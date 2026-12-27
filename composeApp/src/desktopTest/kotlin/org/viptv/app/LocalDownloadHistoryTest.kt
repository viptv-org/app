package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import org.viptv.app.components.WATCHED_BADGE
import org.viptv.app.connection.DeviceCapability
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.LocalFailure
import org.viptv.app.connection.NativeLocalConnection
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.ServerIdentity
import org.viptv.app.connection.configureTransport
import org.viptv.app.connection.sameLookupIdentity
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadOwner
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.OfflineProgress
import org.viptv.app.downloads.downloadId
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.player.PlayerFact
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.closeForExit
import org.viptv.app.state.closePlayer
import org.viptv.app.state.disconnect
import org.viptv.app.state.observePlaybackFor
import org.viptv.app.state.playDownload
import org.viptv.app.state.saveProgress
import org.viptv.app.state.syncOfflineProgress
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.HomeBrowseAction
import org.viptv.engine.wire.HomeBrowseTarget
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class LocalDownloadHistoryTest {
    private val duration = 1_440_000L
    private val movie = FakeDownloads.movie("tt-film", "Arrival")
    private val id = downloadId("default", movie)

    private fun record(card: Card = movie, profile: String = "default", positionMillis: Long = 0) =
        DownloadRecord(downloadId(profile, card), profile, card, state = DownloadState.Completed, bytesDone = 10, bytesTotal = 10,
            addedAtMillis = 1, positionMillis = positionMillis, durationMillis = duration)
            .copy(subtitlesFetched = true, segments = emptyList())

    private fun home(card: Card) = HomeSnapshot(Scope("local", "local", "default", 0), 1, complete = true, rows = listOf(
        HomeRow(browse = HomeBrowseAction(HomeBrowseTarget.CONTINUE), id = CONTINUE_ROW, title = "Continue Watching",
            provider_id = "library", state = RowState.READY, cards = listOf(card))))

    private class Store : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private inner class Device(
        given: List<DownloadRecord>? = null,
        pending: List<OfflineProgress> = emptyList(),
        seed: suspend (LocalConnection) -> Unit = {},
        server: ServerIdentity = ServerIdentity.Device,
        private val openDevice: Boolean = true,
        private var writeFailures: Int = 0,
        private val clockStart: Long = FakeDownloads.NOW,
    ) : AutoCloseable {
        private val records = given ?: listOf(record())
        val clock = ControllerClock()
        val network = MutableStateFlow(DownloadNetwork.None)
        val files = MemoryDownloadFiles()
        private val secrets = object : uniffi.viptv_core.SecretStore {
            private val values = mutableMapOf<String, String>()
            override fun get(key: String) = values[key]
            override fun put(key: String, value: String) { values[key] = value }
            override fun remove(key: String) { values.remove(key) }
        }
        val directory = java.nio.file.Files.createTempDirectory("viptv-local-download-history-")
        private val path = storeWithoutSeededAddons(directory.resolve("local.sqlite").toString(), secrets)
        private val provider = HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) }) { configureTransport() }
        private var native = NativeLocalConnection(path, secrets, provider)
        private var localClosed = false
        var local: LocalConnection = wrapLocal()
        private val http = HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) })
        lateinit var engine: DownloadEngine
        lateinit var controller: ApplicationController

        private fun wrapLocal(): LocalConnection {
            val bridged = clock.waitingFor(native)
            return object : LocalConnection by bridged {
                override suspend fun recordProgress(input: org.viptv.app.player.PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) {
                    if (writeFailures > 0) { writeFailures--; throw LocalFailure("Local history is busy.") }
                    bridged.recordProgress(input, card, positionMillis, durationMillis)
                }
                override fun close() { if (!localClosed) { localClosed = true; native.close() } }
            }
        }

        private fun createController(): ApplicationController = ApplicationController(clock.scope, Store(), downloads = engine).also {
            it.local = local
            it.clockMillis = ::now
            it.capability = { DeviceCapability() }
            it.mutable.value = ApplicationState(screen = Screen.Downloads, localMode = true, selectedProfile = "default",
                profiles = listOf(Profile("default", "Me", null)), home = home(records.firstOrNull()?.card ?: movie))
            if (openDevice) engine.open(ServerIdentity.Device, mapOf("default" to DownloadOwner("Me", kids = false)))
        }

        init {
            records.forEach { files.write(it.fileName, ByteArray(10)) }
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records, progress = pending, server = server)))
            clock.act { seed(local) }
            engine = DownloadEngine(files, http, network, clock.scope, clock = ::now, retryDelays = listOf(10), saveDelayMillis = 10)
            controller = createController()
            clock.settle()
        }

        private fun now() = clockStart + clock.now.inWholeMilliseconds

        fun saveAt(positionMillis: Long, completed: Boolean = false, length: Long? = duration): Long {
            val input = requireNotNull(controller.state.value.playback)
            clock.act { controller.observePlaybackFor(input, PlayerFact.Progress(positionMillis, length)) }
            clock.act { controller.saveProgress(completed)?.join() }
            return positionMillis
        }

        fun watchTo(positionMillis: Long, completed: Boolean = false, length: Long? = duration): Long {
            clock.act { controller.playDownload(id) }
            clock.until("the download player") { controller.state.value.playback != null }
            return saveAt(positionMillis, completed, length)
        }

        fun history(card: Card = movie) = clock.act { local.history("default") }.filter { sameLookupIdentity(it.entry.card.identity, card.identity) }

        fun reopenPosition(): Long {
            clock.act { controller.closePlayer() }
            clock.act { controller.playDownload(id) }
            clock.until("the reopened download player") { controller.state.value.playback != null }
            return controller.state.value.playback!!.positionMillis
        }

        fun restart(writeFailures: Int = 0) {
            controller.disconnect()
            engine.flush()
            clock.settle()
            local.close()
            localClosed = false
            this.writeFailures = writeFailures
            native = NativeLocalConnection(path, secrets, provider)
            local = wrapLocal()
            engine = DownloadEngine(files, http, network, clock.scope, clock = ::now, retryDelays = listOf(10), saveDelayMillis = 10)
            controller = createController()
            clock.settle()
        }

        override fun close() {
            controller.disconnect()
            clock.close()
            provider.close()
            http.close()
            local.close()
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun withoutAnAccountADownloadedPlaceReachesLocalHistoryAndAgreesWithTheCardRecordAndResume() {
        Device().use { device ->
            val position = device.watchTo(1_245_000)
            val expected = position.toDouble() / duration
            val history = device.history()
            assertEquals(1, history.size, "the downloaded place reached the local history")
            val historyCard = history.single().entry.card
            assertEquals(expected, assertNotNull(historyCard.progress), 1e-6)

            val record = assertNotNull(device.engine.record(id))
            assertEquals(position, record.positionMillis)
            assertEquals(expected, record.positionMillis.toDouble() / duration, 1e-6)

            val card = assertNotNull(device.controller.state.value.home?.rows?.single { it.id == CONTINUE_ROW }?.cards?.single())
            assertEquals(expected, assertNotNull(card.progress), 1e-6)

            val reloaded = assertNotNull(device.clock.act { device.local.bootstrap("default") }.home?.rows?.single { it.id == CONTINUE_ROW }?.cards?.single())
            assertEquals(expected, assertNotNull(reloaded.progress), 1e-6)

            assertEquals(position, device.reopenPosition(), "the resume place matches the card and the record")
            assertTrue(device.engine.pendingProgress().isEmpty())
        }
    }

    @Test fun withoutAnAccountAFinishedDownloadIsFinishedInHistoryTheCardAndTheRecord() {
        Device().use { device ->
            device.watchTo(duration, completed = true)
            val history = device.history()
            assertEquals(1, history.size)
            val finished = history.single()
            assertNotNull(finished.entry.completed_at_millis)
            assertEquals("Watched", finished.entry.card.subtitle)
            assertEquals(1.0, assertNotNull(finished.entry.card.progress), 1e-6)

            val record = assertNotNull(device.engine.record(id))
            assertNotNull(record.watchedAtMillis)

            val card = assertNotNull(device.controller.state.value.home?.rows?.single { it.id == CONTINUE_ROW }?.cards?.single())
            assertNull(card.progress)
            assertTrue(WATCHED_BADGE in card.badges)
            val reloaded = device.clock.act { device.local.bootstrap("default") }.home
            assertTrue(reloaded?.rows.orEmpty().filter { it.id == CONTINUE_ROW }.flatMap { it.cards }.none { sameLookupIdentity(it.identity, movie.identity) })
            assertEquals(0, device.reopenPosition())
            assertTrue(device.engine.pendingProgress().isEmpty())
        }
    }

    @Test fun withoutAnAccountAFilmWhoseLengthIsUnknownIsWatchedWhenItEnds() {
        Device(given = listOf(record().copy(durationMillis = null))).use { device ->
            device.watchTo(600_000, length = null)
            assertNull(device.history().single().entry.completed_at_millis, "still watching")
            device.saveAt(duration, completed = true, length = null)
            assertNotNull(device.history().single().entry.completed_at_millis)
            assertEquals(0, device.reopenPosition())
        }
    }

    @Test fun aWaitingEndWhoseLengthIsUnknownIsWatchedInLocalHistory() {
        Device(pending = listOf(OfflineProgress("default", movie, duration, null, ended = true, atMillis = 1))).use { device ->
            device.clock.act { device.controller.syncOfflineProgress() }
            assertTrue(device.engine.pendingProgress().isEmpty())
            assertNotNull(device.history().single().entry.completed_at_millis)
        }
    }

    @Test fun waitingPlacesOnADeviceWithoutAnAccountAreWrittenOnceAndCleared() {
        val pending = OfflineProgress("default", movie, 600_000, duration, ended = false, atMillis = 1)
        Device(pending = listOf(pending)).use { device ->
            device.clock.act { device.controller.syncOfflineProgress() }
            assertTrue(device.engine.pendingProgress().isEmpty(), "the waiting place leaves the list")
            val history = device.history()
            assertEquals(1, history.size)
            val written = history.single()
            assertEquals(600_000.0 / duration, assertNotNull(written.entry.card.progress), 1e-6)
            val writtenAt = written.entry.updated_at_millis

            device.clock.pass(1.seconds)
            device.clock.act { device.controller.syncOfflineProgress() }
            val again = device.history()
            assertEquals(1, again.size)
            assertEquals(writtenAt, again.single().entry.updated_at_millis, "the waiting place is written once")
            val book = Json.decodeFromString(DownloadBook.serializer(), assertNotNull(device.files.readBook()))
            assertTrue(book.progress.isEmpty(), "the cleared list persists")
        }
    }

    @Test fun anOlderWaitingPlaceNeverOverwritesANewerLocalHistoryPlace() {
        val newerAt = 900_000L
        val seed: suspend (LocalConnection) -> Unit = { local ->
            val revision = assertNotNull(local.profileConfiguration("default")).scope.revision
            local.recordProgress(org.viptv.app.player.PlaybackInput("stream", "https://media.example/film", profileId = "default", revision = revision),
                movie, newerAt, duration)
        }
        val older = OfflineProgress("default", movie, 300_000, duration, ended = false, atMillis = 1)
        Device(pending = listOf(older), seed = seed).use { device ->
            val before = device.history()
            assertEquals(newerAt.toDouble() / duration, assertNotNull(before.single().entry.card.progress), 1e-6)
            val beforeAt = before.single().entry.updated_at_millis

            device.clock.act { device.controller.syncOfflineProgress() }
            assertTrue(device.engine.pendingProgress().isEmpty(), "the older waiting place is consumed")
            val after = device.history()
            assertEquals(1, after.size)
            assertEquals(newerAt.toDouble() / duration, assertNotNull(after.single().entry.card.progress), 1e-6)
            assertEquals(beforeAt, after.single().entry.updated_at_millis, "the newer local history place stands")
            assertEquals(newerAt, device.reopenPosition())
        }
    }

    @Test fun aHistoryWriteFailureIsRetriedAndThePlaceArrives() {
        Device(writeFailures = 1).use { device ->
            device.watchTo(600_000)
            assertTrue(device.history().isEmpty())
            assertEquals(listOf(600_000L), device.engine.pendingProgress().map { it.positionMillis }, "the place waits after the failed write")
            device.clock.until("the retry writes the place") { device.engine.pendingProgress().isEmpty() }
            val entry = device.history().single()
            assertEquals(600_000.0 / duration, assertNotNull(entry.entry.card.progress), 1e-6)
        }
    }

    @Test fun aPlaceSavedAsTheAppClosesSurvivesARestart() {
        Device(writeFailures = 1).use { device ->
            device.clock.act { device.controller.playDownload(id) }
            device.clock.until("the download player") { device.controller.state.value.playback != null }
            val input = assertNotNull(device.controller.state.value.playback)
            device.clock.act { device.controller.observePlaybackFor(input, PlayerFact.Progress(720_000, duration)) }
            var exited = false
            device.clock.act { device.controller.closeForExit(3_000) { exited = true } }
            assertTrue(exited)
            assertEquals(listOf(720_000L), device.engine.pendingProgress().map { it.positionMillis })
            assertTrue(device.history().isEmpty())

            device.restart()
            device.clock.act { device.controller.syncOfflineProgress() }
            assertTrue(device.engine.pendingProgress().isEmpty())
            val entry = device.history().single()
            assertEquals(720_000.0 / duration, assertNotNull(entry.entry.card.progress), 1e-6)
        }
    }

    @Test fun twoSavesWithinTheSameSecondKeepTheLaterPlace() {
        Device(clockStart = 1_000L).use { device ->
            device.watchTo(600_000)
            device.saveAt(900_000)
            val entry = device.history().single()
            assertEquals(900_000.0 / duration, assertNotNull(entry.entry.card.progress), 1e-6)
            assertEquals(900_000, assertNotNull(device.engine.record(id)).positionMillis)
            assertTrue(device.engine.pendingProgress().isEmpty())
        }
    }

    @Test fun accountWaitingPlacesAreNotWrittenToLocalHistoryWhenTheDeviceIsUsedWithoutAnAccount() {
        val account = ServerIdentity.of("https://watch.example")
        val pending = OfflineProgress("default", movie, 600_000, duration, ended = false, atMillis = 1)
        Device(pending = listOf(pending), server = account, openDevice = false).use { device ->
            device.clock.act { device.controller.syncOfflineProgress() }
            assertTrue(device.history().isEmpty(), "the account place stayed out of local history")
            assertEquals(listOf(pending), device.engine.pendingProgress(), "the account place is still waiting")

            device.engine.open(account, mapOf("default" to DownloadOwner("Me", kids = false)))
            assertEquals(listOf(pending), device.engine.pendingProgress(), "the account place is still there after signing in")
            assertTrue(device.history().isEmpty())
        }
    }

    @Test fun offlineWithAnAccountStillRecordsAndKeepsTheWaitingListForEachProfile() {
        val clock = ControllerClock()
        val network = MutableStateFlow(DownloadNetwork.None)
        val files = MemoryDownloadFiles()
        val movie = FakeDownloads.movie("tt-account-film", "Account Film")
        val other = FakeDownloads.movie("tt-other-film", "Other Film")
        val id = downloadId("12", movie)
        val record = DownloadRecord(id, "12", movie, state = DownloadState.Completed, bytesDone = 10, bytesTotal = 10,
            addedAtMillis = 1, durationMillis = duration).copy(subtitlesFetched = true, segments = emptyList())
        val otherPending = OfflineProgress("13", other, 300_000, duration, ended = false, atMillis = FakeDownloads.NOW - 5_000)
        val home = ServerIdentity.of("https://watch.example")
        val client = clock.server { respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json")) }
        try {
            files.write(record.fileName, ByteArray(10))
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(record), progress = listOf(otherPending), server = home)))
            val engine = DownloadEngine(files, client, network, clock.scope, clock = { FakeDownloads.NOW + clock.now.inWholeMilliseconds },
                retryDelays = listOf(10), saveDelayMillis = 10)
            val controller = ApplicationController(clock.scope, Store(), downloads = engine).also {
                it.clockMillis = { FakeDownloads.NOW + clock.now.inWholeMilliseconds }
                it.capability = { DeviceCapability() }
                it.connection = RemoteConnection("https://watch.example", Store(), client, browserMode = false)
                it.mutable.value = ApplicationState(screen = Screen.Downloads, selectedProfile = "12",
                    profiles = listOf(Profile("12", "Me", null), Profile("13", "Other", null)))
                engine.open(home, mapOf("12" to DownloadOwner("Me", kids = false), "13" to DownloadOwner("Other", kids = false)))
            }
            clock.settle()
            assertNull(controller.local)
            clock.act { controller.playDownload(id) }
            clock.until("the account download player") { controller.state.value.playback != null }
            val input = assertNotNull(controller.state.value.playback)
            clock.act { controller.observePlaybackFor(input, PlayerFact.Progress(600_000, duration)) }
            clock.act { controller.saveProgress(false)?.join() }

            assertEquals(600_000, assertNotNull(engine.record(id)).positionMillis)
            val pending = engine.pendingProgress()
            assertTrue(pending.any { it.profileId == "13" && it.card.identity == other.identity && it.positionMillis == 300_000L },
                "another profile's waiting place is kept in its own profile")
            assertTrue(pending.any { it.profileId == "12" && it.card.identity == movie.identity && it.positionMillis == 600_000L })
            assertTrue(pending.none { it.profileId == "13" && it.card.identity == movie.identity })
            controller.disconnect()
            clock.close()
        } finally {
            client.close()
        }
    }
}
