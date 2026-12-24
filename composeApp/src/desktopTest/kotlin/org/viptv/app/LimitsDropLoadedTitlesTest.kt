package org.viptv.app

import io.ktor.client.engine.mock.*
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Rule
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import org.viptv.engine.wire.CatalogPage
import org.viptv.engine.wire.LiveChannel
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class LimitsDropLoadedTitlesTest {
    @get:Rule val calendarDay = MergedCalendarWire.fixedClock()

    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val base = mapOf("library" to "4", "configuration" to "2", "addons" to "a1", "policy" to "3", "preferences" to "1",
        "profiles" to "7.0", "home" to "h1")
    private val forbidden = setOf("teen", "adult")
    private val scopeOfServer = Scope("server", "owner", "12", 1)

    private fun card(id: String) = Card(MediaIdentity(id, "movie", emptyList()), provider_id = "simkl", title = id, badges = emptyList())
    private fun cards(vararg ids: String) = ids.map(::card)
    private fun List<Card>.ids() = map { it.identity.id }
    private fun home(revision: Long, top: List<Card>, cursor: String? = "2") = HomeSnapshot(
        Scope("server", "owner", "12", revision), revision, hero = top.firstOrNull(), featured = top.take(2), rows = listOf(
            HomeRow(id = "continue", title = "Continue Watching", provider_id = "library", state = RowState.READY, cards = cards("watching")),
            HomeRow(browse = HomeBrowseAction(HomeBrowseTarget.DISCOVER, listOf(
                QueryValue("type", listOf("movie")), QueryValue("catalog", listOf("top")))),
                id = "top", title = "Top", provider_id = "addon:1", state = RowState.READY, cards = top, next_cursor = cursor)),
        complete = true)
    private fun ApplicationController.top() = state.value.home?.rows?.single { it.id == "top" }?.cards?.ids()

    private inner class Server {
        var revisions = base
        var home = home(6, cards("kids", "teen"))
        var listed = cards("kids", "teen")
        var page = cards("adult")
        var more: String? = "2"
        var refused = emptySet<String>()
        var listsFail = false
        var holdPage: CompletableDeferred<Unit>? = null
        val requests = EngineRequests<String>()

        fun limitLowered(moved: String = "policy") {
            revisions = base + (moved to "moved")
            home = home(7, cards("kids"), cursor = null)
            listed = cards("kids"); page = emptyList(); more = null; refused = forbidden
        }

        suspend fun answer(scope: MockRequestHandleScope, request: HttpRequestData): HttpResponseData {
            val path = request.url.encodedPath
            requests += path
            val query = request.url.parameters
            val body = (request.body as? TextContent)?.text.orEmpty()
            val list = path.substringAfter("/profiles/12/", "")
            return with(scope) {
                when {
                    refused.any { path.endsWith("/$it") || "\"$it\"" in body } -> json("""{"error":"Forbidden"}""", HttpStatusCode.Forbidden)
                    path == "/api/profiles/12/revisions" -> json(revisionsJson().toString())
                    path == "/api/v4/profiles/12/sync" -> sync(query)
                    path == "/api/bootstrap" -> json(buildJsonObject {
                        put("identity", buildJsonObject {
                            put("profiles", buildJsonArray { add(buildJsonObject { put("id", "12"); put("name", "Kid") }) })
                            put("profile_id", "12")
                        })
                        put("home", Json.encodeToJsonElement(home)); put("integrations", JsonArray(emptyList()))
                        put("revisions", revisionsJson())
                    }.toString())
                    path == "/api/discovery-controls" -> json(controls(query["type"].orEmpty()).toString())
                    path.startsWith("/api/meta/") -> json(Json.encodeToString(DetailSnapshot(item = card(path.substringAfterLast('/')),
                        episodes = emptyList(), recommendations = listed + page)))
                    listsFail && (path == "/api/discover" || list == "browse") -> json("{}", HttpStatusCode.ServiceUnavailable)
                    path == "/api/discover" -> {
                        val first = query["skip"] == "0"
                        val answer = Json.encodeToString(CatalogPage(if (first) listed else page, if (first) more else null, complete = first && more == null))
                        if (!first) holdPage?.await()
                        json(answer)
                    }
                    list == "browse" -> json(buildJsonObject {
                        put("controls", controls(query["type"].orEmpty())); put("origins", JsonArray(emptyList()))
                        put("cards", Json.encodeToJsonElement(listed)); more?.let { put("next_cursor", it) }; put("complete", more == null)
                    }.toString())
                    list == "library" -> json(Json.encodeToString(LibrarySnapshot(scopeOfServer, 1,
                        defaultLibraryQuery().copy(offset = query["offset"]?.toLong() ?: 0), paged(query), nextOf(query), nextOf(query) == null,
                        availability = Availability.AVAILABLE)))
                    list == "continue" -> json(Json.encodeToString(ContinuationPage(scopeOfServer, 1, paged(query).map { card ->
                        ContinuationEntry(card, PlaybackRecord(identity = card.identity, provider_id = card.provider_id, title = card.title,
                            position_millis = 600_000, duration_millis = 6_000_000, updated_at_millis = 1), ContinuationStatus.RESUME)
                    }, nextOf(query), nextOf(query) == null)))
                    list == "history" && "/v4/" !in path -> json(buildJsonArray { listed.forEach { card ->
                        add(buildJsonObject { put("card", Json.encodeToJsonElement(card)); put("updated_at_millis", 1_700_000_000_000) })
                    } }.toString())
                    path == "/api/calendar" -> json(Json.encodeToString(CalendarPage(
                        listed.map { CalendarRelease(it.identity.id, it, MergedCalendarWire.today(20)) }, complete = true)))
                    list == "live/channels" -> json(Json.encodeToString(LivePage(listed.map { LiveChannel(it.identity.id, "iptv:1", it) },
                        emptyList(), emptyList(), complete = true, availability = Availability.AVAILABLE)))
                    list == "live/favorites" -> json("""{"channel_ids":[]}""")
                    list == "live/guides" -> json("""{"guides":[]}""")
                    path == "/api/search" -> json(Json.encodeToString(SearchSnapshot(listOf(
                        SearchResultRow("simkl:movie", "Movies", "simkl", cards = listed)))))
                    else -> json("{}", HttpStatusCode.NotFound)
                }
            }
        }

        private fun MockRequestHandleScope.sync(known: Parameters): HttpResponseData {
            val moved = revisions.filter { (key, value) -> known[key] != value }.keys
            return when (moved) {
                emptySet<String>() -> respond("", HttpStatusCode.NoContent)
                setOf("library") -> json(buildJsonObject {
                    put("revisions", revisionsJson()); put("origins", JsonArray(emptyList()))
                    put("continue_cards", Json.encodeToJsonElement(cards("watching"))); put("favorites_cards", JsonArray(emptyList()))
                }.toString())
                else -> json(buildJsonObject {
                    put("revisions", revisionsJson()); put("origins", JsonArray(emptyList()))
                    put("home_shell", JsonObject(Json.encodeToJsonElement(home).jsonObject + ("next_row_offset" to JsonNull)))
                }.toString())
            }
        }
        private fun paged(query: Parameters) = if ((query["offset"] ?: "0") == "0") listed else page
        private fun nextOf(query: Parameters) = more.takeIf { (query["offset"] ?: "0") == "0" }
        private fun controls(type: String) = Json.parseToJsonElement("""{"provider_id":"stremio","media_types":["movie","series","anime"],
            "controls":[],"catalogs":[{"id":"top","name":"Top","type":"$type"}],"discovery":{"availability":"Available"},
            "search":{"availability":"Available"},"filters":{"availability":"Available"},"calendar":{"availability":"Unsupported"}}""")
        private fun revisionsJson() = JsonObject(revisions.mapValues { JsonPrimitive(it.value) })
        private fun MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
            respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
    }

    private inner class Viewer(val clock: ControllerClock, val server: Server, v4: Boolean = false, screen: Screen = Screen.Home) {
        private val time = TestTimeSource()
        val controller = ApplicationController(clock.scope, store, freshness = Freshness(time)).also {
            it.connection = RemoteConnection("https://watch.example", store, clock.server { request -> server.answer(this, request) }, browserMode = false)
                .also { remote -> remote.v4Supported = v4 }
            it.mutable.value = ApplicationState(screen = screen, selectedProfile = "12", home = server.home)
            it.freshness.homeBuilt(base)
        }
        val state get() = controller.state.value

        fun does(action: ApplicationController.() -> Unit) = clock.act { controller.action() }
        fun checks() { time += 3.seconds; does { freshen() } }
        fun awaits(what: String, condition: (ApplicationState) -> Boolean) {
            clock.act { clock.away { withContext(Dispatchers.Default) { withTimeoutOrNull(WAIT_TIMEOUT / 2) { controller.state.first(condition) } } } }
            assertTrue(condition(state), "$what, but the state is ${state.screen} with error ${state.error}")
        }
        fun opens(list: ListCase) {
            does { navigate(list.screen) }
            if (list.screen == Screen.Search) { does { search("title") }; clock.pass(400.milliseconds) }
            awaits("${list.screen} shows its first page") { list.titles(it) == listOf("kids", "teen") }
            val more = list.more ?: return
            does(more)
            awaits("${list.screen} shows its second page") { list.titles(it) == listOf("kids", "teen", "adult") }
        }
        fun records(titles: (ApplicationState) -> List<String>): MutableList<List<String>> {
            val seen = mutableListOf<List<String>>()
            clock.scope.launch { controller.state.collect { seen += titles(it) } }
            clock.settle()
            seen.clear()
            return seen
        }
    }

    private class ListCase(val screen: Screen, val more: (ApplicationController.() -> Unit)? = null, val titles: (ApplicationState) -> List<String>)

    private val lists = listOf(Screen.Discover, Screen.Movies, Screen.Series, Screen.Anime).map { browse ->
        ListCase(browse, { browseMore() }) { it.browseCards.ids() }
    } + listOf(
        ListCase(Screen.Library, { libraryMore() }) { it.libraryPage?.cards.orEmpty().ids() },
        ListCase(Screen.ContinueWatching, { continueWatchingMore() }) { it.continueWatching?.cards.orEmpty().ids() },
        ListCase(Screen.History) { state -> state.history.map { it.entry.card }.ids() },
        ListCase(Screen.Calendar) { state -> state.calendarEntries.map { it.card }.ids() },
        ListCase(Screen.Live) { state -> state.livePage?.channels.orEmpty().map { it.card }.ids() },
        ListCase(Screen.Search) { it.results.ids() },
    )

    private fun viewer(server: Server = Server(), v4: Boolean = false, screen: Screen = Screen.Home, test: Viewer.() -> Unit) =
        ControllerClock().use { clock -> Viewer(clock, server, v4, screen).test() }

    private fun Viewer.loadsTheHomeRowsSecondPage() {
        does { homeRowPage("top") }
        assertEquals(listOf("kids", "teen", "adult"), controller.top(), "the second page is loaded")
    }

    @Test fun aLoweredLimitDropsTheTitlesAHomeRowLoadedBefore() {
        for (v4 in listOf(false, true)) viewer(v4 = v4) {
            loadsTheHomeRowsSecondPage()
            server.limitLowered()
            checks()
            assertEquals(listOf("kids"), controller.top(), "v4=$v4: only titles the server lists under the new limit stay")
        }
    }

    @Test fun everyMoveThatCanTakeTitlesAwayDropsTheLoadedPages() {
        for (v4 in listOf(false, true)) for (moved in listOf("configuration", "addons", "home", "unheard-of")) viewer(v4 = v4) {
            loadsTheHomeRowsSecondPage()
            server.limitLowered(moved)
            checks()
            assertEquals(listOf("kids"), controller.top(), "v4=$v4: $moved moved")
        }
    }

    @Test fun aMoveThatTakesNoTitleAwayKeepsTheLoadedPages() {
        for (v4 in listOf(false, true)) for (moved in listOf("library", "preferences", "profiles")) viewer(v4 = v4) {
            loadsTheHomeRowsSecondPage()
            server.revisions = base + (moved to "moved")
            checks()
            assertEquals(listOf("kids", "teen", "adult"), controller.top(), "v4=$v4: $moved moved, so the row must not jump")
        }
    }

    @Test fun aMovedLibraryLeavesABrowsePageAlone() {
        for (v4 in listOf(false, true)) viewer(v4 = v4) {
            opens(lists.first { it.screen == Screen.Movies })
            val before = server.requests.count { it.endsWith("/discover") || it.endsWith("/browse") }
            server.revisions = base + ("library" to "5")
            checks()
            assertEquals(listOf("kids", "teen", "adult"), state.browseCards.ids(), "v4=$v4")
            assertEquals(before, server.requests.count { it.endsWith("/discover") || it.endsWith("/browse") }, "v4=$v4: nothing is read again")
        }
    }

    @Test fun aPageOnItsWayWhenTheLimitDropsIsNotAdded() {
        for (v4 in listOf(false, true)) viewer(v4 = v4) {
            val held = CompletableDeferred<Unit>()
            server.holdPage = held
            does { homeRowPage("top") }
            server.limitLowered(); server.home = home(7, cards("kids"))
            checks()
            does { held.complete(Unit) }
            assertEquals(listOf("kids"), controller.top(), "v4=$v4")

            server.holdPage = null; server.page = cards("cartoon")
            does { homeRowPage("top") }
            assertEquals(listOf("kids", "cartoon"), controller.top(), "v4=$v4: the row goes on loading under the new limit")
        }
    }

    @Test fun aRowWhoseListGrowsUnderTheNewLimitOffersTheRestAgain() {
        for (v4 in listOf(false, true)) viewer(v4 = v4) {
            fun seeAll() = state.rowSeeAll(state.home!!.rows.single { it.id == "top" })
            loadsTheHomeRowsSecondPage()
            assertNull(seeAll(), "v4=$v4: the row holds its whole list")
            server.revisions = base + ("policy" to "moved")
            server.home = home(7, cards("kids", "teen")); server.page = (1..70).map { card("more$it") }
            checks()
            does { homeRowPage("top") }
            assertEquals(60, controller.top()?.size, "v4=$v4")
            assertNotNull(seeAll(), "v4=$v4: the row stops short of the longer list")
        }
    }

    @Test fun theListOnScreenReadsItsTitlesAgainInPlace() {
        for (list in lists) viewer {
            opens(list)
            val seen = records(list.titles)
            server.limitLowered()
            checks()
            awaits("${list.screen} shows only what the new limit allows") { list.titles(it) == listOf("kids") }
            assertTrue(seen.none { it.isEmpty() }, "${list.screen} must not blank while it reads again: $seen")
            assertNull(state.error, "${list.screen}")
        }
    }

    @Test fun aV4BrowsePageReadsItsTitlesAgain() = viewer(v4 = true) {
        val movies = lists.first { it.screen == Screen.Movies }
        opens(movies)
        server.limitLowered()
        checks()
        awaits("Movies shows only what the new limit allows") { movies.titles(it) == listOf("kids") }
    }

    @Test fun backToAListShowsOnlyWhatTheNewLimitAllows() {
        for (list in lists) viewer {
            opens(list)
            does { open(card("kids")) }
            assertEquals(Screen.Details, state.screen)
            val seen = records(list.titles)
            server.limitLowered()
            checks()
            assertTrue(list.titles(state).none { it in forbidden }, "${list.screen} is hidden and must let its titles go: ${list.titles(state)}")
            seen.clear()
            does { navigateBack() }
            if (list.screen == Screen.Search) clock.pass(400.milliseconds)
            assertEquals(list.screen, state.screen)
            awaits("${list.screen} is read again") { list.titles(it) == listOf("kids") }
            assertTrue(seen.none { titles -> titles.any { it in forbidden } }, "${list.screen}: $seen")
        }
    }

    @Test fun aListThatCannotBeReadAgainShowsTheErrorInsteadOfItsOldTitles() = viewer {
        opens(lists.first { it.screen == Screen.Movies })
        server.limitLowered(); server.listsFail = true
        checks()
        assertEquals(emptyList(), state.browseCards)
        assertNotNull(state.error)

        server.listsFail = false
        does { navigate(Screen.Home) }
        does { navigate(Screen.Movies) }
        awaits("Movies loads once the server answers") { it.browseCards.ids() == listOf("kids") }
    }

    @Test fun aFilterThatFailedIsStillTheOneTryAgainReads() {
        for (v4 in listOf(false, true)) viewer(v4 = v4) {
            opens(lists.first { it.screen == Screen.Movies })
            server.listsFail = true
            does { browseFilter("genre", "Comedy") }
            awaits("v4=$v4: the filter fails") { it.error != null && !it.busy }
            server.limitLowered()
            checks()
            assertEquals(emptyList(), state.browseCards, "v4=$v4")
            assertNotNull(state.error, "v4=$v4: the page still says what went wrong")
            assertNotNull(state.browseControls, "v4=$v4: the page keeps its filters")

            server.listsFail = false
            does { retryBrowse() }
            awaits("v4=$v4: the filter is read again") { it.browseCards.ids() == listOf("kids") }
            assertEquals("Comedy", state.browseQuery.genre, "v4=$v4")
            assertNull(state.error, "v4=$v4")
        }
    }

    @Test fun comingBackFromChangeServerDropsWhatTheLimitForbidsByThen() {
        for (v4 in listOf(false, true)) viewer(v4 = v4) {
            val movies = lists.first { it.screen == Screen.Movies }
            loadsTheHomeRowsSecondPage()
            opens(movies)
            does { changeServer() }
            assertEquals(Screen.Connect, state.screen)
            server.limitLowered()
            does { returnToServer() }
            assertEquals(Screen.Movies, state.screen)
            awaits("v4=$v4: Movies shows only what the new limit allows") { movies.titles(it) == listOf("kids") }
            assertEquals(listOf("kids"), controller.top(), "v4=$v4")
        }
    }

    @Test fun suggestedSearchesComeFromTheTitlesStillAllowed() = viewer {
        loadsTheHomeRowsSecondPage()
        does { navigate(Screen.Search) }
        assertEquals(listOf("kids", "teen", "adult"), state.trendingSearches)
        server.limitLowered()
        checks()
        assertEquals(listOf("kids"), state.trendingSearches)
    }

    @Test fun theOpenTitlesRecommendationsFollowTheNewLimit() {
        for (v4 in listOf(false, true)) viewer(v4 = false) {
            does { open(card("kids")) }
            assertEquals(listOf("kids", "teen", "adult"), state.detail?.recommendations?.ids())
            controller.connection?.v4Supported = v4
            server.limitLowered()
            checks()
            assertEquals(listOf("kids"), state.detail?.recommendations?.ids(), "v4=$v4")
            assertEquals("kids", state.detail?.item?.identity?.id)
            assertNull(state.error)
        }
    }

    @Test fun anEarlierTitleIsReadAgainOnTheWayBack() = viewer {
        does { open(card("kids")) }
        does { open(card("watching")) }
        assertEquals(listOf("kids", "teen", "adult"), state.detailHistory.single().detail.recommendations.ids())
        server.limitLowered()
        checks()
        assertEquals(emptyList(), state.detailHistory.single().detail.recommendations.ids())
        does { backDetails() }
        assertEquals("kids", state.detail?.item?.identity?.id)
        assertFalse(state.detailShell)
        assertEquals(listOf("kids"), state.detail?.recommendations?.ids())
    }

    @Test fun aSavedTitleTheServerRefusesOpensHomeInstead() = viewer {
        server.limitLowered()
        controller.pendingReopen = ReopenRoute("12", SavedNavigation("Details", BrowseQuery("movie"), detail = card("adult"), detailReturn = "Movies"))
        does { resumeReopen() }
        assertTrue(server.requests.any { it == "/api/meta/movie/adult" }, "${server.requests.toList()}")
        assertEquals(Screen.Home, state.screen)
        assertNull(state.detail)
    }

    @Test fun theOpenTitleItselfClosesWhenTheNewLimitForbidsIt() = viewer {
        does { open(card("adult")) }
        assertFalse(state.detailShell)
        server.limitLowered()
        checks()
        assertTrue(state.detailShell, "nothing of the title is left to play")
        assertEquals(emptyList(), state.detail?.recommendations.orEmpty().ids())
        assertNotNull(state.error)
    }

    @Test fun aTitleTheServerRefusesDoesNotOpenAndItsListIsCheckedAgain() = viewer {
        val movies = lists.first { it.screen == Screen.Movies }
        opens(movies)
        server.limitLowered()
        val checksBefore = server.requests.count { it.endsWith("/revisions") }
        does { open(card("adult")) }
        assertEquals(Screen.Details, state.screen)
        assertTrue(state.detailShell, "the title shows no episodes and nothing to play")
        assertNotNull(state.error)
        assertEquals(checksBefore + 1, server.requests.count { it.endsWith("/revisions") }, "a refusal asks the server what changed")
        does { navigateBack() }
        awaits("Movies is read again") { movies.titles(it) == listOf("kids") }
    }

    @Test fun aTitleTheServerRefusesDoesNotPlay() {
        for (v4 in listOf(false, true)) viewer(v4 = v4) {
            loadsTheHomeRowsSecondPage()
            server.limitLowered()
            does { playTitle(card("adult")) }
            assertNull(state.playback, "v4=$v4")
            assertFalse(state.findingSources, "v4=$v4")
            assertNotNull(state.error, "v4=$v4")
            assertTrue(server.requests.none { "/gateway" in it || "/streams" in it }, "v4=$v4: ${server.requests.toList()}")
            assertEquals(listOf("kids"), controller.top(), "v4=$v4: the row the title was opened from let it go")
        }
    }
}
