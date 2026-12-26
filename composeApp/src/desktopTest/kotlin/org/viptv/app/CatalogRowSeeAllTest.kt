package org.viptv.app

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.navigationevent.NavigationEventDispatcher
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.selectedCatalog
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

@RunWith(CaseRunner::class)
class CatalogRowSeeAllTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val movies = CatalogList(1, "movie", "top", "Popular Movies", 90)
    private val sameName = CatalogList(2, "movie", "top", "Island Movies", 90)
    private val series = CatalogList(1, "series", "top", "Popular Series", 40)
    private val short = CatalogList(1, "movie", "short", "Short Films", 30)

    private fun CatalogHomeApp.loadRow(list: CatalogList) {
        while (row(list).next_cursor != null) {
            clock.act { controller.homeRowPage(list.row) }
            check(list.row !in state.homeRowErrors) { "${list.title} did not load" }
        }
        frames(2)
    }

    private fun CatalogHomeApp.seeAll(list: CatalogList) = state.rowSeeAll(row(list))

    private fun CatalogHomeApp.opened(list: CatalogList) = until("${list.title} on its page") { state.browseCards.isNotEmpty() && !state.busy }

    private fun row(browse: HomeBrowseAction?, state: RowState = RowState.READY) = HomeRow(id = "row", title = "Popular", provider_id = "addon:1",
        state = state, cards = emptyList(), browse = browse)

    private fun discover(vararg query: Pair<String, String>) =
        HomeBrowseAction(HomeBrowseTarget.DISCOVER, query.map { (id, value) -> QueryValue(id, listOf(value)) })

    @Test fun everyRowThatOpensDiscoverEndsWithItsOwnList() {
        val home = ApplicationState(selectedProfile = "1")
        val list = discover("type" to "movie", "catalog" to "top", "addon_id" to "2", "genre" to "Comedy")
        assertEquals(RowSeeAll(Screen.Movies, "Popular", "Browse and filter", browse = BrowseQuery("movie", "top", addon_id = 2,
            values = listOf(QueryValue("genre", listOf("Comedy"))))), home.rowSeeAll(row(list)))
        assertNotNull(home.rowSeeAll(row(list, RowState.PENDING)), "the heading link does not wait for the titles")
        for ((type, screen) in listOf("Movie" to Screen.Movies, "series" to Screen.Series, "anime" to Screen.Discover, "documentary" to Screen.Discover))
            assertEquals(screen, home.rowSeeAll(row(discover("type" to type, "catalog" to "top")))?.screen, type)
        assertEquals(BrowseQuery("movie", "top", "local-1"),
            home.rowSeeAll(row(discover("type" to "movie", "catalog" to "top", "connection_id" to "local-1")))?.browse)
        assertNull(home.rowSeeAll(row(null)), "a row that opens nothing")
        assertNull(home.rowSeeAll(row(HomeBrowseAction(HomeBrowseTarget.LIBRARY, list.query))), "a row that opens another page")
    }

    @Test fun aRowStopsAtSixtyTitlesAndThenOffersTheRest() = CatalogHomeApp(deterministicImages, CatalogServer(listOf(movies))).use { app ->
        app.loadRow(movies)
        assertEquals((1..60).map { "Popular Movies $it" }, app.titles(movies))
        assertEquals(listOf("1:movie:top@12", "1:movie:top@36"), app.server.pages.toList(), "nothing past the limit is read")
        assertTrue(app.seeAll(movies) != null, "the rest is one press away")
    }

    @Test fun aRowThatHoldsItsWholeListHasNothingMoreToOffer() = CatalogHomeApp(deterministicImages, CatalogServer(listOf(short, series))).use { app ->
        assertNotNull(app.seeAll(short), "more is still coming")
        app.loadRow(short); app.loadRow(series)
        assertEquals(30, app.titles(short).size)
        assertNull(app.seeAll(short))
        assertEquals(40, app.titles(series).size)
        assertNull(app.seeAll(series))
        app.clock.act { app.controller.pullToRefresh() }
        assertEquals(30, app.titles(short).size, "a refresh keeps the whole list")
        assertNull(app.seeAll(short))
    }

    @Test fun aServerThatNeverSaysThereIsMoreStillGetsTheCardAndTheLink() =
        CatalogHomeApp(deterministicImages, CatalogServer(listOf(movies, series), cursors = false), 1280, 900, desktopChrome = true).use { app ->
            app.frames(20)
            assertEquals(2, app.headingLinks().size, "both headings carry the link")
            app.scrollToEnd(movies)
            assertTrue(app.shown("See all Popular Movies"))
            assertEquals(emptyList(), app.server.pages.toList(), "a row without a cursor reads nothing more")
        }

    @Test fun placeholdersHoldTheEndOfTheRowUntilNothingMoreIsComing() = CatalogHomeApp(deterministicImages, CatalogServer(listOf(movies))).use { app ->
        app.frames(20)
        assertEquals(1, app.headingLinks().size, "the heading link is there as soon as the row is")
        app.server.hold = CompletableDeferred()
        app.scrollToEnd(movies)
        app.clock.settle(); app.frames(4)
        assertTrue(movies.row in app.state.homeRowBusy, "the next page is on its way")
        assertFalse(app.shown("See all Popular Movies"), "no card to be pushed along by the next page")
        app.server.hold!!.complete(Unit); app.server.hold = null
        app.until("the row's sixty titles") { app.scrollToEnd(movies); app.titles(movies).size == 60 }
        app.scrollToEnd(movies)
        assertTrue(app.shown("See all Popular Movies"))
    }

    @Test fun aFailedPageOffersARetryAndTheWholeList() {
        for (television in listOf(false, true)) CatalogHomeApp(deterministicImages, CatalogServer(listOf(movies)).apply { failing = { it == 12 } },
            if (television) 960 else 1280, if (television) 540 else 900, television = television).use { app ->
            app.frames(20)
            app.until("the failure") { app.scrollToEnd(movies); movies.row in app.state.homeRowErrors }
            app.scrollToEnd(movies)
            assertTrue(app.shown("Retry"), "the retry stays")
            assertTrue(app.shown("See all Popular Movies"), "and so does the way to the whole list")
        }
    }

    @Test fun theListOpensInTheSameFrameAsThePress() = CatalogHomeApp(deterministicImages, CatalogServer(listOf(series, movies, sameName))).use { app ->
        app.clock.act { app.controller.navigate(Screen.Series) }
        app.opened(series)
        app.clock.act { app.controller.navigateBack() }
        app.frames(20)
        app.server.hold = CompletableDeferred()
        app.server.pages.clear()
        val row = requireNotNull(app.seeAll(movies))
        app.headingLinks()[1].invoke()
        app.frames(1)
        assertEquals(Screen.Movies, app.state.screen)
        assertEquals(row.browse, app.state.browseQuery, "the page already belongs to the pressed list")
        assertTrue(app.state.busy && app.state.browseCards.isEmpty(), "placeholders, not the series read before")
        assertNull(app.state.browseControls, "and not the series' filters")
        app.server.hold!!.complete(Unit); app.server.hold = null
        app.opened(movies)
        assertEquals(app.titles(movies), app.state.browseCards.take(12).map { it.title }, "the titles on Home come first, in the same order")
        assertEquals(movies.title, app.state.browseControls?.selectedCatalog(app.state.browseQuery)?.title, "the filter bar has the list chosen")
    }

    @Test fun twoAddonsWithTheSameCatalogNameOpenTheirOwnList() = CatalogHomeApp(deterministicImages, CatalogServer(listOf(movies, sameName))).use { app ->
        for (list in listOf(sameName, movies, sameName)) {
            app.server.pages.clear()
            app.clock.act { app.seeAll(list)!!.let { app.controller.navigate(it.screen, browse = it.browse) } }
            app.opened(list)
            assertEquals(listOf("${list.addon}:movie:top@0"), app.server.pages.toList())
            assertEquals(app.titles(list), app.state.browseCards.take(12).map { it.title })
            assertEquals(list.title, app.state.browseControls?.selectedCatalog(app.state.browseQuery)?.title)
            app.clock.act { app.controller.browseFilter("genre", "Comedy") }
            app.opened(list)
            assertEquals("${list.addon}:movie:top@0", app.server.pages.last(), "a filter stays inside the list")
            app.clock.act { app.controller.navigateBack() }
            assertEquals(Screen.Home, app.state.screen)
        }
    }

    @Test fun anOpenedListStartsAtItsTop() = CatalogHomeApp(deterministicImages, CatalogServer(listOf(movies, sameName))).use { app ->
        fun CatalogList.startsOnScreen() = app.nodes().any { app.label(it).startsWith("$title 1 ") || app.label(it) == "$title 1" }
        app.clock.act { app.controller.navigate(Screen.Movies) }
        app.opened(movies)
        app.until("a scrolled page") {
            app.nodes().first { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
                .config[SemanticsActions.ScrollBy].action!!.invoke(0f, 2_000f)
            !movies.startsOnScreen()
        }
        app.clock.act { app.controller.navigate(Screen.Home) }
        app.frames(20)
        app.headingLinks()[1].invoke()
        app.opened(sameName)
        app.frames(20)
        assertTrue(sameName.startsOnScreen(), "the first title is on screen: ${app.nodes().map(app::label)}")
    }

    @Test fun aPageLeftEarlierComesBackWithItsOwnList() = CatalogHomeApp(deterministicImages, CatalogServer(listOf(movies, sameName))).use { app ->
        app.clock.act { app.controller.navigate(Screen.Movies) }
        app.opened(movies)
        app.clock.act { app.controller.navigate(Screen.Home) }
        app.clock.act { app.seeAll(sameName)!!.let { app.controller.navigate(it.screen, browse = it.browse) } }
        app.opened(sameName)
        app.clock.act { app.controller.navigateBack() }
        assertEquals(Screen.Home, app.state.screen)
        app.server.hold = CompletableDeferred()
        app.controller.navigateBack()
        assertEquals(Screen.Movies, app.state.screen)
        assertTrue(app.state.browseCards.none { it.title.startsWith("Island") }, "no title of the other list under this one's filters")
        assertEquals(movies.title, app.state.browseControls?.selectedCatalog(app.state.browseQuery)?.title)
        app.server.hold!!.complete(Unit); app.server.hold = null
        app.opened(movies)
        assertEquals("Popular Movies 1", app.state.browseCards.first().title)
    }

    private val tops = listOf("a hero", "rows only")

    @TestTimeout(180)
    @Test @Each("tops") fun tvReachesTheCardWithTheRemoteAndBackLandsOnIt(top: String) {
        val featured = Card(MediaIdentity("hero", "movie", emptyList()), provider_id = "addon:1", title = "Harbour", badges = emptyList()).takeIf { top == "a hero" }
        CatalogHomeApp(deterministicImages, CatalogServer(listOf(series, movies)).apply { hero = featured },
            960, 540, television = true).use { app ->
            app.frames(20)
            for (list in listOf(series, movies)) app.until("focus on ${list.title}") {
                if (app.focused().none { it.contains(list.title) }) app.press(Key.DirectionDown)
                app.focused().any { it.contains(list.title) }
            }
            app.until("the card after the sixtieth title") {
                if (app.focused().none { it.startsWith("See all") }) app.press(Key.DirectionRight, frames = 2)
                app.focused().any { it.startsWith("See all") }
            }
            assertEquals(listOf("See all Popular Movies"), app.focused().filter { it.startsWith("See all") })
            assertEquals(60, app.titles(movies).size)
            app.press(Key.Enter)
            assertEquals(Screen.Movies, app.state.screen)
            app.opened(movies)
            app.server.inserted = 1
            app.clock.act { app.controller.navigateBack() }
            app.until("focus back on the card") { app.focused().any { it == "See all Popular Movies" } }
            app.clock.act { app.controller.pullToRefresh() }
            app.frames(20)
            assertEquals("Popular Movies Arrival 1", app.titles(movies).first(), "the refresh landed")
            assertTrue(app.titles(movies).size >= 60, "the row is as long as it was")
            assertTrue(app.focused().any { it == "See all Popular Movies" }, "focus stays on the card: ${app.focused()}")
        }
    }

    @TestTimeout(180)
    @Test fun tvRetryAtTheEndOfARowKeepsFocusInTheRow() = CatalogHomeApp(deterministicImages, CatalogServer(listOf(movies)).apply { failing = { it == 12 } },
        960, 540, television = true).use { app ->
        app.frames(20)
        app.until("focus on the row") {
            if (app.focused().none { it.contains("Popular Movies") }) app.press(Key.DirectionDown)
            app.focused().any { it.contains("Popular Movies") }
        }
        app.until("focus on Retry") {
            if (app.focused().none { it.contains("Retry") }) app.press(Key.DirectionRight, frames = 2)
            app.focused().any { it.contains("Retry") }
        }
        app.press(Key.DirectionRight)
        assertTrue(app.focused().any { it.startsWith("See all") }, "the card follows the retry: ${app.focused()}")
        app.press(Key.DirectionLeft)
        app.server.failing = { false }
        app.press(Key.Enter)
        app.until("the next page") { app.titles(movies).size > 12 }
        app.until("focus on a title of the row") { app.focused().any { it.contains("Popular Movies") } }
    }

    @Test fun theWebAddressKeepsTheOpenedList() = CatalogHomeApp(deterministicImages, CatalogServer(listOf(movies, sameName)),
        1280, 900, browser = true).use { app ->
        val back = GlobalBack(app.controller)
        val tab = FakeBrowserTab()
        val history = BrowserBackHistory(tab, NavigationEventDispatcher(), app.clock.scope, { back.canGoBack(app.state) }, { back.canGoForward(app.state) },
            back::back, back::forward) { app.state.webPath(app.controller.pendingWebLocation) }
        tab.popstate = history::moved
        fun changed() { app.clock.act { history.changed() }; app.clock.act { tab.settle() }; app.frames(4) }
        history.start(); changed()
        app.clock.act { app.seeAll(sameName)!!.let { app.controller.navigate(it.screen, browse = it.browse) } }
        changed()
        app.opened(sameName); changed()
        assertEquals("/movies?catalog=top&addon=2", tab.address)
        val address = requireNotNull(tab.address)
        tab.pressBack(); changed()
        assertEquals(Screen.Home, app.state.screen)
        assertEquals("/", tab.address)
        app.clock.act { app.controller.navigate(Screen.Movies) }
        app.opened(movies); changed()
        assertEquals("/movies", tab.address, "the page's usual list needs no address of its own")

        CatalogHomeApp(deterministicImages, app.server, 1280, 900, browser = true).use { reloaded ->
            reloaded.clock.act { reloaded.controller.openWebLocation(WebRoutes.parse(address.substringBefore('?'), address.substringAfter('?'))) }
            reloaded.opened(sameName)
            assertEquals(Screen.Movies, reloaded.state.screen)
            assertEquals("Island Movies 1", reloaded.state.browseCards.first().title)
            assertEquals(address, reloaded.state.webPath(null))
            reloaded.clock.act { reloaded.controller.navigateBack() }
            assertEquals(Screen.Home, reloaded.state.screen)
        }
    }
}
