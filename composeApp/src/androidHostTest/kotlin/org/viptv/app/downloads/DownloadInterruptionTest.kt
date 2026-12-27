package org.viptv.app.downloads

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.viptv.app.EngineRequests
import org.viptv.app.assertHolds
import org.viptv.app.awaitState
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class DownloadInterruptionTest {
    private enum class Step { Start, Resolve, Refuse, Answer, Expire, Break, Open, Write, Close, Check, StandIn, Retry, Space, Queue }

    @Test fun losingTheHostLeavesTheDownloadQueuedForTheNextHost() = atEveryStep { step ->
        interrupt(step) { engine.host(false) }
        assertEquals(emptySet(), later - DownloadState.Queued, "written after the host was lost")
        assertHolds(HOLD, "a queued download") { state == DownloadState.Queued }
        engine.host(true)
        completes(first)
    }

    @Test fun changingTheHostContinuesTheDownload() = atEveryStep { step ->
        interrupt(step) { engine.host(false); engine.host(true) }
        completes(first)
    }

    @Test fun pausingHoldsUntilTheDownloadIsResumed() = atEveryStep { step ->
        interrupt(step) { engine.pause(id) }
        assertEquals(emptySet(), later - DownloadState.Paused, "written after the pause")
        assertHolds(HOLD, "a paused download") { state == DownloadState.Paused }
        engine.resume(id)
        completes(first)
    }

    @Test fun pausingAndResumingContinuesTheDownload() = atEveryStep { step ->
        interrupt(step) { engine.pause(id); engine.resume(id) }
        completes(first)
    }

    @Test fun deletingLeavesNothingBehind() = atEveryStep { step ->
        interrupt(step) { engine.delete(id) }
        assertEquals(emptySet(), later, "written after the delete")
        awaitState(what = "no file left") { files.names().isEmpty() }
        assertHolds(HOLD, "a deleted download") { engine.records().isEmpty() && files.names().isEmpty() }
    }

    @Test fun deletingAndAddingTheTitleAgainStartsOver() = atEveryStep { step ->
        interrupt(step) { engine.delete(id); add(step) }
        completes(first)
    }

    @Test fun changingTheSourceDownloadsTheNewOne() = atEveryStep { step ->
        interrupt(step) { assertTrue(engine.replaceSource(id, second)) }
        completes(second)
    }

    @Test fun losingWifiStartsNoRequestOnMobileData() = atEveryStep { step ->
        interrupt(step) { network.value = DownloadNetwork.Metered }
        assertHolds(HOLD, "no request on mobile data") { requestsLater == 0 }
        network.value = DownloadNetwork.Unmetered
        if (step == Step.Refuse) { awaitState { state == DownloadState.Failed || state == DownloadState.Completed }; engine.resume(id) }
        completes(if (step == Step.StandIn) second else first)
    }

    @Test fun turningWifiOnlyOnLeavesMobileData() = atEveryStep { step ->
        engine.updateSettings(engine.settings.value.copy(wifiOnly = false))
        network.value = DownloadNetwork.Metered
        interrupt(step) { engine.updateSettings(engine.settings.value.copy(wifiOnly = true)) }
        assertEquals(emptySet(), later - DownloadState.WaitingForNetwork, "written after the setting was turned on")
        awaitState(what = "the download waits for Wi-Fi") { state == DownloadState.WaitingForNetwork }
        assertHolds(HOLD, "a download that waits for Wi-Fi") { state == DownloadState.WaitingForNetwork && requestsLater == 0 }
        network.value = DownloadNetwork.Unmetered
        completes(first)
    }

    @Test fun spaceFreedWhileTheDownloadGivesUpIsUsed() = runBlocking<Unit> {
        val run = Run()
        try {
            run.engine.updateSettings(run.engine.settings.value.copy(storageLimitBytes = 500_000))
            val other = run.engine.enqueue(listOf(DownloadRequest("p", otherMovie, null, source = run.first))).single()
            awaitState(what = "the other download saved") { run.engine.record(other)?.state == DownloadState.Completed }
            run.engine.keep(other, true)
            run.interrupt(Step.Space) { run.engine.delete(other) }
            run.completes(run.first)
        } finally { run.close() }
    }

    @Test fun pausingWhileTheQueueWaitsForTheNetworkStaysPaused() = runBlocking<Unit> {
        val run = Run()
        try {
            run.network.value = DownloadNetwork.None
            run.interrupt(Step.Queue) { run.engine.pause(run.id) }
            assertHolds(HOLD, "a paused download") { run.state == DownloadState.Paused }
        } finally { run.close() }
    }

    @Test fun aPauseReadWhileTheQueueRequeuesStaysPaused() = runBlocking<Unit> {
        val run = Run()
        try {
            run.network.value = DownloadNetwork.None
            run.interruptAtRequeue(Step.Queue) { run.engine.pause(run.id) }
            assertHolds(HOLD, "a paused download") { run.state == DownloadState.Paused }
        } finally { run.close() }
    }

    @Test fun aNetworkThatIsBackBeforeItsLossIsNoticedKeepsTheDownloadGoing() = runBlocking<Unit> {
        val run = Run()
        try {
            run.engine.resolver = null
            run.add(Step.Start)
            assertHolds(HOLD, "a download that waits for the app") { run.state == DownloadState.Queued }
            run.missedLoss.set(true)
            run.useResolver()
            awaitState(what = "the loss was read") { !run.missedLoss.get() }
            run.completes(run.first)
        } finally { run.close() }
    }

    private fun atEveryStep(check: suspend Run.(Step) -> Unit) = runBlocking {
        val failures = (Step.entries - Step.Space - Step.Queue).map { step ->
            async(Dispatchers.Default) {
                val run = Run()
                try { run.check(step); null }
                catch (error: AssertionError) { "$step: ${error.message?.take(200)}" }
                finally { run.close() }
            }
        }.awaitAll().filterNotNull()
        assertTrue(failures.isEmpty(), failures.joinToString("\n", "\n"))
    }

    private class Run {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val watching = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        private val armed = AtomicReference<Step?>(null)
        private val interrupted = MutableStateFlow(false)
        private val seen = EngineRequests<DownloadState>()
        private var action: () -> Unit = {}
        private var transfer: Set<Job> = emptySet()
        private val caller = Thread.currentThread()
        private val late = AtomicInteger()
        private val spaceChecks = AtomicInteger()
        val network = MutableStateFlow(DownloadNetwork.Unmetered)
        val missedLoss = AtomicBoolean()
        val files = MemoryFiles()
        val first = source("first")
        val second = source("second")
        val id = downloadId("p", movie)

        private val steps = object : DownloadFiles by files {
            override fun size(name: String) = files.size(name).also { reached(Step.Start) }
            override fun freeBytes(): Long {
                if (armed.get() == Step.Space && state == DownloadState.Downloading && spaceChecks.incrementAndGet() == 2) reached(Step.Space)
                return files.freeBytes()
            }
            override fun open(name: String, append: Boolean): DownloadSink {
                reached(Step.Open)
                val sink = files.open(name, append)
                return object : DownloadSink {
                    override fun write(bytes: ByteArray, count: Int) { sink.write(bytes, count); reached(Step.Write) }
                    override fun close() { sink.close(); reached(Step.Close) }
                }
            }
        }

        private val requeueRead = AtomicBoolean(false)
        @Volatile private var requeueGate = false

        @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
        private val watchedNetwork = object : StateFlow<DownloadNetwork> by network {
            override val value get() = (if (Thread.currentThread() != caller && missedLoss.getAndSet(false)) DownloadNetwork.Metered else network.value).also {
                if (armed.get() != Step.Queue || Thread.currentThread() == caller || state != DownloadState.Queued) return@also
                val stack = Throwable().stackTrace
                when {
                    stack.any { it.methodName == "pick" } -> {
                        while (requeueGate && !requeueRead.get()) Thread.onSpinWait()
                        reached(Step.Queue)
                    }
                    requeueGate && stack.any { it.methodName == "requeueWaiting" } -> requeueRead.set(true)
                }
            }
        }

        private val retryDelays = object : AbstractList<Long>() {
            override val size = 3
            override fun get(index: Int): Long { reached(Step.Retry); return 10 }
        }

        private val client = HttpClient(MockEngine { request ->
            if (interrupted.value) late.incrementAndGet()
            if (armed.get() == Step.Retry) return@MockEngine respond("", HttpStatusCode.BadGateway)
            val payload = payload(request.url.toString().substringAfterLast('/'))
            val start = request.headers[HttpHeaders.Range]?.removePrefix("bytes=")?.substringBefore('-')?.toInt()
            if (reached(Step.Expire)) return@MockEngine respond("", HttpStatusCode.Forbidden)
            if (reached(Step.Break)) return@MockEngine respond("", HttpStatusCode.BadGateway)
            reached(Step.Answer)
            when {
                start == null -> respond(payload, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "${payload.size}"))
                start >= payload.size -> respond("", HttpStatusCode.RequestedRangeNotSatisfiable)
                else -> respond(payload.copyOfRange(start, payload.size), HttpStatusCode.PartialContent,
                    headersOf(HttpHeaders.ContentRange, "bytes $start-${payload.size - 1}/${payload.size}"))
            }
        })

        private val probe = object : DownloadProbe {
            override suspend fun tracks(path: String) = ProbedTracks(emptyList())
            override fun durationMillis(path: String): Long {
                reached(Step.Check)
                return if (reached(Step.StandIn)) 30_000L else 5_400_000L
            }
        }

        val engine: DownloadEngine = DownloadEngine(steps, client, watchedNetwork, scope, retryDelays = retryDelays, saveDelayMillis = 10, probe = probe)
        private val loops = scope.coroutineContext.job.children.toSet()

        val state: DownloadState? get() = engine.record(id)?.state
        val later get() = seen.snapshot().toSet()
        val requestsLater get() = late.get()

        init { useResolver() }

        fun useResolver() {
            engine.resolver = DownloadResolver { record, _ ->
                val chosen = record.source?.takeIf { record.pinned } ?: listOf(first, second).first { it !in record.rejected }
                if (reached(Step.Refuse)) throw DownloadUnavailable("No source")
                reached(Step.Resolve)
                DownloadResolution(chosen, "https://media.test/${chosen.id}", emptyMap(), "video/mp4", payload(chosen.id).size.toLong())
            }
        }

        fun add(step: Step) = engine.enqueue(listOf(DownloadRequest("p", movie, null, source = first.takeIf { step != Step.StandIn })))

        suspend fun interrupt(step: Step, action: () -> Unit) {
            this.action = action
            armed.set(step)
            add(step)
            awaitState(what = "the transfer reached $step") { interrupted.value }
            transfer.joinAll()
        }

        suspend fun interruptAtRequeue(step: Step, action: () -> Unit) {
            this.action = action
            requeueGate = true
            armed.set(step)
            add(step)
            Thread { engine.resolver = engine.resolver }.apply { start() }.join()
            awaitState(what = "the requeue read the network") { requeueRead.get() }
            awaitState(what = "the transfer reached $step") { interrupted.value }
            transfer.joinAll()
        }

        suspend fun completes(source: SourceCandidate) {
            awaitState(what = "the download completed") { state == DownloadState.Completed }
            val done = engine.record(id)!!
            assertEquals(source.id, done.source?.id)
            assertContentEquals(payload(source.id), files.bytes(done.fileName))
            awaitState(what = "only the finished file left") { files.names() == setOf(done.fileName) }
        }

        fun close() { watching.cancel(); scope.cancel() }

        private fun reached(step: Step): Boolean {
            if (!armed.compareAndSet(step, null)) return false
            transfer = scope.coroutineContext.job.children.toSet() - loops
            action()
            // The value pending when this subscribes predates the interruption; only writes after it count.
            watching.launch {
                var pending = true
                engine.items.collect { items -> if (pending) pending = false else items.forEach { seen += it.state } }
            }
            interrupted.value = true
            return true
        }
    }

    private companion object {
        val HOLD = 50.milliseconds
        val movie = Card(MediaIdentity("tt9", "movie", emptyList()), provider_id = "catalog", title = "Movie", badges = emptyList(),
            metadata = CardMetadata(runtime_minutes = 90))
        val otherMovie = movie.copy(identity = MediaIdentity("tt8", "movie", emptyList()))
        fun source(id: String) = SourceCandidate(id, "addon", "Movie $id", quality_height = 1080, delivery = "http", source_fingerprint = id)
        fun payload(id: String) = ByteArray(300_000) { ((it + id.length) % 251).toByte() }
    }
}
