package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.viptv.app.connection.*
import org.viptv.app.features.calendar.CalendarEntry
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.*
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.IntegrationConnection
import org.viptv.engine.wire.LivePage
import kotlin.test.*

class InstantNavigationTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private val liveChannels = listOf("WNBC Fixture", "WABC Fixture", "WPIX Fixture").mapIndexed { index, name ->
        org.viptv.engine.wire.LiveChannel("ch$index", "m3u:1", org.viptv.engine.wire.Card(org.viptv.engine.wire.MediaIdentity("ch$index", "live", emptyList()),
            provider_id = "m3u:1", title = name, badges = emptyList()))
    }

    private val livePage = LivePage(liveChannels, emptyList(),
        listOf(IntegrationConnection("m3u:1", "m3u", "7", name = "Feed", enabled = true, revision = 1, capabilities = emptyList())),
        complete = true, availability = Availability.AVAILABLE)

    private fun signedIn(screen: Screen) = ApplicationState(screen = screen, selectedProfile = PreviewData.profile.id,
        profiles = PreviewData.profiles, home = PreviewData.home, browseQuery = BrowseQuery("movie"), browseCards = PreviewData.posters,
        livePage = livePage, libraryPage = PreviewData.longLibrary,
        libraryQuery = PreviewData.longLibrary.query,
        calendarEntries = PreviewData.posters.map { CalendarEntry(it.identity.id, "2026-10-14", "20:40", it) })
        .answering(Screen.Movies).answering(Screen.Live).answering(Screen.Library).answering(Screen.Calendar)

    private fun CoroutineScope.controller(state: ApplicationState, handler: suspend (String) -> String?): Pair<ApplicationController, CoroutineScope> {
        val owned = CoroutineScope(coroutineContext + SupervisorJob())
        val client = HttpClient(MockEngine { request ->
            val headers = headersOf(HttpHeaders.ContentType, "application/json")
            val path = request.url.encodedPath + (request.url.encodedQuery.takeIf { it.isNotEmpty() }?.let { "?$it" } ?: "")
            handler(path)?.let { respond(it, HttpStatusCode.InternalServerError, headers) } ?: respond("{}", HttpStatusCode.NotFound, headers)
        }) { configureTransport() }
        val controller = ApplicationController(owned, store)
        controller.connection = RemoteConnection("https://watch.example", store, client, browserMode = true)
        controller.mutable.value = state
        return controller to owned
    }

    private suspend fun hang(): Nothing = awaitCancellation()

    @Test fun everyNavigationDropsTheAnswerItNoLongerMatchesInTheSameStateWrite() = runBlocking<Unit> {
        val steps: List<Triple<String, Screen, (ApplicationController) -> Unit>> = listOf(
            Triple("Movies to Series", Screen.Movies, { it.navigate(Screen.Series) }),
            Triple("Movies to Discover", Screen.Movies, { it.navigate(Screen.Discover) }),
            Triple("a Browse filter", Screen.Movies, { it.browseFilter("genre", "Action") }),
            Triple("a Live category", Screen.Live, { it.filterLive("news") }),
            Triple("a Live source", Screen.Live, { it.selectLiveConnection(null) }),
            Triple("a Live search", Screen.Live, { it.searchLive("wnbc") }),
            Triple("a My List sort", Screen.Library, { it.libraryQuery(PreviewData.longLibrary.query.copy(sort = "title")) }),
            Triple("a Calendar type", Screen.Calendar, { it.calendarCategory("movie") }),
            Triple("a Calendar week", Screen.Calendar, { it.calendarWeek(1) }),
            Triple("a Calendar month", Screen.Calendar, { it.calendarMonth(1) }),
        )
        for ((name, start, go) in steps) {
            val (controller, owned) = controller(signedIn(start)) { hang() }
            try {
                go(controller)
                val now = controller.state.value
                assertTrue(now.busy, "$name: the request is pending")
                when (start) {
                    Screen.Movies -> assertTrue(now.browseCards.isEmpty(), "$name: the previous posters are gone before the request runs")
                    Screen.Live -> assertTrue(now.livePage?.channels.orEmpty().isEmpty(), "$name: the previous channels are gone before the request runs")
                    Screen.Calendar -> assertTrue(now.calendarEntries.isEmpty(), "$name: the previous releases are gone before the request runs")
                    else -> assertTrue(now.libraryPage?.cards.orEmpty().isEmpty(), "$name: the previous titles are gone before the request runs")
                }
            } finally { owned.cancel() }
        }
    }

    @Test fun revisitingTheSameTabKeepsItsPostersWhileTheyRefresh() = runBlocking<Unit> {
        val (controller, owned) = controller(signedIn(Screen.Home)) { hang() }
        try {
            controller.navigate(Screen.Movies)
            assertEquals(PreviewData.posters, controller.state.value.browseCards)
            controller.refreshLibraryPage()
            assertEquals(PreviewData.longLibrary.cards, controller.state.value.libraryPage?.cards, "the same My List query keeps its titles")
        } finally { owned.cancel() }
    }

    @Test fun aSlowTabNeverHoldsUpTheNextOne() = runBlocking<Unit> {
        val discovery = Channel<String>(Channel.UNLIMITED)
        val (controller, owned) = controller(signedIn(Screen.Library)) { path ->
            if (path.startsWith("/api/discovery-controls")) discovery.send(path)
            hang()
        }
        try {
            controller.navigate(Screen.Movies)
            assertTrue(withTimeout(WAIT_TIMEOUT) { discovery.receive() }.contains("type=movie"))
            controller.navigate(Screen.Series)
            assertEquals(Screen.Series, controller.state.value.screen)
            assertTrue(controller.state.value.browseCards.isEmpty())
            assertTrue(withTimeout(WAIT_TIMEOUT) { discovery.receive() }.contains("type=series"),
                "the Series request starts although the Movies request never answered")
        } finally { owned.cancel() }
    }

    @Test fun choosingAProfileShowsHomeAtOnceAndAFailedSwitchPutsTheProfilesBack() = runBlocking<Unit> {
        val (controller, owned) = controller(signedIn(Screen.Profiles)) { path ->
            if (path == "/api/auth/profile") "{\"error\":\"The server is restarting.\"}" else hang()
        }
        try {
            val other = PreviewData.profiles[1].id
            controller.selectProfile(other)
            val now = controller.state.value
            assertEquals(Screen.Home, now.screen, "Home appears in the same frame as the tap")
            assertNull(now.home, "the previous profile's Home is never shown for the new one")
            assertEquals(other, now.profileToOpen)
            assertTrue(now.busy)

            withTimeout(WAIT_TIMEOUT) { controller.job!!.join() }
            val after = controller.state.value
            assertEquals(Screen.Profiles, after.screen, "a rejected switch returns to the profile picker")
            assertEquals(PreviewData.home, after.home)
            assertEquals(PreviewData.profile.id, after.selectedProfile)
            assertNotNull(after.error)
        } finally { owned.cancel() }
    }
}
