package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.request.HttpResponseData
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import java.io.IOException
import kotlin.test.*
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class BackendBannerTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val base = mapOf("library" to "4", "configuration" to "2", "addons" to "a1", "policy" to "0", "preferences" to "1", "profiles" to "7")
    private val started = 1_760_000_000_000L

    private fun card(id: String) = Card(MediaIdentity(id, "movie", emptyList()), provider_id = "simkl", title = id, badges = emptyList())
    private fun home(revision: Long, catalog: List<Card> = listOf(card("c1"), card("c2"))) = HomeSnapshot(
        Scope("server", "owner", "12", revision), revision, hero = catalog.first(), featured = catalog, rows = listOf(
            HomeRow(browse = HomeBrowseAction(HomeBrowseTarget.DISCOVER, listOf(
                QueryValue("type", listOf("movie")), QueryValue("catalog", listOf("top")))),
                id = "top", title = "Top", provider_id = "addon:1", state = RowState.READY, cards = catalog)),
        complete = true)
    private val shown = home(6)

    private fun bootstrap(home: HomeSnapshot, revisions: Revisions?) = buildJsonObject {
        put("identity", buildJsonObject {
            put("profiles", buildJsonArray { add(buildJsonObject { put("id", "12"); put("name", "Parent") }) })
            put("profile_id", "12")
        })
        put("home", Json.encodeToJsonElement(home)); put("integrations", JsonArray(emptyList()))
        revisions?.let { put("revisions", JsonObject(it.mapValues { (_, value) -> JsonPrimitive(value) })) }
    }.toString()

    private inner class Server(val handle: suspend MockRequestHandleScope.(String) -> HttpResponseData) {
        val paths = EngineRequests<String>()
        val client = HttpClient(MockEngine { request -> paths += request.url.encodedPath; handle(request.url.encodedPath) })
            { configureTransport() }
    }
    private fun MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
    private fun revisionsJson(value: Revisions) = JsonObject(value.mapValues { (_, v) -> JsonPrimitive(v) }).toString()

    private fun CoroutineScope.controller(server: Server, time: TestTimeSource,
        state: ApplicationState = ApplicationState(screen = Screen.Home, selectedProfile = "12", home = shown)): ApplicationController {
        val controller = ApplicationController(this, store, freshness = Freshness(time))
        controller.clockMillis = { started }
        controller.connection = RemoteConnection("https://watch.example", store, server.client, browserMode = false)
        controller.mutable.value = state
        controller.freshness.homeBuilt(base)
        return controller
    }
    private suspend fun ApplicationController.settle() { while (true) { val running = quietJob ?: return; running.join(); if (quietJob === running) return } }
    private suspend fun ApplicationController.tick(server: Server, time: TestTimeSource) {
        time += 5.seconds
        freshnessTick(); settle()
    }
    private fun MockRequestHandleScope.answer(path: String): HttpResponseData = when (path) {
        "/api/bootstrap" -> json(bootstrap(home(7, listOf(card("new"))), base))
        "/api/profiles/12/revisions" -> json(revisionsJson(base))
        else -> error("Unexpected $path")
    }

    @Test fun aFailedRequestRaisesTheBannerWithTheTimeTheOutageStarted() = runBlocking<Unit> {
        val server = Server { path -> if (path == "/api/bootstrap") throw IOException("Connection refused") else error("Unexpected $path") }
        val time = TestTimeSource()
        val controller = controller(server, time)
        time += 5.minutes
        controller.tick(server, time)
        assertTrue(controller.state.value.backendBannerShown)
        assertEquals(started, controller.state.value.backendUnreachableSince, "The banner holds when the backend stopped answering, not the latest attempt")
        assertEquals(10, controller.state.value.backendRetrySeconds, "The first retry is the interval the copy states")
        time += 5.minutes
        controller.tick(server, time)
        assertEquals(started, controller.state.value.backendUnreachableSince, "A repeat failure is the same outage")
        controller.connection?.close()
    }

    @Test fun theBannerNamesTheRetryInForceAsTheBackoffGrows() = runBlocking<Unit> {
        var dead = true
        val server = Server { path -> if (dead) throw IOException("Connection refused") else answer(path) }
        val time = TestTimeSource()
        val controller = controller(server, time)
        controller.freshness.homeBuilt(null)
        time += 5.minutes

        val shown = mutableListOf<Int>()
        repeat(30) { step ->
            controller.tick(server, time)
            val seconds = controller.state.value.backendRetrySeconds
            if (seconds != shown.lastOrNull()) shown += seconds
        }
        assertEquals(listOf(10, 20, 40, 60), shown, "The banner follows the backoff in force, so it never promises a delay the app is not keeping")

        dead = false
        repeat(12) { controller.tick(server, time) }
        assertEquals(0, controller.state.value.backendRetrySeconds, "Recovery resets the interval")
        controller.connection?.close()
    }

    @Test fun retryAsksTheServerAtOnceAndAnAnswerClearsTheBanner() = runBlocking<Unit> {
        var dead = true
        val server = Server { path -> if (dead) throw IOException("Connection refused") else if (path == "/api/health") json("{}") else answer(path) }
        val time = TestTimeSource()
        val controller = controller(server, time)
        controller.freshness.homeBuilt(null)
        time += 5.minutes
        controller.tick(server, time)
        assertTrue(controller.state.value.backendBannerShown)

        controller.retryConnection()
        assertTrue(controller.state.value.offlineRetrying, "Retry reads Checking… at once")
        withTimeout(WAIT_TIMEOUT) { controller.state.first { !it.offlineRetrying } }
        assertTrue(controller.state.value.backendBannerShown, "A server that still does not answer keeps the banner")

        dead = false
        controller.retryConnection()
        withTimeout(WAIT_TIMEOUT) { controller.state.first { it.backendUnreachableSince == null && !it.offlineRetrying } }
        assertTrue("/api/health" in server.paths.toList(), "Retry asks the server now instead of waiting for the backoff")
        controller.connection?.close()
    }

    @Test fun anyUnansweredRequestRaisesTheBannerAndTheNextAnswerClearsIt() = runBlocking<Unit> {
        var dead = true
        val server = Server { path -> if (dead) throw IOException("Connection refused") else answer(path) }
        val time = TestTimeSource()
        val controller = controller(server, time, ApplicationState(screen = Screen.Discover, selectedProfile = "12", home = shown))
        runCatching { controller.connection!!.revisions("12") }
        assertTrue(controller.state.value.backendBannerShown, "A failed Browse request means the backend is unreachable")
        dead = false
        controller.connection!!.revisions("12")
        assertFalse(controller.state.value.backendBannerShown, "The next answer clears it")
        controller.connection?.close()
    }

    @Test fun aRequestThatFailsAfterANewerAnswerNeverRaisesTheBanner() = runBlocking<Unit> {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val sent = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val server = Server { path ->
            if (calls.getAndIncrement() == 0) { sent.complete(Unit); release.await(); throw IOException("Connection refused") }
            else answer(path)
        }
        val time = TestTimeSource()
        val controller = controller(server, time)
        val stale = async { runCatching { controller.connection!!.revisions("12") } }
        withTimeout(WAIT_TIMEOUT) { sent.await() }
        controller.connection!!.revisions("12")
        assertNull(controller.state.value.backendUnreachableSince, "The newer answer proves the server is reachable")
        release.complete(Unit)
        stale.await()
        assertNull(controller.state.value.backendUnreachableSince, "A request sent before that answer must not start an outage")
        controller.connection?.close()
    }

    @Test fun aProbeThatTimesOutAfterANewerAnswerNeverRaisesTheBanner() = runBlocking<Unit> {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val sent = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val server = Server {
            if (calls.getAndIncrement() == 0) { sent.complete(Unit); release.await(); throw SocketTimeoutException("read timed out") }
            else json("{}")
        }
        val time = TestTimeSource()
        val controller = controller(server, time)
        val stale = async { controller.connection!!.probeHealth(5_000) }
        withTimeout(WAIT_TIMEOUT) { sent.await() }
        assertTrue(controller.connection!!.probeHealth(5_000))
        assertNull(controller.state.value.backendUnreachableSince, "The newer answer proves the server is reachable")
        release.complete(Unit)
        assertFalse(stale.await())
        assertNull(controller.state.value.backendUnreachableSince, "The stale timeout must not start an outage")
        controller.connection?.close()
    }

    @Test fun aGatewayErrorAnsweredForAnOlderRequestNeverRaisesTheBanner() = runBlocking<Unit> {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val sent = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val server = Server { path ->
            if (calls.getAndIncrement() == 0) {
                sent.complete(Unit); release.await()
                respond("bad gateway", HttpStatusCode.BadGateway, headersOf(HttpHeaders.ContentType, "text/html"))
            } else answer(path)
        }
        val time = TestTimeSource()
        val controller = controller(server, time)
        val stale = async { runCatching { controller.connection!!.revisions("12") } }
        withTimeout(WAIT_TIMEOUT) { sent.await() }
        controller.connection!!.revisions("12")
        assertNull(controller.state.value.backendUnreachableSince, "The newer answer proves the server is reachable")
        release.complete(Unit)
        stale.await()
        assertNull(controller.state.value.backendUnreachableSince, "A stale gateway reply must not start an outage")
        controller.connection?.close()
    }

    @Test fun aServerThatAnswersWithAnErrorNeverRaisesTheBanner() = runBlocking<Unit> {
        val server = Server { path -> if (path == "/api/bootstrap") json("{}", HttpStatusCode.InternalServerError) else error("Unexpected $path") }
        val time = TestTimeSource()
        val controller = controller(server, time)
        controller.freshness.homeBuilt(null)
        time += 5.minutes
        repeat(3) { controller.tick(server, time) }
        assertNull(controller.state.value.backendUnreachableSince, "A server that answered is reachable, whatever it answered")
        controller.connection?.close()
    }
}
