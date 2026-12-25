package org.viptv.app

import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.features.calendar.CALENDAR_EMPTY_DAY_ALL
import org.viptv.app.features.calendar.CALENDAR_EMPTY_DAY_YOUR_SHOWS
import org.viptv.app.features.calendar.CALENDAR_EMPTY_WEEK
import org.viptv.app.features.continuewatching.CONTINUE_EMPTY_TITLE
import org.viptv.app.features.browse.CATALOG_NO_TITLES_TITLE
import org.viptv.app.features.library.MY_LIST_EMPTY_TITLE
import org.viptv.app.features.live.LiveNoChannelsHeadline
import org.viptv.app.features.live.LiveNoSourceHeadline
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.libraryQuery
import org.viptv.app.state.navigate
import org.viptv.app.state.navigateBack
import org.viptv.app.state.search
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
}
