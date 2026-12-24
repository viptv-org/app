package org.viptv.app.downloads

import org.viptv.app.FakeDownloads
import org.viptv.app.connection.ServerIdentity
import org.viptv.engine.wire.Card
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadShelfTest {
    private val harbour = saved("night-harbour")
    private val kite = saved("kite-club")
    private val finish = OfflineProgress("12", harbour.card, 600_000, 1_000_000, ended = false, atMillis = 5)

    private fun saved(id: String): DownloadRecord = FakeDownloads.movie(id, id).let { card: Card ->
        DownloadRecord(downloadId("12", card), "12", card, state = DownloadState.Completed, bytesDone = 10, bytesTotal = 10, addedAtMillis = 1)
    }

    private fun server(origin: String, id: String? = null) = ServerIdentity.of(origin, id)
    private fun DownloadBook.opens(origin: String, id: String? = null) = opened(server(origin, id), now = 1_000)
    private fun DownloadBook.titles() = records.map { it.card.title }

    @Test fun downloadsSavedBeforeServersWereNamedBelongToTheFirstServerOpened() {
        val local = DownloadBook(listOf(harbour), progress = listOf(finish)).opened(ServerIdentity.Device, now = 1_000)
        assertEquals(emptyList(), local.titles())
        assertEquals(1, local.parked.size)

        val home = local.opens("https://home.example", "id-home")
        assertEquals(listOf("night-harbour"), home.titles())
        assertEquals(listOf(finish), home.progress)
        assertEquals(emptyList(), home.opens("https://away.example", "id-away").titles())
    }

    @Test fun anotherServerParksEverythingAndTheFirstGetsItBack() {
        val home = DownloadBook(listOf(harbour), progress = listOf(finish), limited = mapOf("12" to "3")).opens("https://home.example", "id-home")
        val away = home.opens("https://away.example", "id-away")
        assertEquals(DownloadBook(server = away.server, parked = away.parked), away)
        assertEquals(listOf(harbour.fileName), away.everyRecord.map { it.fileName })

        val back = away.copy(records = listOf(kite)).opens("https://home.example", "id-home")
        assertEquals(listOf("night-harbour"), back.titles())
        assertEquals(listOf(finish), back.progress)
        assertEquals(mapOf("12" to "3"), back.limited)
        assertEquals(listOf("kite-club"), back.parked.single().records.map { it.card.title })
    }

    @Test fun aServerWithAnIdKeepsItsDownloadsWhenItsAddressChanges() {
        val home = DownloadBook(listOf(harbour)).opens("http://home.example:8080", "id-home")
        val moved = home.opens("https://new-home.example", "id-home")
        assertEquals(listOf("night-harbour"), moved.titles())
        assertEquals(server("https://new-home.example", "id-home"), moved.server)
        assertEquals(emptyList(), moved.parked)
    }

    @Test fun anAddressTakesOverTheIdItReportsLater() {
        val old = DownloadBook(listOf(harbour)).opens("https://home.example")
        val named = old.opens("https://home.example", "id-home")
        assertEquals(listOf("night-harbour"), named.titles())
        assertEquals("id-home", named.server?.id)
        assertEquals("id-home", named.opens("https://home.example").server?.id)
        assertEquals(listOf("night-harbour"), named.opens("https://new-home.example", "id-home").titles())
    }

    @Test fun downloadsParkedUnderAnAddressMoveToTheIdItReportsLater() {
        val away = DownloadBook(listOf(harbour), progress = listOf(finish)).opens("https://home.example").opens("https://away.example", "id-away")
        assertEquals(listOf(server("https://home.example")), away.parked.map { it.server })
        val named = away.opens("https://home.example", "id-home")
        assertEquals(listOf("night-harbour"), named.titles())
        assertEquals(listOf(finish), named.progress)
        assertEquals(emptyList(), named.parked)
        assertEquals(listOf("night-harbour"), named.opens("https://new-home.example", "id-home").titles())
    }

    @Test fun downloadsLeftUnderTheOldAddressJoinTheIdOnceThatAddressReportsIt() {
        val moved = DownloadBook(listOf(harbour)).opens("https://home.example").opens("https://new-home.example", "id-home").copy(records = listOf(kite))
        assertEquals(1, moved.parked.size)
        val back = moved.opens("https://home.example", "id-home")
        assertEquals(setOf("night-harbour", "kite-club"), back.titles().toSet())
        assertEquals(emptyList(), back.parked)
    }

    @Test fun withoutAnIdANewAddressParksTheDownloadsUntilTheOldOneReturns() {
        val moved = DownloadBook(listOf(harbour)).opens("https://home.example").opens("https://new-home.example")
        assertEquals(emptyList(), moved.titles())
        assertEquals(listOf("night-harbour"), moved.opens("https://home.example").titles())
    }

    @Test fun anotherServerAtTheSameAddressDoesNotGetTheOldOnesDownloads() {
        val reinstalled = DownloadBook(listOf(harbour)).opens("https://home.example", "id-old").opens("https://home.example", "id-new")
        assertEquals(emptyList(), reinstalled.titles())
        val offline = reinstalled.opens("https://home.example")
        assertEquals("id-new", offline.server?.id)
        assertEquals(emptyList(), offline.titles())
        assertEquals(listOf("night-harbour"), offline.opens("https://moved.example", "id-old").titles())
    }

    @Test fun aReturningWatchedDownloadStartsItsExpiryAgain() {
        val home = DownloadBook(listOf(harbour.copy(watchedAtMillis = 10))).opens("https://home.example", "id-home")
        assertEquals(10, home.records.single().watchedAtMillis)
        val back = home.opens("https://away.example", "id-away").opened(server("https://home.example", "id-home"), now = 90_000)
        assertEquals(90_000, back.records.single().watchedAtMillis)
    }

    @Test fun anAddressIsTheSameWithOrWithoutItsDefaultPortAndScheme() {
        assertTrue(server("https://Home.example").sameServer(server("http://home.example:80")))
        assertFalse(server("https://home.example").sameServer(server("https://home.example:8443")))
        assertFalse(server("https://home.example", "id-a").sameServer(server("https://home.example", "id-b")))
        assertTrue(server("https://home.example", "id-a").sameServer(server("https://home.example")))
    }
}
