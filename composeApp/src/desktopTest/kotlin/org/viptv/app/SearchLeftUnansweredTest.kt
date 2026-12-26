package org.viptv.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.connection.SearchResultRow
import org.viptv.app.features.search.SEARCHING
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.app.state.chooseSource
import org.viptv.app.state.closePlayer
import org.viptv.app.state.navigate
import org.viptv.app.state.navigateBack
import org.viptv.app.state.navigateForward
import org.viptv.app.state.retryHome
import org.viptv.app.state.search
import org.viptv.app.state.updateState
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@TestTimeout(300)
@RunWith(CaseRunner::class)
internal class SearchLeftUnansweredTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    class Way(val name: String, val keepsPlace: Boolean = false, val back: RetryApp.() -> Unit = { this.back() }, val leave: RetryApp.() -> Unit)

    class Interrupted(val name: String, val streams: Boolean, val start: RetryApp.() -> Unit)

    class Left(val kind: Interrupted, val way: Way, val surface: TestSurface) {
        override fun toString() = "${kind.name}, back from ${way.name}, on $surface"
    }

    private val waiting = "addon:9"

    private val aTitle = Way("a title", keepsPlace = true) { openCard() }
    private val ways = listOf(aTitle,
        Way("a title with the system's Back", keepsPlace = true, back = { systemBack() }) { openCard() },
        Way("the sources", keepsPlace = true) { controller.chooseSource(server.card("movie", 0)) },
        Way("the player", back = { controller.closePlayer() }) { controller.updateState { it.copy(screen = Screen.Player) } },
        Way("Home with Forward", back = { controller.navigateForward() }) {
            repeat(3) { if (state.screen == Screen.Search) { back(); frames(2) } }
            controller.retryHome()
        },
        Way("a list that is still loading") { controller.navigate(Screen.Library) })

    private val retried = Interrupted("a retry", streams = true) { failedOnce(); press() }
    private val retriedWithoutStream = Interrupted("a retry without the stream", streams = false) { failedOnce(); press() }
    private val first = Interrupted("the first search", streams = true) { ask() }
    private val interrupted = listOf(retried, retriedWithoutStream, first)
    private val unanswered = listOf(true, false).flatMap { streams -> listOf(true, false).map { sent ->
        Interrupted("a search that was ${if (sent) "" else "not yet "}sent${if (streams) "" else " without the stream"}", streams) {
            ask()
            if (sent) until("the search") { asks() > 0 }
        }
    } }

    private fun left(kinds: List<Interrupted>, ways: List<Way>) = listOf(Surfaces.tv, Surfaces.phone).flatMap { surface ->
        kinds.flatMap { kind -> ways.map { Left(kind, it, surface) } }
    }

    private val leftInterrupted = left(interrupted, ways)
    private val leftForATitle = left(interrupted, listOf(aTitle))
    private val leftUnanswered = left(unanswered, ways.filterNot { it.keepsPlace })
    private val leftRunning = left(listOf(first), listOf(aTitle))

    private fun RetryServer.groups(answered: Boolean = true) = List(3) { group ->
        SearchResultRow("addon:${20 + group}", "Add-on ${20 + group}", "addon:${20 + group}", cards = List(6) { card("movie", group * 6 + it) })
    } + found(waiting, "series").let { if (answered) it else it.copy(cards = emptyList(), state = "Failed", message = "No answer") }

    private fun RetryApp.asks() = server.asked.snapshot().count { it.startsWith("GET /api/search") }

    private fun RetryApp.group() = state.searchRows.single { it.id == waiting }

    private fun RetryApp.ask() {
        controller.navigate(Screen.Search)
        controller.search("harbor")
    }

    private fun RetryApp.failedOnce() {
        val held = server.hold
        server.hold = null
        server.search = server.groups(answered = false)
        ask()
        until("the failed group") { !state.busy && group().state == "Failed" }
        frames(30)
        reachTryAgain()
        server.search = server.groups()
        server.hold = held
    }

    private fun RetryApp.reachTryAgain() {
        scrollTo("Try again") { retry() != null }
        reachRetry()
    }

    private fun RetryApp.scrollTo(what: String, there: () -> Boolean) = until(what) { if (!there()) scroll(120f); there() }

    private val RetryApp.opened get() = if (surface.television) "Harbor Lights 15" else "Harbor Lights 9"

    private fun RetryApp.card(): SemanticsNode? =
        nodes().firstOrNull { label(it).contains(opened) && it.config.contains(SemanticsActions.OnClick) }

    private fun RetryApp.reachCard() {
        if (surface.television) repeat(6) {
            if (focused().none { it.contains(opened) }) { card()?.let { focus(it) } ?: key(Key.DirectionDown); frames(30) }
        } else {
            scroll(60f)
            scrollTo(opened) { card() != null }
        }
        frames(30)
    }

    private fun RetryApp.openCard() {
        if (surface.television) key(Key.Enter) else checkNotNull(card()).config[SemanticsActions.OnClick].action!!.invoke()
    }

    private fun RetryApp.leaveAndReturn(way: Way) {
        way.leave(this)
        if (state.screen != Screen.Player) {
            until("another page than Search") { state.screen != Screen.Search }
            frames(20)
        }
        repeat(3) { if (state.screen != Screen.Search) { if (it > 0) frames(2); way.back(this) } }
        assertEquals(Screen.Search, state.screen)
    }

    private fun RetryApp.place(at: String): Offset {
        if (surface.television) assertTrue(focused().singleOrNull().orEmpty().contains(opened), "$at the remote is on ${focused()}, not on $opened")
        return checkNotNull(card()) { "$at $opened is gone: ${labels().take(40)}" }.positionInRoot
    }

    private fun RetryApp.stays(at: String, before: Offset?) {
        assertTrue(shows("Harbor Lights"), "$at the results are gone: ${labels().take(40)}")
        if (before == null) return
        val now = place(at)
        assertTrue(abs(now.x - before.x) < 2f && abs(now.y - before.y) < 2f, "$at $opened moved from $before to $now")
    }

    private fun RetryApp.waits(at: String) = assertTrue(group().state == "Loading" && group().cards.isEmpty() && retry() == null,
        "$at the group is ${group().state} and Try again ${if (retry() == null) "is not" else "is"} on the page")

    private fun RetryApp.ended(at: String) =
        assertTrue(!shows(SEARCHING) && state.searchRows.none { it.state == "Loading" }, "$at still searching: ${state.searchRows.map { it.id to it.state }}")

    private fun RetryApp.waitAWhile() = repeat(60) { frames(); clock.pass(16.milliseconds) }

    private fun RetryApp.picture(name: String, kind: Interrupted, way: Way) {
        if (kind.name != retried.name || way.name != aTitle.name) return
        frames(30)
        capture("search-left-$name")
    }

    private fun on(left: Left, check: RetryApp.(Interrupted, Way) -> Unit) = RetryApp(left.surface, images, density = 1f).use { app ->
        app.server.streams = left.kind.streams
        app.server.slow = setOf(waiting)
        app.server.search = app.server.groups()
        app.frames(10)
        try { app.check(left.kind, left.way) } catch (problem: Throwable) {
            app.waitAWhile()
            if (!left.surface.television) app.scrollToEnd()
            app.picture("2-later", left.kind, left.way)
            throw problem
        }
    }

    private fun RetryApp.comesBack(kind: Interrupted, way: Way): Offset? {
        kind.start(this)
        until("the waiting group") { state.searchRows.any { it.id == waiting && it.state == "Loading" } && shows("Harbor Lights") }
        waitAWhile()
        reachCard()
        waits("before leaving")
        val before = place("before leaving").takeIf { way.keepsPlace }
        val asked = asks()
        leaveAndReturn(way)
        repeat(20) {
            frames()
            assertTrue(shows("Harbor Lights"), "coming back the results are gone: ${labels().take(40)}")
            waits("coming back")
        }
        waitAWhile()
        picture("1-back", kind, way)
        assertEquals(asked + 1, asks(), "searches sent after coming back")
        waits("while it is read again")
        stays("while it is read again", before)
        return before
    }

    @Test @Each("leftInterrupted") fun anInterruptedSearchIsReadAgain(left: Left) = on(left) { kind, way ->
        var before: Offset? = null
        held { before = comesBack(kind, way) }
        until("the group's titles") { !state.busy && group().cards.isNotEmpty() }
        frames(30)
        ended("after the answer")
        stays("after the answer", before)
        scrollTo("the group on the page") { shows(server.title("series")) }
        picture("2-later", kind, way)
    }

    @Test @Each("leftForATitle") fun anotherFailureEndsAtTryAgain(left: Left) = on(left) { kind, way ->
        held {
            comesBack(kind, way)
            server.failing = { it.startsWith("GET /api/search") }
        }
        until("the failure") { !state.busy && group().state == "Failed" }
        frames(30)
        ended("after another failure")
        place("after another failure")
        server.failing = { false }
        reachTryAgain()
        press()
        until("the group's titles") { !state.busy && group().cards.isNotEmpty() }
        ended("after Try again")
    }

    @Test @Each("leftUnanswered") fun aSearchLeftBeforeAnythingAnsweredIsReadAgain(left: Left) = on(left) { kind, way ->
        server.slow = emptySet()
        held {
            kind.start(this)
            val asked = asks()
            leaveAndReturn(way)
            repeat(20) {
                frames()
                assertTrue(state.busy && !shows("No matching titles"), "coming back the page says ${labels().take(40)}")
            }
            waitAWhile()
            assertEquals(asked + 1, asks(), "searches sent after coming back")
        }
        until("the titles") { !state.busy && shows("Harbor Lights") }
        ended("after the answer")
    }

    @Test fun backToAnOlderSearchShowsItsOwnTitles() = listOf(Surfaces.tv, Surfaces.phone).forEach { surface ->
        RetryApp(surface, images, density = 1f).use { app -> with(app) {
            frames(10)
            controller.navigate(Screen.Search)
            controller.search("harbor")
            until("the first search") { !state.busy && shows(server.title("movie")) }
            controller.navigate(Screen.Calendar)
            clock.settle()
            frames(10)
            server.search = listOf(server.found("addon:7", "series"))
            controller.navigate(Screen.Search)
            controller.search("orbit")
            until("the second search") { !state.busy && shows(server.title("series")) }
            server.search = listOf(server.found("addon:7", "movie"))
            repeat(2) {
                controller.navigateBack()
                clock.settle()
                frames(10)
            }
            waitAWhile()
            assertEquals(Screen.Search to "harbor", state.screen to state.searchTerm, "on $surface")
            assertTrue(shows(server.title("movie")) && !shows(server.title("series")), "on $surface the page shows ${labels().take(40)}")
        } }
    }

    @Test @Each("leftRunning") fun aSearchThatIsStillRunningIsNotSentAgain(left: Left) = on(left) { kind, _ ->
        held {
            kind.start(this)
            until("the waiting group") { shows("Harbor Lights") }
            controller.navigate(Screen.Home)
            frames(20)
            controller.navigate(Screen.Search)
            waitAWhile()
        }
        until("the group's titles") { !state.busy && group().cards.isNotEmpty() }
        assertEquals(1, asks())
    }
}
