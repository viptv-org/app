package org.viptv.app

import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.calendarMonthWindow
import org.viptv.app.connection.calendarWindow
import org.viptv.app.features.calendar.CALENDAR_EMPTY_DAY_ALL
import org.viptv.app.features.calendar.CALENDAR_EMPTY_DAY_YOUR_SHOWS
import org.viptv.app.features.calendar.CALENDAR_EMPTY_WEEK
import org.viptv.app.features.continuewatching.CONTINUE_EMPTY_TITLE
import org.viptv.app.features.browse.CATALOG_NO_TITLES_TITLE
import org.viptv.app.features.library.MY_LIST_EMPTY_TITLE
import org.viptv.app.features.live.LiveNoChannelsHeadline
import org.viptv.app.features.live.LiveNoSourceHeadline
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.LISTS
import org.viptv.app.state.Screen
import org.viptv.app.state.asks
import org.viptv.app.state.browseFilter
import org.viptv.app.state.calendarCategory
import org.viptv.app.state.calendarMonth
import org.viptv.app.state.calendarWeek
import org.viptv.app.state.filterLive
import org.viptv.app.state.libraryQuery
import org.viptv.app.state.navigate
import org.viptv.app.state.navigateBack
import org.viptv.app.state.search
import org.viptv.app.state.searchLive
import org.viptv.engine.wire.LiveGroup
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@TestTimeout(300)
class ListLeftUnansweredTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()
    @get:Rule val calendarDay = MergedCalendarWire.fixedClock()

    private class ListPage(val screen: Screen, val title: String, val readOnlyOnThePage: Boolean = false, val reads: (String) -> Boolean) {
        override fun toString() = screen.name
    }

    private fun browse(screen: Screen, type: String, title: String) =
        ListPage(screen, title) { it.startsWith("GET /api/discover") && "type=$type" in it }

    private fun own(screen: Screen, path: String, title: String = "Harbor Lights 1", readOnlyOnThePage: Boolean = false) =
        ListPage(screen, title, readOnlyOnThePage) { it.startsWith("GET $path") }

    private val pages = listOf(
        browse(Screen.Discover, "movie", "Harbor Lights 1"), browse(Screen.Movies, "movie", "Harbor Lights 1"),
        browse(Screen.Series, "series", "Quiet Orbit 1"), browse(Screen.Anime, "anime", "Paper Lantern 1"),
        own(Screen.Library, "/api/profiles/1/library"),
        own(Screen.ContinueWatching, "/api/profiles/1/continue", readOnlyOnThePage = true),
        own(Screen.History, "/api/profiles/1/history", readOnlyOnThePage = true),
        own(Screen.Calendar, "/api/calendar", "Quiet Orbit 1", readOnlyOnThePage = true),
        own(Screen.Live, "/api/profiles/1/live/channels", "Harbor News 1"),
        own(Screen.Search, "/api/search"))

    private val empty = listOf(CATALOG_NO_TITLES_TITLE, MY_LIST_EMPTY_TITLE, CONTINUE_EMPTY_TITLE, "Nothing watched yet", CALENDAR_EMPTY_WEEK,
        CALENDAR_EMPTY_DAY_ALL, CALENDAR_EMPTY_DAY_YOUR_SHOWS, LiveNoChannelsHeadline, LiveNoSourceHeadline, "No matching titles")

    private fun page(screen: Screen) = pages.first { it.screen == screen }

    private fun others(list: ListPage, vararg screens: Screen) = screens.filter { it != list.screen }.take(2).map(::page)

    private fun RetryApp.open(list: ListPage) {
        controller.navigate(list.screen)
        if (list.screen == Screen.Search) controller.search("harbor")
    }

    private fun RetryApp.waitAWhile(frames: Int = 40) = repeat(frames) { frames(); clock.pass(16.milliseconds) }

    private fun RetryApp.asks(list: ListPage) = server.asked.snapshot().filter(list.reads)

    private fun RetryApp.loads(list: ListPage, at: String) {
        assertEquals(list.screen, state.screen, at)
        assertTrue(empty.none(::shows), "$at the page says ${labels().filter { label -> empty.any { it in label } }}")
        assertTrue(state.busy && loading(), "$at nothing says it is loading: ${labels().take(40)}")
    }

    private fun RetryApp.answered(list: ListPage) = !state.busy && state.screen == list.screen && shows(list.title)

    private fun RetryApp.holdAnswers() = CompletableDeferred<Unit>().also { server.hold = it }

    private fun RetryApp.release(held: CompletableDeferred<Unit>) {
        server.hold = null
        held.complete(Unit)
    }

    private fun RetryApp.comesBackTo(list: ListPage, from: ListPage) {
        val held = holdAnswers()
        val before = asks(list).size
        back()
        repeat(20) { frames(); loads(list, "coming back") }
        waitAWhile()
        capture("list-left-$list-for-$from-1-back")
        loads(list, "while it is read again")
        assertEquals(1, asks(list).size - before, "reads of the list after coming back: ${asks(list).drop(before)}")
        release(held)
        until("the list") { answered(list) }
        waitAWhile()
        capture("list-left-$list-for-$from-2-later")
        val sent = asks(list).drop(before)
        assertEquals(sent.distinct(), sent, "nothing is asked twice")
    }

    private fun every(surface: TestSurface, on: List<ListPage> = pages, from: (ListPage) -> List<ListPage>, check: RetryApp.(ListPage, ListPage) -> Unit) {
        val problems = on.flatMap { list -> from(list).mapNotNull { other ->
            RetryApp(surface, images, density = 1f).use { app ->
                try {
                    app.frames(10)
                    app.check(list, other)
                    null
                } catch (problem: Throwable) {
                    app.server.hold?.let { app.release(it) }
                    app.waitAWhile()
                    app.capture("list-left-$list-for-$other-2-later")
                    "$list, left for $other, on $surface: ${problem.message}; later it shows ${app.labels().takeLast(6)}"
                }
            }
        } }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
    }

    private fun leftForAPageThatIsStillLoading(surface: TestSurface) = every(surface, from = { others(it, Screen.Library, Screen.Series, Screen.Search) }) { list, other ->
        val held = holdAnswers()
        open(list)
        until("the list's first request") { asks(list).isNotEmpty() }
        open(other)
        until("the other page's request") { asks(other).isNotEmpty() }
        waitAWhile(10)
        try { comesBackTo(list, other) } finally { held.complete(Unit) }
    }

    private fun leftForAPageThatAnswered(surface: TestSurface) = every(surface, from = { others(it, Screen.Library, Screen.Series).take(1) }) { list, other ->
        val held = holdAnswers()
        open(list)
        until("the list's first request") { asks(list).isNotEmpty() }
        server.hold = null
        open(other)
        until("the other page") { answered(other) }
        comesBackTo(list, other)
        held.complete(Unit)
    }

    private fun leftAfterItFailed(surface: TestSurface) = every(surface, from = { others(it, Screen.Library, Screen.Series).take(1) }) { list, other ->
        server.failing = list.reads
        open(list)
        until("the failure") { !state.busy && state.error != null }
        server.failing = { false }
        open(other)
        until("the other page") { answered(other) }
        comesBackTo(list, other)
    }

    private fun stillBeingRead(surface: TestSurface) = every(surface, pages.filterNot { it.readOnlyOnThePage }, { listOf(it) }) { list, _ ->
        val held = holdAnswers()
        open(list)
        until("the list's first request") { asks(list).isNotEmpty() }
        controller.navigate(Screen.Home)
        waitAWhile(10)
        val before = asks(list).size
        controller.navigateBack()
        repeat(20) { frames(); loads(list, "coming back") }
        assertEquals(emptyList(), asks(list).drop(before), "reads of the list after coming back")
        release(held)
        until("the list") { answered(list) }
        waitAWhile()
        val sent = asks(list).drop(before)
        assertEquals(sent.distinct(), sent, "nothing is asked twice")
    }

    @Test fun aListLeftForAPageThatIsStillLoadingIsReadAgainOnThePhone() = leftForAPageThatIsStillLoading(Surfaces.phone)
    @Test fun aListLeftForAPageThatIsStillLoadingIsReadAgainOnTheTv() = leftForAPageThatIsStillLoading(Surfaces.tv)
    @Test fun aListLeftForAPageThatAnsweredIsReadAgainOnThePhone() = leftForAPageThatAnswered(Surfaces.phone)
    @Test fun aListLeftForAPageThatAnsweredIsReadAgainOnTheTv() = leftForAPageThatAnswered(Surfaces.tv)
    @Test fun aListLeftAfterItFailedIsReadAgainOnThePhone() = leftAfterItFailed(Surfaces.phone)
    @Test fun aListLeftAfterItFailedIsReadAgainOnTheTv() = leftAfterItFailed(Surfaces.tv)
    @Test fun aListThatIsStillBeingReadIsNotReadTwiceOnThePhone() = stillBeingRead(Surfaces.phone)
    @Test fun aListThatIsStillBeingReadIsNotReadTwiceOnTheTv() = stillBeingRead(Surfaces.tv)

    private class Question(val list: Screen, val first: RetryApp.() -> Unit, val second: RetryApp.() -> Unit, val wanted: String, val asked: (ApplicationState) -> String?)

    private val questions = listOf(
        Question(Screen.Discover, { controller.navigate(Screen.Discover, browse = BrowseQuery("movie", genre = "Comedy")) },
            { controller.navigate(Screen.Discover, browse = BrowseQuery("movie", genre = "Drama")) }, "Comedy") { it.browseQuery.genre },
        Question(Screen.Library, { controller.navigate(Screen.Library) },
            { controller.navigate(Screen.Library); controller.libraryQuery(state.libraryQuery.copy(show = "watched")) }, "all") { it.libraryQuery.show },
        Question(Screen.Search, { controller.navigate(Screen.Search); controller.search("harbor") },
            { controller.navigate(Screen.Search); controller.search("orbit") }, "harbor") { it.searchTerm })

    @Test fun backToAnOlderListIsNotAnsweredByTheReadOfANewerOne() {
        val problems = listOf(Surfaces.phone, Surfaces.tv).flatMap { surface -> questions.mapNotNull { question ->
            RetryApp(surface, images, density = 1f).use { app -> with(app) {
                try {
                    val list = page(question.list)
                    server.streams = true
                    server.slow = setOf("addon:7")
                    frames(10)
                    question.first(app)
                    until("the first list") { answered(list) }
                    controller.navigate(Screen.Home)
                    waitAWhile(10)
                    val held = holdAnswers()
                    val before = asks(list).size
                    question.second(app)
                    until("the second list's request") { asks(list).size > before }
                    waitAWhile(10)
                    repeat(2) { controller.navigateBack(); frames(4) }
                    release(held)
                    until("the first list again") { answered(list) }
                    waitAWhile()
                    assertEquals(question.wanted, question.asked(state))
                    null
                } catch (problem: Throwable) { "${question.list} on $surface: ${problem.message}" }
            } }
        } }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
    }

    private class Older(val list: Screen, val filter: String, val value: () -> String, val change: ApplicationController.() -> Unit,
        val first: ApplicationController.() -> Unit = {}) {
        override fun toString() = "$list by $filter"
    }

    private val olderLists = listOf(Screen.Discover, Screen.Movies, Screen.Series, Screen.Anime).map { tab ->
        Older(tab, "genre", { "Drama" }, { browseFilter("genre", "Drama") })
    } + listOf(
        Older(Screen.Library, "show", { "watched" }, { libraryQuery(state.value.libraryQuery.copy(show = "watched")) }),
        Older(Screen.Search, "query", { "orbit" }, { search("orbit") }),
        Older(Screen.Live, "group_id", { "news" }, { filterLive("news") }),
        Older(Screen.Live, "search", { "harbor" }, { searchLive("harbor") }),
        Older(Screen.Calendar, "type", { "movie" }, { calendarCategory("movie") }),
        Older(Screen.Calendar, "month", { calendarMonthWindow(1).month!! }, { calendarMonth(1) }),
        Older(Screen.Calendar, "start", { calendarWindow(7).start }, { calendarWeek(1) }, first = { calendarWeek(0) }))

    private fun RetryApp.settles(condition: () -> Boolean): Boolean {
        repeat(200) { frames(); if (condition()) return true; clock.pass(16.milliseconds) }
        return false
    }

    private fun RetryApp.showsNewerRows(older: Older): List<String> {
        val list = page(older.list)
        val name = "older-${older.list}-${older.filter}"
        server.groups = listOf(LiveGroup("news", "News"), LiveGroup("films", "Films"))
        server.says = { ask -> if (list.reads(ask)) if ("${older.filter}=${older.value()}" in ask) "Newer" else "Older" else null }
        frames(10)
        open(list)
        older.first(controller)
        until("the older list") { !state.busy && shows("Older ${list.title}") }
        controller.navigate(Screen.Home)
        waitAWhile(10)
        open(list)
        older.change(controller)
        until("the newer list") { !state.busy && shows("Newer ${list.title}") }
        waitAWhile(10)
        capture("$name-1-newer")
        val held = holdAnswers()
        val before = asks(list).size
        val problems = mutableSetOf<String>()
        controller.navigateBack()
        frames(4)
        controller.navigateBack()
        repeat(40) {
            frames()
            if (state.screen != older.list) problems += "Back opened ${state.screen}"
            if (shows("Newer ")) problems += "Back shows the newer rows"
            if (empty.any(::shows)) problems += "Back says the list is empty"
            if (!shows("Older ${list.title}") && !loading()) problems += "Back shows neither the older rows nor that they load"
            clock.pass(16.milliseconds)
        }
        capture("$name-2-back")
        val asked = asks(list).drop(before)
        if (asked.size != 1) problems += "Back asked $asked"
        release(held)
        if (!settles { !state.busy && shows("Older ${list.title}") }) problems += "the older rows never come back"
        waitAWhile()
        capture("$name-3-later")
        if (shows("Newer ")) problems += "the newer rows stay"
        val sent = asks(list).drop(before)
        if (sent.distinct() != sent) problems += "asked twice: $sent"
        return problems.map { "$older on $surface: $it" }
    }

    private fun backToAnOlderFilter(surface: TestSurface) {
        val filtered = LISTS.filter { ApplicationState(selectedProfile = "1", searchTerm = "harbor").asks(it)?.filter != null }
        assertEquals(filtered.toSet(), olderLists.map { it.list }.toSet(), "the lists a filter can change")
        val problems = olderLists.flatMap { older -> RetryApp(surface, images, density = 1f).use { app ->
            try { app.showsNewerRows(older) } catch (problem: Throwable) { listOf("$older on $surface: ${problem.message}") }
        } }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
    }

    @Test fun backToAnOlderFilterNeverShowsTheNewerRowsOnThePhone() = backToAnOlderFilter(Surfaces.phone)
    @Test fun backToAnOlderFilterNeverShowsTheNewerRowsOnTheTv() = backToAnOlderFilter(Surfaces.tv)
}
