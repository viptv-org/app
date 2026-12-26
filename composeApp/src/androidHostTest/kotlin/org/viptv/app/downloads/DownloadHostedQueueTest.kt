package org.viptv.app.downloads

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Test
import org.viptv.app.assertHolds
import org.viptv.app.awaitState
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class DownloadHostedQueueTest {
    private val queue = DownloadQueueFixture()
    private val engine = queue.engine

    @After fun close() = queue.close()

    @Test fun nothingTransfersWithoutAHost() = runBlocking<Unit> {
        val id = queue.add()
        assertHolds(200.milliseconds, "a queued download without a host") { queue.state(id) == DownloadState.Queued && queue.ranges.isEmpty() }
        assertEquals(DownloadDemand(DownloadPhase.Ready, userStarted = true), engine.demand.value)
        engine.host(true)
        awaitState { queue.bytes(id) == DownloadQueueFixture.STALLED_AFTER }
    }

    @Test fun losingTheHostQueuesTheDownloadAtOnceAndTheNextHostContinuesIt() = runBlocking<Unit> {
        engine.host(true)
        val id = queue.add()
        awaitState { queue.bytes(id) == DownloadQueueFixture.STALLED_AFTER }
        engine.host(false)
        assertEquals(DownloadState.Queued, queue.state(id))
        val saved = Json { ignoreUnknownKeys = true }.decodeFromString(DownloadBook.serializer(), queue.files.readBook()!!)
        assertEquals(DownloadState.Queued, saved.records.single().state)
        assertHolds(200.milliseconds, "a queued download after its host stopped") { queue.state(id) == DownloadState.Queued && queue.ranges.size == 1 }
        queue.stall = false
        engine.host(true)
        awaitState { queue.state(id) == DownloadState.Completed }
        assertEquals(listOf("start", "bytes=${DownloadQueueFixture.STALLED_AFTER - 64 * 1024}-"), queue.ranges.snapshot())
        assertContentEquals(queue.payload, queue.files.bytes(engine.record(id)!!.fileName))
    }

    @Test fun losingTheHostWithTheNetworkGoneWaitsForTheNetwork() = runBlocking<Unit> {
        engine.host(true)
        val id = queue.add()
        awaitState { queue.bytes(id) == DownloadQueueFixture.STALLED_AFTER }
        queue.network.value = DownloadNetwork.None
        queue.validated.value = false
        engine.host(false)
        assertEquals(DownloadState.WaitingForNetwork, queue.state(id))
        awaitState { engine.demand.value.phase == DownloadPhase.WaitingForNetwork }
        assertHolds(200.milliseconds, "a download waiting for the network") { queue.state(id) == DownloadState.WaitingForNetwork }
    }

    @Test fun repeatedHostChangesNeverFailADownload() = runBlocking<Unit> {
        val id = queue.add()
        repeat(200) { engine.host(it % 2 == 0) }
        assertTrue(queue.state(id) == DownloadState.Queued)
        queue.stall = false
        engine.host(true)
        awaitState { queue.state(id) == DownloadState.Completed }
        assertContentEquals(queue.payload, queue.files.bytes(engine.record(id)!!.fileName))
    }

    @Test fun demandFollowsPauseWifiOnlyAndAutomaticDownloads() = runBlocking<Unit> {
        assertEquals(DownloadPhase.Idle, engine.demand.value.phase)
        val automatic = queue.add(1, smart = true)
        assertEquals(DownloadDemand(DownloadPhase.Ready, userStarted = false), engine.demand.value)
        val chosen = queue.add(2)
        assertEquals(DownloadDemand(DownloadPhase.Ready, userStarted = true), engine.demand.value)
        engine.pause(chosen); engine.pause(automatic)
        assertEquals(DownloadPhase.Idle, engine.demand.value.phase)
        engine.resume(chosen)
        queue.network.value = DownloadNetwork.Metered
        awaitState { engine.demand.value == DownloadDemand(DownloadPhase.WaitingForNetwork, userStarted = true) }
        engine.updateSettings(engine.settings.value.copy(wifiOnly = false))
        awaitState { engine.demand.value == DownloadDemand(DownloadPhase.Ready, userStarted = true, wifiOnly = false) }
    }

    @Test fun aDownloadThatNeedsTheAppAsksForNoHost() = runBlocking<Unit> {
        queue.add()
        engine.resolver = null
        assertEquals(DownloadPhase.Idle, engine.demand.value.phase)
    }
}
