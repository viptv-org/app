package org.viptv.app.features.search

import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.viptv.app.EngineRequests
import org.viptv.app.assertHolds
import org.viptv.app.awaitState
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.SearchResultRow
import org.viptv.app.connection.SearchSnapshot
import org.viptv.app.connection.configureTransport
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.SYSTEM_SEARCH_QUERY_LIMIT
import org.viptv.app.state.deliverSystemSearch
import org.viptv.app.state.disconnect
import org.viptv.app.state.navigateBack
import org.viptv.app.state.offerSystemSearch
import org.viptv.app.state.playPending
import org.viptv.app.state.search
import org.viptv.app.state.unambiguousSearchMatch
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import org.viptv.app.state.cancelSystemSearch

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class SystemSearchIntentTest {
    private lateinit var fixture: Fixture

    @Before fun start() { fixture = Fixture() }
    @After fun stop() = fixture.close()

    private val queries get() = fixture.queries
    private val controller get() = fixture.controller

    @Test fun aColdSearchOpensWithTheQueryAndItsLoadingStateTogether() = runBlocking<Unit> {
        fixture.results = { listOf(movie("tt-dune", "Dune")) }
        controller.mutable.value = signedIn()

        AndroidSystemSearch.open(controller, search("Dune"))

        val opened = controller.state.value
        assertEquals(Screen.Search, opened.screen)
        assertEquals("Dune", opened.searchTerm)
        assertTrue(opened.busy, "the query and the loading state are published for the same frame")
        assertTrue(opened.searchFocusResults)
        assertTrue(opened.results.isEmpty())
        assertNull(controller.systemSearchRequest.value, "the intent is consumed before the search runs")

        awaitState(what = "the results") { controller.state.value.results.map { it.title } == listOf("Dune") }
        assertEquals(listOf("Dune"), queries.toList())
    }

    @Test fun anEmptyActionSearchOpensTheFieldAsTheSearchTabDoes() = runBlocking<Unit> {
        controller.mutable.value = signedIn(screen = Screen.Library)

        AndroidSystemSearch.open(controller, search(""))

        val opened = controller.state.value
        assertEquals(Screen.Search, opened.screen)
        assertEquals("", opened.searchTerm)
        assertFalse(opened.searchFocusResults)
        assertFalse(opened.busy)
        assertTrue(opened.results.isEmpty())
        assertTrue(queries.isEmpty())
        controller.navigateBack()
        assertEquals(Screen.Library, controller.state.value.screen)
    }

    @Test fun everyRequestIsANewOneUntilTheViewerTypesOrLeavesSearch() = runBlocking<Unit> {
        controller.mutable.value = signedIn()
        assertEquals(0L, controller.state.value.systemSearch)

        AndroidSystemSearch.open(controller, search("Dune"))
        val first = controller.state.value.systemSearch
        assertTrue(first != 0L)
        AndroidSystemSearch.open(controller, search("Dune"))
        val second = controller.state.value.systemSearch
        assertTrue(second != 0L && second != first, "the same words asked again are a new request")
        AndroidSystemSearch.open(controller, search(""))
        assertTrue(controller.state.value.systemSearch !in listOf(0L, first, second))

        controller.search("d")
        assertEquals(0L, controller.state.value.systemSearch, "the viewer typed")
        controller.search("")
        assertEquals(0L, controller.state.value.systemSearch, "erasing the last letter is not an empty system request")

        AndroidSystemSearch.open(controller, search(""))
        controller.navigateBack()
        assertEquals(Screen.Home, controller.state.value.screen)
        assertEquals(0L, controller.state.value.systemSearch, "Search was left")
    }

    @Test fun aColdAndWarmIntentSearchOnceAndRotationOrRecentsReplaysNothing() = runBlocking<Unit> {
        fixture.results = { query -> listOf(movie("tt-${query.lowercase()}", query)) }
        controller.mutable.value = signedIn()
        val first = Robolectric.buildActivity(SystemSearchHostActivity::class.java, search("Dune")).setup()
        awaitState(what = "the first search") { queries.size == 1 }
        awaitState(what = "the first results") { controller.state.value.results.map { it.title } == listOf("Dune") }

        val saved = Bundle()
        first.pause().stop().saveInstanceState(saved).destroy()
        Robolectric.buildActivity(SystemSearchHostActivity::class.java, search("Dune")).create(saved).start().resume()
        assertHolds(500.milliseconds, "a rotation replays no search") { queries.size == 1 }

        val warm = Robolectric.buildActivity(SystemSearchHostActivity::class.java, Intent(Intent.ACTION_MAIN)).setup()
        warm.newIntent(search("Heat"))
        awaitState(what = "the warm search") { controller.state.value.searchTerm == "Heat" && queries.size == 2 }
        assertEquals(listOf("Dune", "Heat"), queries.toList())

        warm.newIntent(search("Old").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
        assertHolds(500.milliseconds, "Recents replays no search") { queries.size == 2 }
        warm.newIntent(Intent(Intent.ACTION_MAIN))
        assertHolds(100.milliseconds, "the launcher replays no search") { queries.size == 2 }
    }

    @Test fun signedOutAndNoProfileKeepTheirNormalStepAndThenOpenTheSearch() = runBlocking<Unit> {
        for (waiting in listOf(
            ApplicationState(screen = Screen.Connect),
            ApplicationState(screen = Screen.Profiles, profiles = listOf(Profile("1", "Member", null))),
            ApplicationState(screen = Screen.ProfilePin, profileToOpen = "1", profiles = listOf(Profile("1", "Member", null))),
        )) {
            fixture.cancelSearch()
            val before = queries.size
            controller.mutable.value = waiting
            AndroidSystemSearch.open(controller, search("Dune"))
            assertEquals(waiting.screen, controller.state.value.screen)
            assertNotNull(controller.systemSearchRequest.value, "${waiting.screen}: the search waits")
            assertEquals(before, queries.size, "${waiting.screen}: nothing is searched before a profile")

            controller.mutable.value = signedIn()
            controller.deliverSystemSearch()
            assertEquals(Screen.Search, controller.state.value.screen)
            assertEquals("Dune", controller.state.value.searchTerm)
            assertTrue(controller.state.value.busy)
            assertNull(controller.systemSearchRequest.value)
            awaitState(what = "${waiting.screen}: the search after the profile") { queries.size == before + 1 }
        }
    }

    @Test fun aLockedProfileWaitsForItsPinAndAProfileSwitchWaitsForItsNewProfile() = runBlocking<Unit> {
        val profiles = listOf(Profile("1", "Locked", null, locked = true), Profile("2", "Open", null))
        controller.mutable.value = ApplicationState(screen = Screen.Profiles, profiles = profiles)
        AndroidSystemSearch.open(controller, search("Dune"))
        assertNotNull(controller.systemSearchRequest.value)
        assertTrue(queries.isEmpty())

        controller.mutable.value = ApplicationState(screen = Screen.ProfilePin, profiles = profiles, profileToOpen = "1")
        controller.deliverSystemSearch()
        assertEquals(Screen.ProfilePin, controller.state.value.screen)
        assertTrue(queries.isEmpty(), "the PIN is never skipped")

        controller.mutable.value = ApplicationState(screen = Screen.Home, profiles = profiles, profileToOpen = "1")
        controller.deliverSystemSearch()
        assertEquals(Screen.Home, controller.state.value.screen)
        assertTrue(queries.isEmpty(), "the new profile is not chosen yet")

        controller.mutable.value = ApplicationState(screen = Screen.Home, profiles = profiles, selectedProfile = "1",
            home = home("1"))
        controller.deliverSystemSearch()
        assertEquals(Screen.Search, controller.state.value.screen)
        assertEquals("1", controller.state.value.selectedProfile)
        fixture.awaitSearches(1)
    }

    @Test fun aKidsProfileSearchesUnderItsOwnProfileAndNothingSwitchesIt() = runBlocking<Unit> {
        fixture.results = { listOf(movie("kid-1", "Kid show")) }
        controller.mutable.value = ApplicationState(screen = Screen.Home, profiles = listOf(Profile("kids", "Kids", null)),
            selectedProfile = "kids", home = home("kids"))

        AndroidSystemSearch.open(controller, search("kid"))

        assertEquals(Screen.Search, controller.state.value.screen)
        assertEquals("kids", controller.state.value.selectedProfile)
        fixture.awaitSearches(1)
        assertEquals(listOf("kid"), queries.toList())
        assertTrue(fixture.paths.none { it == "/api/auth/profile" }, "no profile is switched to open a search")
    }

    @Test fun aSearchDuringPlaybackLeavesThePlayerTheWayOtherExternalOpensDo() = runBlocking<Unit> {
        controller.mutable.value = signedIn().copy(screen = Screen.Player,
            playback = PlaybackInput("lease", "https://media.example/a.m3u8"))

        AndroidSystemSearch.open(controller, search("Dune"))

        assertEquals(Screen.Search, controller.state.value.screen)
        assertEquals("Dune", controller.state.value.searchTerm)
        assertNull(controller.state.value.playback)
    }

    @Test fun backLeavesSearchWhereItWasEnteredFrom() = runBlocking<Unit> {
        fixture.results = { listOf(movie("tt-dune", "Dune")) }
        controller.mutable.value = signedIn()
        AndroidSystemSearch.open(controller, search("Dune"))
        fixture.awaitSearches(1)
        controller.navigateBack()
        assertEquals(Screen.Home, controller.state.value.screen)

        fixture.cancelSearch()
        controller.mutable.value = signedIn(screen = Screen.Library)
        AndroidSystemSearch.open(controller, search("Dune"))
        fixture.awaitSearches(2)
        controller.navigateBack()
        assertEquals(Screen.Library, controller.state.value.screen)
    }

    @Test fun anEmptyPlayFromSearchResumesTheFirstContinueWatchingTitle() = runBlocking<Unit> {
        val first = movie("cw-1", "Continue one")
        val second = movie("cw-2", "Continue two")
        controller.mutable.value = signedIn(homeSnapshot = home("1", listOf(first, second)))

        AndroidSystemSearch.open(controller, playSearch(""))

        assertEquals(Screen.Sources, controller.state.value.screen)
        assertEquals("Continue one", controller.state.value.sourceTitle?.title)
        assertTrue(queries.isEmpty())
    }

    @Test fun anEmptyPlayFromSearchPlaysTheEpisodeAfterAFinishedOne() = runBlocking<Unit> {
        for (from in listOf(Screen.Home, Screen.Library)) Fixture().use { app ->
            val answer = CompletableDeferred<Unit>()
            app.nextEpisode = { answer.await(); NextEpisodeResult(ContinuationStatus.NEXT, FinishedShow.next) }
            app.controller.mutable.value = signedIn(screen = from,
                homeSnapshot = home("1", listOf(FinishedShow.finished, movie("cw-2", "Continue two"))))

            AndroidSystemSearch.open(app.controller, playSearch(""))

            assertEquals(Screen.Home, app.controller.state.value.screen, "$from")
            assertTrue(app.controller.state.value.playPending(FinishedShow.finished), "$from: the card shows the request while the next episode is looked up")
            answer.complete(Unit)
            awaitState(what = "$from: the sources of the next episode") { app.sourceSearches.size > 0 }
            assertEquals(Screen.Sources, app.controller.state.value.screen, "$from")
            assertEquals(FinishedShow.next.identity, app.controller.state.value.sourceTitle?.identity, "$from")
            assertEquals(setOf(FinishedShow.next.identity.id), app.sourceSearches.toSet(), "$from: the finished episode is never replayed")
        }
    }

    @Test fun anEmptyPlayFromSearchOpensDetailsWhenNoEpisodeIsLeft() = runBlocking<Unit> {
        fixture.nextEpisode = { NextEpisodeResult(ContinuationStatus.CAUGHTUP) }
        controller.mutable.value = signedIn(homeSnapshot = home("1", listOf(FinishedShow.finished)))

        AndroidSystemSearch.open(controller, playSearch(""))

        awaitState(what = "Details of the show") {
            controller.state.value.screen == Screen.Details && controller.state.value.detail?.episodes?.size == 2 && !controller.state.value.busy
        }
        assertNull(controller.state.value.sourceTitle)
        assertEquals(0, fixture.sourceSearches.size)
    }

    @Test fun anEmptyPlayFromSearchWithoutContinueWatchingOpensHome() = runBlocking<Unit> {
        controller.mutable.value = signedIn(screen = Screen.Library)

        AndroidSystemSearch.open(controller, playSearch(""))

        assertEquals(Screen.Home, controller.state.value.screen)
        assertNull(controller.state.value.sourceTitle)
        assertTrue(queries.isEmpty())
    }

    @Test fun playFromSearchPlaysOnlyOneExactTitle() = runBlocking<Unit> {
        fixture.results = { listOf(movie("tt-dune", "Dune")) }
        controller.mutable.value = signedIn()

        AndroidSystemSearch.open(controller, playSearch("Dune"))
        assertEquals(Screen.Search, controller.state.value.screen)
        assertTrue(controller.state.value.busy)

        awaitState(what = "the unambiguous play") {
            controller.state.value.screen == Screen.Sources && controller.state.value.sourceTitle?.title == "Dune"
        }
        assertEquals(listOf("Dune"), queries.toList())
    }

    @Test fun playFromSearchLeavesSearchOpenWhenTheMatchIsAmbiguousOrMissing() = runBlocking<Unit> {
        for (results in listOf(
            listOf(movie("tt-1984", "Dune"), movie("tt-2021", "Dune")),
            listOf(movie("tt-part-two", "Dune: Part Two")),
        )) {
            fixture.cancelSearch()
            fixture.results = { results }
            controller.mutable.value = signedIn()
            AndroidSystemSearch.open(controller, playSearch("Dune"))
            awaitState(what = "the settled search: ${results.map { it.title }}") {
                controller.state.value.results.size == results.size && !controller.state.value.busy &&
                    controller.playFromSearchJob?.isCompleted == true
            }
            assertEquals(Screen.Search, controller.state.value.screen, "${results.map { it.title }} is ambiguous")
            assertNull(controller.state.value.sourceTitle)
        }
    }

    @Test fun theSameTitleFromAnotherProviderIsStillOneMatch() = runBlocking<Unit> {
        fixture.results = { listOf(movie("tt-dune", "Dune"), movie("tt-dune", "Dune").copy(provider_id = "addon:2")) }
        controller.mutable.value = signedIn()

        AndroidSystemSearch.open(controller, playSearch("Dune"))

        awaitState(what = "one title from two providers plays") {
            controller.state.value.screen == Screen.Sources && controller.state.value.sourceTitle?.title == "Dune"
        }
    }

    @Test fun theOutsideQueryIsCappedAndKeptOutOfLogs() = runBlocking<Unit> {
        val long = "dune " + "x".repeat(300)
        ShadowLog.clear()
        controller.mutable.value = ApplicationState(screen = Screen.Connect)
        AndroidSystemSearch.open(controller, search(long))
        val waiting = assertNotNull(controller.systemSearchRequest.value)
        assertEquals(SYSTEM_SEARCH_QUERY_LIMIT, waiting.query.length)
        assertFalse(long in waiting.toString(), "the pending query is redacted")
        assertFalse(waiting.toString().contains("xxxx"), "the pending query is redacted")

        controller.mutable.value = signedIn()
        controller.deliverSystemSearch()
        fixture.awaitSearches(1)
        assertEquals(SYSTEM_SEARCH_QUERY_LIMIT, queries.single().length)
        assertEquals(SYSTEM_SEARCH_QUERY_LIMIT, controller.state.value.searchTerm.length)
        assertTrue(ShadowLog.getLogs().none { it.msg?.contains(long.take(24)) == true }, "the query never reaches the log")
    }

    @Test fun onlyAnExactSingleTitleIsAnUnambiguousMatch() = runBlocking<Unit> {
        assertEquals("Dune", unambiguousSearchMatch(" dune ", listOf(movie("a", "Dune"), movie("b", "Dune: Part Two")))?.title)
        assertEquals("Dune: Part Two", unambiguousSearchMatch("Dune Part Two", listOf(movie("b", "Dune: Part Two")))?.title)
        assertNull(unambiguousSearchMatch("Dune", listOf(movie("a", "Dune"), movie("b", "Dune"))))
        assertNull(unambiguousSearchMatch("Dune", listOf(movie("b", "Dune: Part Two"))))
        assertEquals("addon:1", unambiguousSearchMatch("DUNE",
            listOf(movie("a", "Dune"), movie("a", "Dune").copy(provider_id = "addon:2")))?.provider_id)
    }

    private fun movie(id: String, title: String) = Card(MediaIdentity(id, "movie", emptyList()),
        provider_id = "addon:1", title = title, badges = emptyList())

    private fun home(profile: String, cards: List<Card> = emptyList()) = HomeSnapshot(Scope("viptv:remote", "account", profile, 1), 1,
        rows = listOf(HomeRow(HomeBrowseAction(HomeBrowseTarget.CONTINUE), "continue", "Continue Watching",
            provider_id = "library", state = RowState.READY, cards = cards)), complete = true)

    private fun signedIn(profile: String = "1", screen: Screen = Screen.Home, homeSnapshot: HomeSnapshot = home(profile)) =
        ApplicationState(screen = screen, selectedProfile = profile, profiles = listOf(Profile(profile, "Member", null)),
            home = homeSnapshot)

    private fun search(query: String?) = Intent(Intent.ACTION_SEARCH).apply {
        query?.let { putExtra(SearchManager.QUERY, it) }
    }

    private fun playSearch(query: String?) = Intent(android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
        query?.let { putExtra(SearchManager.QUERY, it) }
    }

    class SystemSearchHostActivity : ComponentActivity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            if (savedInstanceState == null) AndroidSystemSearch.open(controller, intent)
        }

        override fun onNewIntent(intent: Intent) {
            super.onNewIntent(intent)
            setIntent(intent)
            AndroidSystemSearch.open(controller, intent)
        }

        companion object { var controller: ApplicationController? = null }
    }

    private inner class Fixture : AutoCloseable {
        @Volatile var results: (String) -> List<Card> = { emptyList() }
        @Volatile var nextEpisode: suspend () -> NextEpisodeResult = { NextEpisodeResult(ContinuationStatus.UNAVAILABLE) }
        val queries = EngineRequests<String>()
        val sourceSearches = EngineRequests<String>()
        val paths = EngineRequests<String>()
        private val answers = Channel<Unit>(Channel.UNLIMITED)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        private val store = NoSavedSession
        private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        private val client = HttpClient(MockEngine { request ->
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            val path = request.url.encodedPath
            paths += path
            when {
                path == "/api/search/stream" -> respond("{}", HttpStatusCode.NotFound, json)
                path == "/api/search" -> {
                    val query = request.url.parameters["query"].orEmpty()
                    queries += query
                    respond(codec.encodeToString(SearchSnapshot(listOf(SearchResultRow("addon:1", "Catalog", "stremio",
                        addon_id = 1, cards = results(query))), true)), HttpStatusCode.OK, json)
                }
                path == "/api/profiles/1/continue/next" -> respond(codec.encodeToString(nextEpisode()), HttpStatusCode.OK, json)
                path == "/api/streams" -> {
                    sourceSearches += Json.parseToJsonElement((request.body as TextContent).text).jsonObject.getValue("id").jsonPrimitive.content
                    respond("""{"id":"job-1"}""", HttpStatusCode.OK, json)
                }
                path == "/api/streams/job-1" -> respond("""{"done":true,"events":[]}""", HttpStatusCode.OK, json)
                path == "/api/meta/series/${FinishedShow.detail.item.identity.id}" ->
                    respond(codec.encodeToString(FinishedShow.detail), HttpStatusCode.OK, json)
                path.startsWith("/api/meta/") -> respond("""{"error":"not found"}""", HttpStatusCode.NotFound, json)
                else -> respond("{}", HttpStatusCode.OK, json)
            }
        }) { configureTransport() }
        private val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(scope, store).apply {
            connection = remote
            mutable.value = ApplicationState()
        }

        init { SystemSearchHostActivity.controller = controller }

        fun cancelSearch() = controller.cancelSystemSearch()

        suspend fun awaitSearches(count: Int) = awaitState(what = "$count searches") { queries.size == count }

        override fun close() {
            SystemSearchHostActivity.controller = null
            controller.disconnect()
            remote.close()
            scope.cancel()
        }
    }

    private object NoSavedSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
}
