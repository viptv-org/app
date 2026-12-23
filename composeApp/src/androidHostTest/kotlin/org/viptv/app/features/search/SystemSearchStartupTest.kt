package org.viptv.app.features.search

import android.app.SearchManager
import android.content.Intent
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.viptv.app.EngineRequests
import org.viptv.app.RecordedList
import org.viptv.app.assertHolds
import org.viptv.app.awaitState
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedConnection
import org.viptv.app.connection.SavedNavigation
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.SearchSnapshot
import org.viptv.app.connection.configureTransport
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.deliverSystemSearch
import org.viptv.app.state.disconnect
import org.viptv.app.state.navigate
import org.viptv.app.state.navigateBack
import org.viptv.app.state.refresh
import org.viptv.app.state.restore
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.ContinuationStatus
import org.viptv.engine.wire.HomeBrowseAction
import org.viptv.engine.wire.HomeBrowseTarget
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.NextEpisodeResult
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class SystemSearchStartupTest {
    private lateinit var host: Host

    @Before fun start() { host = Host() }
    @After fun stop() = host.close()

    private val controller get() = host.controller

    @Test fun anEmptyPlayFromSearchWaitsForTheDelayedFirstHomeLoad() = runBlocking<Unit> {
        val first = movie("cw-1", "Continue one")
        host.home = home("1", listOf(first))
        host.holdBootstrap = true
        controller.mutable.value = waitingForHome()
        AndroidSystemSearch.open(controller, playSearch(""))
        assertEquals(Screen.Home, controller.state.value.screen)
        assertNull(controller.state.value.sourceTitle)

        controller.refresh()
        host.bootstrapStarted.await()
        assertHolds(100.milliseconds, "no play before the Home answer") { controller.state.value.sourceTitle == null }

        host.answerBootstrap.send(Unit)
        awaitState(what = "the resumed title") {
            controller.state.value.screen == Screen.Sources && controller.state.value.sourceTitle?.title == "Continue one"
        }
    }

    @Test fun anEmptyPlayFromSearchPlaysTheEpisodeAfterAFinishedOneOnceHomeLoads() = runBlocking<Unit> {
        host.home = home("1", listOf(FinishedShow.finished))
        host.holdBootstrap = true
        controller.mutable.value = waitingForHome()
        AndroidSystemSearch.open(controller, playSearch(""))
        controller.refresh()
        host.bootstrapStarted.await()
        host.answerBootstrap.send(Unit)

        awaitState(what = "the next episode") { controller.state.value.screen == Screen.Sources }
        assertEquals(FinishedShow.next.identity, controller.state.value.sourceTitle?.identity)
        assertEquals(1, host.requests.count { it == "/api/profiles/1/continue/next" })
    }

    @Test fun anEmptyPlayFromSearchDropsTheResumeWhenTheViewerNavigatesMeanwhile() = runBlocking<Unit> {
        val first = movie("cw-1", "Continue one")
        host.home = home("1", listOf(first))
        host.holdBootstrap = true
        controller.mutable.value = waitingForHome()
        AndroidSystemSearch.open(controller, playSearch(""))
        controller.refresh()
        host.bootstrapStarted.await()

        controller.navigate(Screen.Library)
        assertEquals(Screen.Library, controller.state.value.screen)
        awaitState(what = "the dropped resume") { controller.resumeFromSearchJob?.isCompleted == true }
        host.answerBootstrap.trySend(Unit)
        assertHolds(100.milliseconds, "the dropped resume") {
            controller.state.value.screen == Screen.Library && controller.state.value.sourceTitle == null
        }
        assertTrue(controller.resumeFromSearchJob?.isCompleted == true)
    }

    @Test fun anEmptyPlayFromSearchOpensHomeWhenTheFirstHomeLoadFails() = runBlocking<Unit> {
        host.failBootstrap = true
        controller.mutable.value = waitingForHome()
        AndroidSystemSearch.open(controller, playSearch(""))
        controller.refresh()
        awaitState(what = "the Home failure and fallback") {
            controller.state.value.screen == Screen.Home && controller.state.value.error == null &&
                !controller.state.value.busy && controller.resumeFromSearchJob?.isCompleted == true
        }
        assertNull(controller.state.value.sourceTitle)
    }

    @Test fun anEmptyPlayFromSearchOpensHomeOnOfflineStart() = runBlocking<Unit> {
        controller.mutable.value = waitingForHome()
        AndroidSystemSearch.open(controller, playSearch(""))
        controller.mutable.value = controller.state.value.copy(screen = Screen.Downloads, offlineSession = true)
        awaitState(what = "the offline fallback") {
            controller.state.value.screen == Screen.Home && controller.resumeFromSearchJob?.isCompleted == true
        }
        assertNull(controller.state.value.sourceTitle)
    }

    @Test fun aDelayedRememberedPageNeverBeatsAColdStartSearchAndBackLeadsHome() = runBlocking<Unit> {
        val navigationStarted = CompletableDeferred<Unit>()
        val navigationAnswer = CompletableDeferred<Unit>()
        val store = NavigationStore(SavedNavigation("Library"), navigationStarted, navigationAnswer)
        val delayed = Host(store = store, connectInitially = false)
        try {
            delayed.home = home("1", emptyList())
            delayed.holdBootstrap = true
            delayed.controller.restore()
            delayed.bootstrapStarted.await()
            AndroidSystemSearch.open(delayed.controller, search("Dune"))
            assertNotNull(delayed.controller.systemSearchRequest.value)

            delayed.holdBootstrap = false
            delayed.answerBootstrap.send(Unit)
            awaitState(what = "the restored session") { delayed.controller.state.value.selectedProfile == "1" }
            navigationStarted.await()
            delayed.controller.deliverSystemSearch()
            assertEquals(Screen.Search, delayed.controller.state.value.screen)

            navigationAnswer.complete(Unit)
            delayed.controller.navigationRestoreJob?.join()
            assertHolds(100.milliseconds, "the remembered page stays behind Search") {
                delayed.controller.state.value.screen == Screen.Search && delayed.controller.state.value.searchTerm == "Dune"
            }
            delayed.controller.navigateBack()
            assertEquals(Screen.Home, delayed.controller.state.value.screen)
        } finally {
            navigationAnswer.complete(Unit)
            delayed.close()
        }
    }

    @Test fun aRestoredPageAlreadyShowingStillYieldsToAColdStartSearchAndBackLeadsHome() = runBlocking<Unit> {
        val immediate = NavigationStore(SavedNavigation("Library"))
        val delayed = Host(store = immediate, connectInitially = false)
        try {
            delayed.home = home("1", emptyList())
            delayed.holdBootstrap = true
            delayed.controller.restore()
            delayed.bootstrapStarted.await()
            AndroidSystemSearch.open(delayed.controller, search("Dune"))
            delayed.holdBootstrap = false
            delayed.answerBootstrap.send(Unit)
            awaitState(what = "the restored Library page") {
                delayed.controller.state.value.screen == Screen.Library && delayed.controller.navigationRestoreJob?.isCompleted == true
            }

            delayed.controller.deliverSystemSearch()
            assertEquals(Screen.Search, delayed.controller.state.value.screen)
            assertEquals("Dune", delayed.controller.state.value.searchTerm)
            delayed.controller.navigateBack()
            assertEquals(Screen.Home, delayed.controller.state.value.screen)
        } finally {
            delayed.close()
        }
    }

    private fun movie(id: String, title: String) = Card(MediaIdentity(id, "movie", emptyList()),
        provider_id = "addon:1", title = title, badges = emptyList())

    private fun home(profile: String, cards: List<Card>) = HomeSnapshot(Scope("viptv:remote", "account", profile, 1), 1,
        rows = listOf(HomeRow(HomeBrowseAction(HomeBrowseTarget.CONTINUE), "continue", "Continue Watching",
            provider_id = "library", state = RowState.READY, cards = cards)), complete = true)

    private fun waitingForHome() = ApplicationState(screen = Screen.Home, selectedProfile = "1",
        profiles = listOf(Profile("1", "Member", null)), home = null)

    private fun search(query: String) = Intent(Intent.ACTION_SEARCH).apply { putExtra(SearchManager.QUERY, query) }

    private fun playSearch(query: String) = Intent(android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
        putExtra(SearchManager.QUERY, query)
    }

    private inner class Host(val store: RemoteSessionStore = NoSavedSession, connectInitially: Boolean = true) : AutoCloseable {
        @Volatile var home: HomeSnapshot? = null
        @Volatile var holdBootstrap = false
        @Volatile var failBootstrap = false
        val requests = EngineRequests<String>()
        val bootstrapStarted = CompletableDeferred<Unit>()
        val answerBootstrap = Channel<Unit>(Channel.UNLIMITED)
        private val connections = RecordedList<RemoteConnection>()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        private val client = HttpClient(MockEngine { request ->
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            val path = request.url.encodedPath
            requests += path
            when {
                path == "/api/auth/device/refresh" -> respond("""{"access_token":"a2","refresh_token":"r2"}""", HttpStatusCode.OK, json)
                path == "/api/bootstrap" -> {
                    bootstrapStarted.complete(Unit)
                    if (holdBootstrap) answerBootstrap.receive()
                    if (failBootstrap) respond("""{"error":"boom"}""", HttpStatusCode.InternalServerError, json)
                    else respond(bootstrapJson(), HttpStatusCode.OK, json)
                }
                path == "/api/search/stream" -> respond("{}", HttpStatusCode.NotFound, json)
                path == "/api/search" -> respond(codec.encodeToString(SearchSnapshot(emptyList(), true)), HttpStatusCode.OK, json)
                path.endsWith("/library") -> respond("""{"cards":[],"complete":true}""", HttpStatusCode.OK, json)
                path.endsWith("/library/membership") -> respond("""{"identities":[],"revision":1,"complete":true}""", HttpStatusCode.OK, json)
                path == "/api/profiles/1/continue/next" ->
                    respond(codec.encodeToString(NextEpisodeResult(ContinuationStatus.NEXT, FinishedShow.next)), HttpStatusCode.OK, json)
                path.startsWith("/api/meta/") -> respond("""{"error":"not found"}""", HttpStatusCode.NotFound, json)
                else -> respond("{}", HttpStatusCode.OK, json)
            }
        }) { configureTransport() }
        val controller = ApplicationController(scope, store, remoteFactory = { origin, storage ->
            RemoteConnection(origin, storage, client, browserMode = false).also(connections::add)
        })

        init {
            if (connectInitially) controller.connection = RemoteConnection("https://watch.example", store, client, browserMode = false).also(connections::add)
        }

        private fun bootstrapJson(): String = buildJsonObject {
            put("identity", buildJsonObject {
                put("profiles", buildJsonArray { add(buildJsonObject { put("id", "1"); put("name", "Member") }) })
                put("profile_id", "1")
            })
            home?.let { put("home", Json.encodeToJsonElement(HomeSnapshot.serializer(), it)) }
        }.toString()

        override fun close() {
            controller.disconnect()
            connections.forEach { it.close() }
            scope.cancel()
        }
    }

    private class NavigationStore(private val record: SavedNavigation,
        private val started: CompletableDeferred<Unit>? = null,
        private val answer: CompletableDeferred<Unit>? = null) : RemoteSessionStore {
        private val session = SavedRemoteSession("https://watch.example", "r1")
        override suspend fun read() = session
        override suspend fun savedConnection() = SavedConnection.Remote(session)
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
        override suspend fun navigation(profile: String): SavedNavigation? {
            started?.complete(Unit)
            answer?.await()
            return record
        }
    }

    private object NoSavedSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
}
