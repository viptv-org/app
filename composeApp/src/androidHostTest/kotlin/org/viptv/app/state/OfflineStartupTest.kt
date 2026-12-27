package org.viptv.app.state

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Test
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.MemoryFiles
import org.viptv.app.downloads.OfflineProgress
import org.viptv.app.downloads.downloadId
import org.viptv.app.features.downloads.OFFLINE_ACTION_REASON
import org.viptv.app.startupUnreachable
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.viptv.app.awaitState
import org.viptv.app.WAIT_TIMEOUT
import org.viptv.app.EngineRequests

class OfflineStartupTest {
    private enum class Server { Up, Down, Hanging, Expired, Slow }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val network = MutableStateFlow(DownloadNetwork.Unmetered)
    private val validated = MutableStateFlow(true)
    private val requests = EngineRequests<String>()
    @Volatile private var server = Server.Up
    @Volatile private var healthHeld: CompletableDeferred<Unit>? = null
    private val store = object : RemoteSessionStore {
        override suspend fun read() = SavedRemoteSession("https://watch.example", "r1")
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
        override suspend fun lastProfile() = Profile("12", "Me", null)
    }
    private val series = MediaIdentity("tt1", "series", emptyList())
    private val episodes = (1..2).map { n ->
        Card(MediaIdentity("tt1:1:$n", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, n.toLong())),
            provider_id = "catalog", title = "Episode $n", badges = emptyList(), parent_identity = series)
    }
    private val client get() = HttpClient(MockEngine { request ->
        val path = request.url.encodedPath
        val state = server
        requests += path
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        if (path == "/api/health") healthHeld?.await()
        if (state == Server.Slow && path != "/api/health") delay(600)
        when (state) {
            Server.Down -> throw IOException("connection refused")
            Server.Hanging -> { delay(1_000); throw IOException("timed out") }
            Server.Expired -> if (path == "/api/auth/device/refresh") throw RemoteFailure(401, "Sign in to continue.", sessionExpired = true)
                else respond("{}", HttpStatusCode.OK, json)
            Server.Up, Server.Slow -> when (path) {
                "/api/auth/device/refresh" -> respond("""{"access_token":"a1","refresh_token":"r1"}""", HttpStatusCode.OK, json)
                "/api/bootstrap" -> respond("""{"identity":{"profiles":[{"id":"12","name":"Me"}],"profile_id":"12"},"home":null}""", HttpStatusCode.OK, json)
                else -> respond("{}", HttpStatusCode.OK, json)
            }
        }
    }) { configureTransport() }

    @After fun stop() = scope.cancel()

    @Test fun anUnreachableServerOpensDownloadsOfflineAndReturnsHomeWhenItAnswers() = runBlocking<Unit> {
        server = Server.Down
        val app = controller()
        app.restore()
        val offline = withTimeout(WAIT_TIMEOUT) { app.state.first { it.screen == Screen.Downloads && !it.starting } }
        assertTrue(offline.offline, "the offline banner shows")
        assertEquals(OfflineCause.ServerUnreachable, offline.offlineCause, "a working network reads as the server, not offline")
        assertNull(offline.error, "a connectivity failure never reads as signed out")
        assertNull(app.connection)
        assertFalse(app.downloadsOnline())

        server = Server.Up
        val restored = withTimeout(WAIT_TIMEOUT) { app.state.first { it.selectedProfile == "12" && !it.offline } }
        assertEquals(Screen.Home, restored.screen, "a viewer who never left the offline landing goes where they meant to")
        assertFalse(restored.offlineSession)
        assertTrue(app.downloadsOnline())
        assertTrue(requests.none { it.contains("login") }, "no sign-in is needed")
    }

    @Test fun aPageChosenWhileOfflineWaitsForTheServerAndLoadsWhenItAnswers() = runBlocking<Unit> {
        server = Server.Down
        val app = controller()
        app.restore()
        withTimeout(WAIT_TIMEOUT) { app.state.first { it.screen == Screen.Downloads && !it.starting } }
        requests.clear()
        app.navigate(Screen.Library)
        delay(200)
        val waiting = app.state.value
        assertTrue(waiting.offlinePage, "the page explains it needs the server")
        assertNull(waiting.error, "no request error reaches the page: ${waiting.error}")
        assertTrue(requests.none { it.contains("library") }, "nothing asks the server for the page: $requests")

        server = Server.Up
        val restored = withTimeout(WAIT_TIMEOUT) { app.state.first { it.selectedProfile == "12" && !it.offline } }
        assertEquals(Screen.Library, restored.screen, "the page the viewer chose stays")
        awaitState(what = "the library request") { requests.any { it.contains("library") } }
    }

    @Test fun aSlowServerThatAnswersNeverStartsOffline() = runBlocking<Unit> {
        server = Server.Slow
        val app = controller(offlineStartMillis = 200)
        val seen = EngineRequests<ApplicationState>()
        val watch = scope.launch { app.state.collect { seen += it } }
        app.restore()
        val home = withTimeout(WAIT_TIMEOUT) { app.state.first { it.selectedProfile == "12" && !it.starting } }
        watch.cancel()
        assertEquals(Screen.Home, home.screen)
        assertTrue(seen.none { it.screen == Screen.Downloads || it.offlineSession }, "no offline flash on a slow start")
        assertTrue("/api/health" in requests, "the start limit asks the server before deciding")
    }

    @Test fun retryReconnectsAtOnceAndShowsItIsChecking() = runBlocking<Unit> {
        server = Server.Down
        val app = ApplicationController(scope, store, remoteFactory = { origin, storage -> RemoteConnection(origin, storage, client, browserMode = false) },
            reconnectDelays = listOf(60_000L), downloads = engine())
        app.restore()
        withTimeout(WAIT_TIMEOUT) { app.state.first { it.screen == Screen.Downloads && !it.starting } }
        delay(200)

        server = Server.Up
        val held = CompletableDeferred<Unit>().also { healthHeld = it }
        app.retryConnection()
        assertTrue(app.state.value.offlineRetrying, "Retry shows Checking… at once")
        held.complete(Unit)
        val restored = withTimeout(WAIT_TIMEOUT) { app.state.first { it.selectedProfile == "12" && !it.offline } }
        assertEquals(Screen.Home, restored.screen)
        withTimeout(WAIT_TIMEOUT) { app.state.first { !it.offlineRetrying } }
    }

    @Test fun aServerThatNeverAnswersOpensDownloadsWithinTheStartLimit() = runBlocking<Unit> {
        server = Server.Hanging
        val app = controller(offlineStartMillis = 300)
        val started = System.nanoTime()
        app.restore()
        withTimeout(WAIT_TIMEOUT) { app.state.first { it.screen == Screen.Downloads && !it.starting && it.offline } }
        assertTrue((System.nanoTime() - started) / 1_000_000 < 3_000, "start-up never waits for the request timeout")
        assertNull(app.connection, "the stalled restore is released")
    }

    @Test fun anExpiredSessionStillAsksForASignIn() = runBlocking<Unit> {
        server = Server.Expired
        val app = controller()
        app.restore()
        val state = withTimeout(WAIT_TIMEOUT) { app.state.first { it.error != null } }
        assertEquals(Screen.Connect, state.screen)
        assertEquals("Session expired. Sign in again.", state.error)
        assertFalse(state.startupRetryable)
    }

    @Test fun theRestoreWaitsUntilLocalPlaybackEnds() = runBlocking<Unit> {
        server = Server.Down
        val app = controller()
        app.restore()
        withTimeout(WAIT_TIMEOUT) { app.state.first { it.screen == Screen.Downloads && !it.starting } }
        app.playDownload(downloadId("12", episodes[0]))
        withTimeout(WAIT_TIMEOUT) { app.state.first { it.playback != null } }

        server = Server.Up
        app.retryStartup()
        awaitState(what = "the bootstrap request") { "/api/bootstrap" in requests }
        delay(200)
        assertEquals(Screen.Player, app.state.value.screen, "a reachable server never interrupts local playback")
        assertNull(app.connection)

        app.closePlayer()
        val restored = withTimeout(WAIT_TIMEOUT) { app.state.first { it.selectedProfile == "12" } }
        assertEquals(Screen.Downloads, restored.screen)
    }

    @Test fun withoutDownloadsAStalledSessionKeepsTheStartupScreenAndRetriesOnItsOwn() = runBlocking<Unit> {
        server = Server.Down
        val app = ApplicationController(scope, store, startupRetryDelays = emptyList(),
            remoteFactory = { origin, storage -> RemoteConnection(origin, storage, client, browserMode = false) },
            reconnectDelays = listOf(50L), downloads = DownloadEngine(MemoryFiles(), client, network, scope))
        app.restore()
        awaitState(what = "three refresh attempts") { requests.count { it == "/api/auth/device/refresh" } >= 3 }
        repeat(20) {
            val state = app.state.value
            assertTrue(startupUnreachable(state, browser = false) || state.starting, "never the sign-in screen: $state")
            delay(10)
        }
        server = Server.Up
        val restored = withTimeout(WAIT_TIMEOUT) { app.state.first { it.screen == Screen.Home } }
        assertEquals("12", restored.selectedProfile)
        assertTrue(requests.none { it.contains("login") })
    }

    @Test fun theNetworkReturningRetriesAStalledStartupAtOnce() = runBlocking<Unit> {
        server = Server.Down
        network.value = DownloadNetwork.None
        val app = ApplicationController(scope, store, startupRetryDelays = emptyList(),
            remoteFactory = { origin, storage -> RemoteConnection(origin, storage, client, browserMode = false) },
            reconnectDelays = listOf(600_000L),
            downloads = DownloadEngine(MemoryFiles(), client, network, scope, validated = validated))
        app.restore()
        app.job?.join()
        assertTrue(startupUnreachable(app.state.value, browser = false))
        requests.clear()
        server = Server.Up
        network.value = DownloadNetwork.Unmetered
        val restored = withTimeout(WAIT_TIMEOUT) { app.state.first { it.screen == Screen.Home } }
        assertEquals("12", restored.selectedProfile)
        assertTrue("/api/auth/device/refresh" in requests)
    }

    @Test fun anExpiredSessionWithoutDownloadsIsNotRetriedOnItsOwn() = runBlocking<Unit> {
        server = Server.Expired
        val app = ApplicationController(scope, store, remoteFactory = { origin, storage -> RemoteConnection(origin, storage, client, browserMode = false) },
            reconnectDelays = listOf(20L), downloads = DownloadEngine(MemoryFiles(), client, network, scope))
        app.restore()
        try { withTimeout(WAIT_TIMEOUT) { app.state.first { it.error != null } } }
        catch (error: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("${app.state.value} $requests", error) }
        delay(200)
        assertEquals(1, requests.count { it == "/api/auth/device/refresh" })
        assertFalse(startupUnreachable(app.state.value, browser = false))
    }

    @Test fun offlineAtRuntimePlaysDownloadsLocallyAndExplainsTheRest() = runBlocking<Unit> {
        val app = controller()
        app.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        app.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "12")
        server = Server.Down
        app.backendOutcome(false)
        withTimeout(WAIT_TIMEOUT) { app.state.first { it.offline } }
        assertFalse(app.downloadsOnline())

        requests.clear()
        app.playTitle(episodes[1])
        assertEquals(OFFLINE_ACTION_REASON, app.state.value.notice?.text, "a title that isn't downloaded explains itself without repeating the banner")
        assertNull(app.state.value.pendingAction, "no spinner waits for the server")

        app.playTitle(episodes[0])
        val playing = withTimeout(WAIT_TIMEOUT) { app.state.first { it.playback != null } }
        assertTrue(playing.playback!!.uri.startsWith("file://"))
        delay(200)
        assertTrue(requests.none { it.startsWith("/api/profiles") || it == "/api/segments" || it == "/api/playback" || it == "/api/resume" },
            "a downloaded title plays without server calls: $requests")

        server = Server.Up
        app.connection!!.probeHealth(WAIT_TIMEOUT.inWholeMilliseconds)
        withTimeout(WAIT_TIMEOUT) { app.state.first { !it.offline } }
        assertTrue(app.downloadsOnline())
    }

    @Test fun aReachableServerIsOnlineOnANetworkAndroidNeverValidates() = runBlocking<Unit> {
        validated.value = false
        val app = controller()
        app.restore()
        val home = withTimeout(WAIT_TIMEOUT) { app.state.first { it.selectedProfile == "12" && !it.starting } }
        assertNull(home.error)
        withTimeout(WAIT_TIMEOUT) { app.state.first { !it.offline } }
        assertTrue(app.downloadsOnline(), "sync and downloads run against the reachable server")
        assertTrue(app.downloadEngine!!.online)
    }

    @Test fun anUnreachableServerOnAnUnvalidatedNetworkStillStartsOfflineQuickly() = runBlocking<Unit> {
        validated.value = false
        server = Server.Down
        val app = controller()
        val started = System.nanoTime()
        app.restore()
        val offline = withTimeout(WAIT_TIMEOUT) { app.state.first { it.screen == Screen.Downloads && !it.starting && it.offline } }
        assertTrue((System.nanoTime() - started) / 1_000_000 < 3_000, "offline without waiting for the start limit")
        assertNull(offline.error)
        assertFalse(app.downloadsOnline())
    }

    @Test fun losingValidationGoesOfflineUntilTheServerAnswers() = runBlocking<Unit> {
        val app = controller()
        app.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        app.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "12")
        withTimeout(WAIT_TIMEOUT) { app.state.first { !it.offline } }

        server = Server.Down
        validated.value = false
        withTimeout(WAIT_TIMEOUT) { app.state.first { it.offline } }
        assertFalse(app.downloadsOnline())
        assertFalse(app.downloadEngine!!.online)
    }

    @Test fun theNetworkReturningClearsOfflineAsSoonAsTheServerAnswers() = runBlocking<Unit> {
        val app = controller()
        app.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        app.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "12")
        server = Server.Down
        network.value = DownloadNetwork.None
        validated.value = false
        withTimeout(WAIT_TIMEOUT) { app.state.first { it.offline } }

        requests.clear()
        server = Server.Up
        network.value = DownloadNetwork.Unmetered
        withTimeout(WAIT_TIMEOUT) { app.state.first { !it.offline } }
        assertFalse(validated.value, "Android has not revalidated yet")
        assertTrue("/api/health" in requests)
        assertTrue(app.downloadsOnline())
    }

    @Test fun theNetworkReturningIsNotMissedWhileTheServerIsDown() = runBlocking<Unit> {
        val flow = HeldFlow(DownloadNetwork.Unmetered)
        val app = controller(downloads = engine(network = flow))
        app.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        app.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "12")
        awaitState(what = "the network watchers") { flow.subscribers.get() >= 3 && flow.emitted.get() >= 3 }
        withTimeout(WAIT_TIMEOUT) { app.state.first { !it.offline } }

        server = Server.Down
        flow.hold = true
        flow.set(DownloadNetwork.None)
        validated.value = false
        awaitState(what = "the stale health probe or the network waiter") { "/api/health" in requests || flow.subscribers.get() >= 4 }
        withTimeout(WAIT_TIMEOUT) { app.state.first { it.offline } }

        server = Server.Up
        flow.set(DownloadNetwork.Unmetered)
        flow.hold = false
        withTimeout(WAIT_TIMEOUT) { app.state.first { !it.offline } }
        assertTrue("/api/health" in requests, "the app asks the server when the network comes back")
        assertTrue(app.downloadsOnline())
    }

    @Test fun aServerAnswerGivenSinceTheNetworkReturnBeatsTheQueuedReturn() = runBlocking<Unit> {
        freshAnswerBeatsQueuedChange(validatedInitially = false)
    }

    @Test fun aServerAnswerGivenSinceTheValidationLossBeatsTheQueuedChange() = runBlocking<Unit> {
        freshAnswerBeatsQueuedChange(validatedInitially = true)
    }

    @Test fun anAnswerFromBeforeTheNetworkWentAwayIsWithdrawn() = runBlocking<Unit> {
        val app = controller()
        app.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        app.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "12")
        withTimeout(WAIT_TIMEOUT) { app.state.first { !it.offline } }
        assertTrue(app.connection!!.probeHealth(WAIT_TIMEOUT.inWholeMilliseconds), "the server answered while the network was up")
        assertTrue(app.downloadEngine!!.serverAnswered.value)
        assertTrue(app.downloadsOnline())

        network.value = DownloadNetwork.None
        withTimeout(WAIT_TIMEOUT) { app.state.first { it.offline } }
        assertFalse(app.downloadsOnline())
        assertFalse(app.downloadEngine!!.online)
        assertFalse(app.downloadEngine!!.serverAnswered.value, "an answer from before the network went away does not stand")
    }

    @Test fun losingValidationWhileOnlineAsksTheServerAtOnce() = runBlocking<Unit> {
        val app = controller()
        app.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        app.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "12")
        withTimeout(WAIT_TIMEOUT) { app.state.first { !it.offline } }
        assertTrue(app.connection!!.probeHealth(WAIT_TIMEOUT.inWholeMilliseconds), "the server answered while validation was on")
        assertTrue(app.downloadEngine!!.serverAnswered.value)

        healthHeld = CompletableDeferred()
        requests.clear()
        validated.value = false
        awaitState(what = "the immediate health check") { "/api/health" in requests }
        assertFalse(app.downloadsOnline(), "the answer from before validation was lost does not stand")
        assertFalse(app.downloadEngine!!.online)
        assertFalse(app.downloadEngine!!.serverAnswered.value)
        assertTrue(app.state.value.offline)

        healthHeld!!.complete(Unit)
        withTimeout(WAIT_TIMEOUT) { app.state.first { !it.offline } }
        assertTrue(app.downloadsOnline())
        assertTrue(app.downloadEngine!!.online)
        assertTrue(app.downloadEngine!!.serverAnswered.value)
    }

    @Test fun anUnvalidatedNetworkFollowsTheServerAnswerWithoutExtraChecks() = runBlocking<Unit> {
        validated.value = false
        val app = controller()
        app.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        app.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "12")
        awaitState(what = "the server answered on an unvalidated network") { app.downloadsOnline() && app.downloadEngine!!.online }
        assertTrue(app.downloadEngine!!.serverAnswered.value)
        awaitState(what = "the startup checks settled") { app.serverCheck?.isActive != true }
        val probes = requests.count { it == "/api/health" }
        assertTrue(probes >= 1)

        server = Server.Down
        assertFalse(app.connection!!.probeHealth(WAIT_TIMEOUT.inWholeMilliseconds), "the server stopped answering")
        awaitState(what = "the offline banner") { app.state.value.offline }
        awaitState(what = "the outage settled") { app.state.value.backendUnreachableSince != null && app.serverCheck?.isActive != true }
        val failed = requests.count { it == "/api/health" }
        assertFalse(app.downloadsOnline())
        assertFalse(app.downloadEngine!!.online)
        assertFalse(app.downloadEngine!!.serverAnswered.value)

        server = Server.Up
        app.retryConnection()
        awaitState(what = "the server answering again") { app.downloadsOnline() && !app.state.value.offline }
        assertTrue(app.downloadEngine!!.serverAnswered.value)
        assertEquals(failed + 1, requests.count { it == "/api/health" }, "the retry asks once and stops when the server answers")
    }

    private suspend fun freshAnswerBeatsQueuedChange(validatedInitially: Boolean) {
        val networkFlow = HeldFlow(DownloadNetwork.None)
        val validatedFlow = HeldFlow(validatedInitially)
        val engine = engine(network = networkFlow, validatedFlow = validatedFlow)
        val app = controller(downloads = engine)
        app.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        app.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "12")
        awaitState(what = "the network watchers") { networkFlow.subscribers.get() >= 3 && networkFlow.emitted.get() >= 3 }
        awaitState(what = "the network waiter") { networkFlow.subscribers.get() >= 4 }

        networkFlow.hold = true
        validatedFlow.hold = true
        networkFlow.set(DownloadNetwork.Unmetered)
        validatedFlow.set(false)
        engine.queueProgress(OfflineProgress("12", episodes[0], positionMillis = 10, durationMillis = 100, ended = false, atMillis = 1))
        assertTrue(app.connection!!.probeHealth(WAIT_TIMEOUT.inWholeMilliseconds), "the server answered after the change")
        awaitState(what = "the answer synced the first progress") { engine.pendingProgress().isEmpty() }
        engine.queueProgress(OfflineProgress("12", episodes[0], positionMillis = 20, durationMillis = 100, ended = false, atMillis = 2))
        healthHeld = CompletableDeferred()
        val baseline = requests.snapshot().size
        val healthBaseline = requests.count { it == "/api/health" }
        val progressBaseline = requests.count { it == "/api/profiles/12/progress" }
        try {
            networkFlow.hold = false
            validatedFlow.hold = false
            awaitState(what = "the queued change was handled") { requests.snapshot().size > baseline }
            assertTrue(app.downloadsOnline(), "the newer answer still stands")
            assertFalse(app.state.value.offline, "the banner never comes back")
            assertTrue(engine.serverAnswered.value)
            assertTrue(engine.online)
            assertEquals(healthBaseline, requests.count { it == "/api/health" }, "a fresh answer needs no new health check")
            assertEquals(progressBaseline + 1, requests.count { it == "/api/profiles/12/progress" },
                "the queued change syncs progress with the fresh answer")
        } finally {
            healthHeld?.complete(Unit)
            healthHeld = null
        }
    }

    private fun controller(offlineStartMillis: Long = 4_000, downloads: DownloadEngine = engine()) = ApplicationController(scope, store,
        remoteFactory = { origin, storage -> RemoteConnection(origin, storage, client, browserMode = false) },
        offlineStartMillis = offlineStartMillis, reconnectDelays = listOf(50L), downloads = downloads)

    private fun engine(network: StateFlow<DownloadNetwork> = this.network, validatedFlow: StateFlow<Boolean> = validated): DownloadEngine {
        val files = MemoryFiles()
        val record = DownloadRecord(downloadId("12", episodes[0]), "12", episodes[0], "Show", DownloadState.Completed,
            bytesDone = 10, bytesTotal = 10, url = "https://cdn.test/1", addedAtMillis = 1, segments = emptyList(), subtitlesFetched = true)
        files.write(record.fileName, ByteArray(10))
        files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(record))))
        return DownloadEngine(files, client, network, scope, retryDelays = listOf(10, 10, 10), saveDelayMillis = 10, validated = validatedFlow)
    }

    private class HeldFlow<T>(initial: T) : StateFlow<T> {
        private val state = MutableStateFlow(initial)
        private val ticks = MutableStateFlow(0L)
        val subscribers = AtomicInteger()
        val emitted = AtomicInteger()
        @Volatile var hold = false
            set(value) { field = value; ticks.update { it + 1 } }

        fun set(value: T) { state.value = value; ticks.update { it + 1 } }
        override val value: T get() = state.value
        override val replayCache: List<T> get() = listOf(state.value)

        override suspend fun collect(collector: FlowCollector<T>): Nothing {
            subscribers.incrementAndGet()
            var last: T? = null
            while (true) {
                val seen = ticks.value
                if (!hold) {
                    val now = state.value
                    if (now != last) { last = now; emitted.incrementAndGet(); collector.emit(now) }
                }
                ticks.first { it != seen }
            }
        }
    }
}
