package org.viptv.app

import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.app.state.navigate
import org.viptv.app.state.navigateBack
import org.viptv.app.state.navigateForward
import org.viptv.app.state.navigationRecord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestTimeout(180)
@RunWith(CaseRunner::class)
internal class BackToAFailedTabTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    class Tab(val screen: Screen, val type: String, val shownBefore: Screen, val typeBefore: String)

    class Visit(val tab: Tab, val surface: TestSurface) {
        override fun toString() = "${tab.screen} on $surface"
    }

    private val tabs = listOf(
        Tab(Screen.Movies, "movie", Screen.Series, "series"),
        Tab(Screen.Series, "series", Screen.Movies, "movie"),
        Tab(Screen.Anime, "anime", Screen.Movies, "movie"),
        Tab(Screen.Discover, "movie", Screen.Series, "series"))

    private val visits = listOf(Surfaces.phone, Surfaces.desktop1280, Surfaces.tv, Surfaces.web).flatMap { surface -> tabs.map { Visit(it, surface) } }

    private fun on(visit: Visit, check: RetryApp.(Tab) -> Unit) = RetryApp(visit.surface, images, density = 1f).use { app ->
        val tab = visit.tab
        app.controller.navigate(tab.shownBefore)
        app.until("the ${tab.typeBefore} list") { app.shows(app.server.title(tab.typeBefore)) }
        app.server.failing = { true }
        app.controller.navigate(tab.screen)
        app.failed(tab)
        app.check(tab)
    }

    private fun RetryApp.failed(tab: Tab) {
        until("Try again on ${tab.screen}") { state.screen == tab.screen && retry() != null && !state.busy }
        frames(10)
        assertTrue(!shows(server.title(tab.typeBefore)), "the failed page shows ${tab.shownBefore}")
    }

    private fun RetryApp.leaving(press: () -> Unit) {
        val from = state.screen
        repeat(3) { if (state.screen == from) { press(); frames(2) } }
        assertTrue(state.screen != from, "still on $from")
    }

    private fun RetryApp.returnsTo(tab: Tab, go: RetryApp.() -> Unit) {
        val before = server.asked.size
        leaving { go() }
        repeat(20) {
            assertEquals(tab.screen, state.screen)
            assertTrue(state.browseCards.none { it.identity.kind == tab.typeBefore }, "${tab.screen} has the titles of ${tab.shownBefore}")
            frames()
        }
        until("an answer on ${tab.screen}") { !state.busy && (retry() != null || shows(server.title(tab.type))) }
        assertTrue(!shows(server.title(tab.typeBefore)), "${tab.screen} shows the titles of ${tab.shownBefore}")
        val lists = server.asked.snapshot().drop(before).filter { it.startsWith("GET /api/discover") }
        assertTrue(lists.isNotEmpty() && lists.all { it.contains("type=${tab.type}") }, "asked $lists")
    }

    private fun returning(visit: Visit, leave: RetryApp.() -> Unit, go: RetryApp.() -> Unit) = on(visit) { tab ->
        leave()
        clock.settle()
        frames(10)
        returnsTo(tab, go)
        failed(tab)
        leave()
        clock.settle()
        frames(10)
        server.failing = { false }
        returnsTo(tab, go)
        assertTrue(shows(server.title(tab.type)), "no titles after the server answers: ${labels().take(40)}")
    }

    @Test @Each("visits") fun back(visit: Visit) = returning(visit, { controller.navigate(Screen.Calendar) }) { back() }

    @Test @Each("visits") fun systemBack(visit: Visit) = returning(visit, { controller.navigate(Screen.Calendar) }) { systemBack() }

    @Test @Each("visits") fun forward(visit: Visit) = returning(visit, { leaving { controller.navigateBack() } }) { controller.navigateForward() }

    @Test @Each("visits") fun theSavedPageNamesItsOwnList(visit: Visit) = on(visit) { tab ->
        val saved = checkNotNull(state.navigationRecord())
        assertEquals(tab.screen.name, saved.screen)
        assertEquals(tab.type, saved.browse?.type)
    }
}
