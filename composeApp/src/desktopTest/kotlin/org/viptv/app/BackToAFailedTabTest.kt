package org.viptv.app

import org.junit.Rule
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
class BackToAFailedTabTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private class Tab(val screen: Screen, val type: String, val shownBefore: Screen, val typeBefore: String)

    private val tabs = listOf(
        Tab(Screen.Movies, "movie", Screen.Series, "series"),
        Tab(Screen.Series, "series", Screen.Movies, "movie"),
        Tab(Screen.Anime, "anime", Screen.Movies, "movie"),
        Tab(Screen.Discover, "movie", Screen.Series, "series"))

    private fun everyTab(check: RetryApp.(Tab) -> Unit) {
        val problems = listOf(Surfaces.phone, Surfaces.desktop1280, Surfaces.tv, Surfaces.web).flatMap { surface ->
            tabs.mapNotNull { tab ->
                RetryApp(surface, images, density = 1f).use { app ->
                    try {
                        app.controller.navigate(tab.shownBefore)
                        app.until("the ${tab.typeBefore} list") { app.shows(app.server.title(tab.typeBefore)) }
                        app.server.failing = { true }
                        app.controller.navigate(tab.screen)
                        app.failed(tab)
                        app.check(tab)
                        null
                    } catch (problem: Throwable) { "${tab.screen} on $surface: ${problem.message}" }
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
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

    private fun returning(leave: RetryApp.() -> Unit, go: RetryApp.() -> Unit) = everyTab { tab ->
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

    @Test fun back() = returning({ controller.navigate(Screen.Calendar) }) { back() }

    @Test fun systemBack() = returning({ controller.navigate(Screen.Calendar) }) { systemBack() }

    @Test fun forward() = returning({ leaving { controller.navigateBack() } }) { controller.navigateForward() }

    @Test fun theSavedPageNamesItsOwnList() = everyTab { tab ->
        val saved = checkNotNull(state.navigationRecord())
        assertEquals(tab.screen.name, saved.screen)
        assertEquals(tab.type, saved.browse?.type)
    }
}
