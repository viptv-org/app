package org.viptv.app.downloads

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import org.viptv.app.ControllerClock
import org.viptv.app.FakeDownloads
import org.viptv.app.MemoryDownloadFiles
import org.viptv.app.connection.ServerIdentity
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class ProfileDownloadsTest {
    private val home = ServerIdentity.of("https://home.example", "id-home")
    private val owners = mapOf(ADULT to DownloadOwner("Parent", kids = false), CHILD to DownloadOwner("Child", kids = true),
        GUEST to DownloadOwner("Guest", kids = false))

    private fun saved(title: String, profile: String, bytes: Int = 10) = FakeDownloads.movie(title, title).let { card ->
        DownloadRecord(downloadId(profile, card), profile, card, state = DownloadState.Completed, bytesDone = bytes.toLong(), bytesTotal = bytes.toLong(),
            subtitlesFetched = true, segments = emptyList(), addedAtMillis = 1, probeVersion = DOWNLOAD_PROBE_VERSION,
            verdict = DownloadVerdict("3", allowed = true))
    }

    private val own = saved("harbour", ADULT)
    private val childs = saved("kite", CHILD, bytes = 20)
    private val guests = saved("lantern", GUEST, bytes = 30)
    private val elsewhere = DownloadShelf(ServerIdentity.of("https://away.example", "id-away"), listOf(saved("orchard", CHILD, bytes = 40)))

    private inner class Device(val clock: ControllerClock, book: DownloadBook) {
        var viewer: String? = ADULT
            set(value) { field = value; engine.viewerChanged(); clock.pass(1.seconds) }
        val files = MemoryDownloadFiles().also { files ->
            book.everyRecord.forEach { files.write(it.fileName, ByteArray(it.bytesDone.toInt())) }
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), book))
        }
        private val stalled = HttpClient(MockEngine) {
            engine {
                dispatcher = clock.scope.coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
                addHandler { respond(ByteChannel(autoFlush = true).also { it.writeFully(ByteArray(4)) }, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "10")) }
            }
        }
        val engine = DownloadEngine(files, stalled, MutableStateFlow(DownloadNetwork.Unmetered), clock.scope, clock = { FakeDownloads.NOW }, saveDelayMillis = 10)

        init { engine.viewer = { viewer }; engine.open(home, owners); clock.pass(1.seconds) }

        fun listed() = engine.items.value.map { it.card.title }
        fun others() = engine.overview.value.others.associate { profile -> profile.name.orEmpty() to profile.items.map { it.card.title } }
        fun does(action: DownloadEngine.() -> Unit) { engine.action(); clock.pass(1.seconds) }
        fun kept(record: DownloadRecord) = record.fileName in files.stored
    }

    private fun device(vararg records: DownloadRecord, book: DownloadBook.() -> DownloadBook = { this }, test: Device.() -> Unit) =
        ControllerClock().use { clock -> Device(clock, DownloadBook(records.toList(), server = home, limited = mapOf(CHILD to "3"),
            parked = listOf(elsewhere)).book()).test() }

    @Test fun anAdultSeesItsOwnDownloadsAndEveryOtherProfilesByName() = device(own, childs, guests) {
        assertEquals(listOf("harbour"), listed())
        assertEquals(mapOf("Child" to listOf("kite"), "Guest" to listOf("lantern")), others())
        assertEquals(DownloadShare(3, 60), engine.overview.value.all)
        assertEquals(DownloadShare(1, 40), engine.overview.value.otherServers)
        assertEquals(100, engine.storage.value.usedBytes)
        assertNull(engine.record(childs.id), "another profile's download opened for playing")
        assertNull(engine.localFile(childs.id))
        engine.keep(childs.id, true)
        assertFalse(engine.overview.value.others.first().items.single().keep)
    }

    @Test fun anAdultDeletesOneOfAnotherProfilesDownloadsForThatProfileToo() = device(own, childs, guests) {
        engine.delete(childs.id)
        assertEquals(mapOf("Guest" to listOf("lantern")), others())
        clock.pass(1.seconds)
        assertFalse(kept(childs))
        assertTrue(kept(own) && kept(guests))
        viewer = CHILD
        assertEquals(emptyList(), listed())
    }

    @Test fun anAdultDeletesEveryProfilesDownloadsOnThisServerAtOnce() = device(own, childs, guests) {
        engine.deleteAll()
        assertEquals(emptyList(), listed())
        assertEquals(emptyMap(), others())
        assertEquals(DownloadShare(0, 0), engine.overview.value.all)
        clock.pass(1.seconds)
        assertEquals(elsewhere.records.map { it.fileName }.toSet(), files.stored.keys)
        assertEquals(DownloadShare(1, 40), engine.overview.value.otherServers)

        engine.deleteOtherServers()
        assertNull(engine.overview.value.otherServers)
        clock.pass(1.seconds)
        assertEquals(emptySet(), files.stored.keys.toSet())
        assertEquals(0, engine.storage.value.usedBytes)
    }

    @Test fun deletingOtherServersDownloadsKeepsTheirUnsentProgress() {
        val unsent = OfflineProgress(CHILD, elsewhere.records.single().card, 5_000, 10_000, ended = false, atMillis = 3)
        device(own, book = { copy(parked = listOf(elsewhere.copy(progress = listOf(unsent)))) }) {
            does { deleteOtherServers() }
            does { open(elsewhere.server!!, owners) }
            assertEquals(listOf(unsent), engine.pendingProgress())
        }
    }

    @Test fun aKidsProfileNeitherSeesNorReachesAnyoneElsesDownloads() = device(own, childs, guests,
        book = { copy(evictions = mapOf(ADULT to 2, CHILD to 1)) }) {
        viewer = CHILD
        assertEquals(listOf("kite"), listed())
        assertEquals(DownloadOverview(all = DownloadShare(1, 20)), engine.overview.value)
        assertEquals(20, engine.storage.value.usedBytes)
        assertEquals(1, engine.evictionNotice.value)
        for (id in listOf(own.id, guests.id)) {
            assertNull(engine.record(id))
            assertNull(engine.localFile(id))
            does { delete(id) }
            does { cancel(id) }
        }
        does { deleteOtherServers() }
        does { deleteAll() }
        assertEquals(emptyList(), listed())
        assertFalse(kept(childs))
        assertTrue(kept(own) && kept(guests) && kept(elsewhere.records.single()))

        does { dismissEvictionNotice() }
        assertEquals(0, engine.evictionNotice.value)
        viewer = ADULT
        assertEquals(2, engine.evictionNotice.value)
    }

    @Test fun aProfileNobodyKnowsYetSeesOnlyItsOwn() = device(own, childs, saved("orchid", "99")) {
        viewer = "99"
        assertEquals(listOf("orchid"), listed())
        assertEquals(emptyMap(), others())
        assertNull(engine.overview.value.otherServers)
        does { deleteAll() }
        assertTrue(kept(own) && kept(childs))
    }

    @Test fun withoutAProfileNothingIsListed() = device(own, childs) {
        viewer = null
        assertEquals(emptyList(), listed())
        assertEquals(DownloadOverview(), engine.overview.value)
        does { deleteAll() }
        assertTrue(kept(own) && kept(childs))
    }

    @Test fun aRunningDownloadOfAnotherProfileIsNamedOnlyToAnAdult() =
        device(own.copy(state = DownloadState.Queued, bytesDone = 0, bytesTotal = 10, url = "https://cdn.test/harbour")) {
            assertTrue(engine.transfers.value.running)
            assertEquals("harbour", engine.transfers.value.title)
            viewer = GUEST
            assertEquals("harbour", engine.transfers.value.title)
            viewer = CHILD
            assertTrue(engine.transfers.value.running)
            assertNull(engine.transfers.value.title)
            viewer = null
            assertNull(engine.transfers.value.title)

            viewer = GUEST
            does { delete(own.id) }
            assertFalse(engine.transfers.value.running)
            assertFalse(kept(own))
        }

    @Test fun deletingAllStopsARunningDownloadAndSurvivesARestart() =
        device(own, childs.copy(state = DownloadState.Queued, bytesDone = 0, url = "https://cdn.test/kite")) {
            assertTrue(engine.transfers.value.running)
            does { deleteAll() }
            assertFalse(engine.transfers.value.running)
            val book = Json.decodeFromString(DownloadBook.serializer(), assertNotNull(files.readBook()))
            assertEquals(emptyList(), book.records)
            assertEquals(emptyList(), book.discarded)
            assertEquals(1, book.parked.size)
        }

    private companion object {
        const val ADULT = "1"
        const val CHILD = "2"
        const val GUEST = "3"
    }
}
