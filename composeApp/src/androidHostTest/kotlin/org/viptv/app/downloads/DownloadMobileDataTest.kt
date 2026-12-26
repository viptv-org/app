package org.viptv.app.downloads

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headers
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.viptv.app.EngineRequests
import org.viptv.app.assertHolds
import org.viptv.app.awaitState
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

class DownloadMobileDataTest {
    @Test fun aNetworkThatTurnsIntoMobileDataStopsTheDownloadAtItsByte() = download(resumable = true, waitMillis = NEVER) {
        network.value = DownloadNetwork.Metered
        stopsAtItsByte()
    }

    @Test fun turningWifiOnlyOnStopsTheDownloadAtItsByte() = download(resumable = true, waitMillis = NEVER, wifiOnly = false) {
        wifiOnly(true)
        stopsAtItsByte()
    }

    @Test fun aBriefSwitchToMobileDataKeepsADownloadThatWouldStartOver() = download(resumable = false, waitMillis = NEVER) {
        network.value = DownloadNetwork.Metered
        sendRest()
        assertHolds(HOLD, "a download that reads nothing on mobile data") { state == DownloadState.Downloading && size <= HALF + BUFFER }
        network.value = DownloadNetwork.Unmetered
        completes()
        assertEquals(listOf("start"), requests.snapshot())
    }

    @Test fun aDownloadThatWouldStartOverStopsAfterTheWait() = download(resumable = false, waitMillis = 10) {
        network.value = DownloadNetwork.Metered
        waitsForWifi()
        network.value = DownloadNetwork.Unmetered
        completes()
        assertEquals(2, requests.snapshot().size)
    }

    @Test fun turningWifiOnlyOnStopsADownloadThatWouldStartOverWithoutTheWait() = download(resumable = false, waitMillis = NEVER, wifiOnly = false) {
        wifiOnly(true)
        waitsForWifi()
        wifiOnly(false)
        completes()
    }

    @Test fun turningWifiOnlyOnWhileTheQueueReadsTheNetworkKeepsTheDownloadWaiting() = download(resumable = true, waitMillis = NEVER, wifiOnly = false, on = DownloadNetwork.Unmetered) {
        watch()
        whileQueueReadsNetwork { wifiOnly(true) }
        network.value = DownloadNetwork.Metered
        waitsForWifi()
        assertEquals(setOf(DownloadState.Downloading, DownloadState.WaitingForNetwork), seen.snapshot().toSet())
    }

    private fun download(resumable: Boolean, waitMillis: Long, wifiOnly: Boolean = true,
        on: DownloadNetwork = if (wifiOnly) DownloadNetwork.Unmetered else DownloadNetwork.Metered, check: suspend Run.() -> Unit) = runBlocking {
        val run = Run(resumable, waitMillis, wifiOnly, on)
        try { run.reachHalf(); run.check() } finally { run.close() }
    }

    private class Run(private val resumable: Boolean, waitMillis: Long, wifiOnly: Boolean, on: DownloadNetwork) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val files = MemoryFiles()
        private val payload = ByteArray(300_000) { (it % 251).toByte() }
        private val first = ByteChannel(autoFlush = true)
        val network = MutableStateFlow(on)
        val requests = EngineRequests<String>()
        val seen = EngineRequests<DownloadState>()
        private val meanwhile = AtomicReference<(() -> Unit)?>(null)

        @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
        private val readNetwork = object : StateFlow<DownloadNetwork> by network {
            override val value: DownloadNetwork get() {
                val read = network.value
                if (read == DownloadNetwork.Metered && Throwable().stackTrace.any { it.methodName == "requeueWaiting" }) meanwhile.getAndSet(null)?.let { action ->
                    val other = Thread(action).apply { start() }
                    while (other.isAlive && other.state != Thread.State.BLOCKED) Thread.onSpinWait()
                }
                return read
            }
        }

        private val client = HttpClient(MockEngine { request ->
            val range = request.headers[HttpHeaders.Range]
            requests += range ?: "start"
            val start = range?.takeIf { resumable }?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
            val body = if (requests.snapshot().size == 1) first else ByteChannel(autoFlush = true).also { send(it, start, payload.size) }
            respond(body, if (start > 0) HttpStatusCode.PartialContent else HttpStatusCode.OK, headers {
                if (resumable) append(HttpHeaders.AcceptRanges, "bytes")
                if (start > 0) append(HttpHeaders.ContentRange, "bytes $start-${payload.size - 1}/${payload.size}")
                else append(HttpHeaders.ContentLength, "${payload.size}")
            })
        })

        private val engine = DownloadEngine(files, client, readNetwork, scope, saveDelayMillis = 10, mobileWaitMillis = waitMillis).also {
            it.updateSettings(it.settings.value.copy(wifiOnly = wifiOnly))
            it.resolver = DownloadQueueFixture.resolver
        }
        private val id = engine.enqueue(listOf(DownloadRequest("p", DownloadQueueFixture.card(1), "Show"))).single()

        private val record get() = engine.record(id)!!
        val state get() = record.state
        val size get() = files.size(record.fileName)

        suspend fun reachHalf() {
            send(first, 0, HALF)
            awaitState(what = "half of the file") { size == HALF.toLong() }
        }

        fun wifiOnly(on: Boolean) = engine.updateSettings(engine.settings.value.copy(wifiOnly = on))

        fun whileQueueReadsNetwork(action: () -> Unit) = meanwhile.set(action)

        fun watch() { scope.launch(Dispatchers.Unconfined) { engine.items.collect { items -> items.forEach { seen += it.state } } } }

        fun sendRest() = send(first, HALF, payload.size)

        suspend fun waitsForWifi() {
            awaitState(what = "the download waits for Wi-Fi") { state == DownloadState.WaitingForNetwork && record.bytesDone == size }
            val kept = size
            sendRest()
            assertHolds(HOLD, "a download that waits for Wi-Fi") {
                state == DownloadState.WaitingForNetwork && size == kept && record.bytesDone == kept && requests.snapshot().size == 1
            }
        }

        suspend fun stopsAtItsByte() {
            waitsForWifi()
            network.value = DownloadNetwork.Unmetered
            completes()
            assertEquals(listOf("start", "bytes=${HALF - 64 * 1024}-"), requests.snapshot())
        }

        suspend fun completes() {
            awaitState(what = "the download completed") { state == DownloadState.Completed }
            assertContentEquals(payload, files.bytes(record.fileName))
        }

        private fun send(channel: ByteChannel, from: Int, to: Int) {
            scope.launch {
                runCatching {
                    channel.writeFully(payload.copyOfRange(from, to))
                    if (to == payload.size) channel.flushAndClose()
                }
            }
        }

        fun close() = scope.cancel()
    }

    private companion object {
        const val HALF = 100_000
        const val BUFFER = 64 * 1024
        const val NEVER = 3_600_000L
        val HOLD = 50.milliseconds
    }
}
