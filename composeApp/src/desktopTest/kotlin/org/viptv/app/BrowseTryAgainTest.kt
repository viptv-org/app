package org.viptv.app

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.app.state.applyBrowse
import org.viptv.app.state.browseFilter
import org.viptv.app.state.navigate
import org.viptv.app.state.navigateBack
import org.viptv.app.state.retryBrowse
import org.viptv.app.state.rowSeeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestTimeout(120)
@RunWith(CaseRunner::class)
class BrowseTryAgainTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private val layouts = listOf(Surfaces.phone, Surfaces.tablet, Surfaces.desktop1280, Surfaces.tv, Surfaces.web, Surfaces.webPhone)
    private val lists: (String) -> Boolean = { it.startsWith("GET /api/discover?") || it.contains("/browse?") }
    private val everything: (String) -> Boolean = { true }

    private fun everywhere(server: () -> RetryServer = { RetryServer() }, v4: Boolean = false, check: RetryApp.() -> Unit) {
        val problems = layouts.mapNotNull { surface ->
            RetryApp(surface, images, server(), v4, density = 1f).use { app ->
                try { app.check(); null } catch (problem: Throwable) { "$surface: ${problem.message}" }
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
    }

    private fun RetryApp.fail(paths: (String) -> Boolean, read: RetryApp.() -> Unit) {
        server.failing = paths
        read()
        until("Try again") { retry() != null && !state.busy }
        frames(10)
        server.failing = { false }
    }

    private fun RetryApp.askedBy(press: () -> Unit): List<String> {
        val before = server.asked.size
        press()
        clock.settle()
        return server.asked.snapshot().drop(before)
    }

    private fun RetryApp.showing(type: String) = until("the $type list") { shows(server.title(type)) }

    @Test fun oneOrTwoPressesReadTheListOnceAndItArrives() = everywhere {
        fail(lists) { controller.navigate(Screen.Movies) }
        val asked = askedBy {
            held {
                press(times = 2) { clock.settle() }
                frames()
                assertNull(retry(), "Try again is still there in the first frame")
                assertTrue(loading(), "no placeholders in the first frame: ${labels()}")
            }
        }
        assertEquals(1, asked.count { it.startsWith("GET /api/discover?") }, "asked $asked")
        showing("movie")
    }

    @Test fun theUnifiedReadIsAskedOnceToo() = everywhere(v4 = true) {
        fail(everything) { controller.navigate(Screen.Movies) }
        val asked = askedBy { held { press(times = 2) { clock.settle() } } }
        assertEquals(1, asked.count { it.contains("/browse?") }, "asked $asked")
        showing("movie")
    }

    @Test fun theNextPageIsAskedForOnceToo() = everywhere(server = { RetryServer().apply { size = 48 } }) {
        fail({ it.contains("skip=24") }) {
            controller.navigate(Screen.Movies)
            showing("movie")
            scrollToEnd()
        }
        reachRetry()
        val asked = askedBy {
            held {
                press(times = 2) { clock.settle() }
                frames()
                assertNull(retry(), "Retry is still there in the first frame")
                assertTrue(loading(), "nothing says it is loading in the first frame: ${labels()}")
            }
        }
        assertEquals(1, asked.count { it.contains("skip=24") }, "asked $asked")
        until("both pages") { state.browseCards.size == 48 }
    }

    @Test fun aTabThatFailedReadsThatTabAgain() = everywhere {
        controller.navigate(Screen.Movies)
        showing("movie")
        fail(everything) { controller.navigate(Screen.Series) }
        val asked = askedBy { press() }
        assertTrue(asked.isNotEmpty() && asked.all { it.contains("type=series") }, "asked $asked")
        showing("series")
    }

    @Test fun aGenreThatFailedReadsThatGenreAgain() = everywhere {
        controller.navigate(Screen.Movies)
        showing("movie")
        fail(everything) { controller.browseFilter("genre", "Comedy") }
        val asked = askedBy { press() }
        assertTrue(asked.isNotEmpty() && asked.all { it.contains("genre=Comedy") }, "asked $asked")
        showing("movie")
        assertEquals("Comedy", state.browseQuery.genre)
    }

    private fun RetryApp.seeAll(addon: Long) {
        val list = checkNotNull(state.rowSeeAll(state.home!!.rows.single { it.provider_id == "addon:$addon" }))
        controller.navigate(list.screen, browse = list.browse)
    }

    @Test fun aListOpenedFromAHomeRowReadsThatListAgain() {
        for (v4 in listOf(false, true)) for (paths in listOf(lists, everything)) everywhere(server = { RetryServer(addons = listOf(7L, 9L)) }, v4 = v4) {
            fail(paths) { seeAll(9L) }
            val asked = askedBy {
                held {
                    press(times = 2) { clock.settle() }
                    frames()
                    assertNull(retry(), "Try again is still there in the first frame")
                }
            }
            val pages = asked.filter(lists)
            assertEquals(1, pages.size, "asked $asked")
            assertTrue(pages.single().contains("addon_id=9") && pages.single().contains("catalog=popular"), "asked $asked")
            showing("movie")
            assertEquals(9L, state.browseQuery.addon_id)
        }
    }

    @Test fun aListLeftWithBackIsNotTheOneReadAgain() = everywhere(server = { RetryServer(addons = listOf(7L, 9L)) }) {
        seeAll(7L)
        showing("movie")
        controller.navigate(Screen.Home)
        seeAll(9L)
        showing("movie")
        controller.navigateBack()
        controller.navigateBack()
        clock.settle()
        assertEquals(7L, state.browseQuery.addon_id)
        val asked = askedBy { controller.retryBrowse() }
        assertTrue(asked.isNotEmpty() && asked.all { it.contains("addon_id=7") }, "asked $asked")
    }

    @Test fun goingBackToTheListTheFailedPageStillNamesReadsIt() = everywhere {
        controller.navigate(Screen.Movies)
        showing("movie")
        val shown = state.browseQuery
        for (undo in listOf<RetryApp.() -> Unit>({ controller.browseFilter("genre", "") }, { controller.applyBrowse(shown) })) {
            fail(everything) { controller.browseFilter("genre", "Comedy") }
            undo()
            showing("movie")
            assertNull(state.browseQuery.genre)
        }
        assertEquals(emptyList(), askedBy { controller.applyBrowse(state.browseQuery) }, "the list on the page was read again")
    }

    @Test fun aServerThatWasNotSetUpIsAskedAgain() = everywhere(server = { RetryServer().apply { discovery = "Unavailable" } }) {
        controller.navigate(Screen.Movies)
        until("Try again") { retry() != null && !state.busy }
        server.discovery = "Available"
        assertTrue(askedBy { press() }.isNotEmpty(), "sent nothing")
        showing("movie")
    }

    private fun onTheRemote(withoutFilters: Boolean = true, check: RetryApp.(paths: (String) -> Boolean, open: RetryApp.() -> Unit) -> Unit) {
        val opened = mapOf<String, RetryApp.() -> Unit>("opened elsewhere" to { controller.navigate(Screen.Movies) }, "opened from its tab" to { controller.navigate(Screen.Live); choose("Movies") })
        val problems = listOfNotNull("with filters" to lists, ("without filters" to everything).takeIf { withoutFilters }).flatMap { (failed, paths) ->
            opened.mapNotNull { (entry, open) ->
                RetryApp(Surfaces.tv, images, density = 1f).use { app ->
                    app.frames(10)
                    try { app.check(paths, open); null } catch (problem: Throwable) { "$failed, $entry: ${problem.message}" }
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
    }

    @Test fun theRemoteWaitsOnThePlaceholdersAndLandsOnTheFirstTitle() = onTheRemote { paths, open ->
        fail(paths, open)
        assertEquals(listOf("Try again"), focused())
        val asked = askedBy {
            held {
                press()
                frames(3)
                assertEquals(listOf("Loading catalog"), focused())
                clock.settle()
                key(Key.Enter)
                clock.settle()
                frames(30)
                assertEquals(listOf("Loading catalog"), focused(), "after a second press")
            }
        }
        assertEquals(asked.distinct(), asked, "a second press asked again")
        showing("movie")
        frames(30)
        landsOnTheHero("after the answer")
    }

    @Test fun theRemoteLandsOnTheFirstTitleOfAFilterThatFailed() = RetryApp(Surfaces.tv, images, density = 1f).use { app ->
        with(app) {
            controller.navigate(Screen.Movies)
            showing("movie")
            frames(20)
            landsOnTheHero("on the opened page")
            key(Key.DirectionDown); frames(20)
            assertEquals(listOf("${server.title("movie")}, Movie"), focused())
            repeat(3) { key(Key.DirectionDown); frames(20) }
            assertEquals(listOf("Harbor Lights 22, Movie"), focused())
            fail(everything) { controller.browseFilter("genre", "Comedy") }
            assertEquals(listOf("Try again"), focused())
            press()
            showing("movie")
            frames(30)
            landsOnTheHero("after the answer")
        }
    }

    @Test fun theRemoteReturnsToTryAgainAfterAnotherFailure() = onTheRemote { paths, open ->
        fail(paths, open)
        server.failing = paths
        press()
        frames(3)
        until("Try again after another failure") { retry() != null && !state.busy }
        frames(20)
        assertEquals(listOf("Try again"), focused())
    }

    private fun RetryApp.on(spot: String, at: String) {
        assertTrue(focused().singleOrNull().orEmpty().startsWith(spot), "$at the remote is on ${focused()}, not on $spot")
        assertEquals(Screen.Movies, state.screen)
    }

    private fun RetryApp.landsOnTheHero(at: String) {
        assertEquals(listOf("Play"), focused(), at)
        val hero = nodes().single { it.config.getOrNull(SemanticsProperties.StateDescription)?.startsWith("1 of ") == true }
        assertEquals(server.title("movie"), label(hero), at)
        assertEquals(Screen.Movies, state.screen)
    }

    private val framesBeforeTheAnswer = 0..3

    @Test @Each("framesBeforeTheAnswer") fun anAnswerThatBeatsThePlaceholdersStillBringsTheRemoteAlong(wait: Int) = onTheRemote { paths, open ->
        fail(paths, open)
        for (fails in listOf(true, false)) {
            server.failing = { fails && paths(it) }
            press()
            frames(wait)
            clock.settle()
            assertTrue(!state.busy, "the answer is not in after $wait frames")
            until("the answer") { (retry() != null) == fails && !loading() }
            frames(30)
            val at = "with an answer after $wait frames"
            if (fails) on("Try again", at) else landsOnTheHero(at)
        }
    }

    private fun RetryApp.leaveThePlaceholders(spot: String, leave: RetryApp.() -> Unit) {
        press()
        frames(10)
        on("Loading catalog", "after the press")
        leave()
        frames(10)
        on(spot, "after leaving the placeholders")
    }

    private fun theAnswerLeavesTheRemoteOn(spot: String, withoutFilters: Boolean, leave: RetryApp.() -> Unit) = onTheRemote(withoutFilters) { paths, open ->
        fail(paths, open)
        held { leaveThePlaceholders(spot, leave) }
        showing("movie")
        frames(30)
        on(spot, "after the answer")
    }

    private fun anotherFailureLeavesTheRemoteOn(spot: String, withoutFilters: Boolean, leave: RetryApp.() -> Unit) = onTheRemote(withoutFilters) { paths, open ->
        fail(paths, open)
        held {
            leaveThePlaceholders(spot, leave)
            server.failing = paths
        }
        until("Try again after another failure") { retry() != null && !state.busy }
        frames(30)
        on(spot, "after another failure")
        repeat(2) { if (focused() != listOf("Try again")) { key(Key.DirectionDown); frames(10) } }
        on("Try again", "after Down")
        server.failing = { false }
        press()
        showing("movie")
        frames(30)
        landsOnTheHero("after the answer")
    }

    @Test fun theAnswerLeavesTheRemoteOnTheTab() = theAnswerLeavesTheRemoteOn("Movies", withoutFilters = true) { back() }

    @Test fun anotherFailureLeavesTheRemoteOnTheTab() = anotherFailureLeavesTheRemoteOn("Movies", withoutFilters = true) { back() }

    @Test fun theAnswerLeavesTheRemoteOnTheCatalogFilter() = theAnswerLeavesTheRemoteOn("Catalog", withoutFilters = false) { key(Key.DirectionUp) }

    @Test fun anotherFailureLeavesTheRemoteOnTheCatalogFilter() = anotherFailureLeavesTheRemoteOn("Catalog", withoutFilters = false) { key(Key.DirectionUp) }

    @Test fun downFromTheCatalogFilterReachesTryAgain() = onTheRemote(withoutFilters = false) { paths, open ->
        fail(paths, open)
        key(Key.DirectionUp)
        frames(10)
        on("Catalog", "after Up")
        key(Key.DirectionDown)
        frames(10)
        on("Try again", "after Down")
    }

    @Test fun aGenreChosenAfterAFailureLeavesTheRemoteOnTheFilters() = onTheRemote(withoutFilters = false) { paths, open ->
        fail(paths, open)
        server.failing = paths
        press()
        clock.settle()
        frames(20)
        on("Try again", "after a failure within the frame")
        server.failing = { false }
        key(Key.DirectionUp)
        frames(10)
        on("Catalog", "after Up")
        controller.browseFilter("genre", "Comedy")
        frames(3)
        showing("movie")
        frames(30)
        on("Catalog", "after the answer")
    }

    @Test fun rendersOfTheErrorThePressAndTheAnswer() {
        if (System.getenv("VIPTV_RETRY_RENDERS") == null) return
        for (surface in Surfaces.selected().filter { it in layouts }) RetryApp(surface, images).use { app ->
            app.fail(lists) { controller.navigate(Screen.Movies) }
            app.frames(40)
            app.capture("1-error")
            app.held {
                app.press()
                app.frames()
                app.capture("2-pressed-first-frame")
                app.clock.settle()
                app.frames(40)
                app.capture("3-pressed-loading")
            }
            app.clock.settle()
            app.frames(90)
            app.capture("4-answer")
        }
    }
}
