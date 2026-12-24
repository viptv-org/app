package org.viptv.app

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.Rule
import org.viptv.app.connection.AccountIdentity
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.app.state.navigate
import org.viptv.app.state.open
import org.viptv.app.state.openSettingsSection
import org.viptv.app.state.search
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestTimeout(300)
class RetryKeepsTheRemoteTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private class Page(val name: String, val read: String, val lands: String, val elsewhere: String, val open: RetryApp.() -> Unit)

    private fun settings(section: String, read: String, lands: String) = Page(section, read, lands, "Display") {
        controller.mutable.value = state.copy(accountIdentity = AccountIdentity("1", "viewer", "Viewer", "owner"), accountRole = "owner", manageAccount = true)
        controller.openSettingsSection(section)
    }

    private val pages = listOf(
        Page("Search", "GET /api/search?", "Harbor Lights 1", "All") { controller.navigate(Screen.Search); controller.search("harbor") },
        Page("My List", "GET /api/profiles/1/library?", "Harbor Lights 1", "My List") { controller.navigate(Screen.Library) },
        Page("Continue Watching", "GET /api/profiles/1/continue?", "Harbor Lights 1", "My List") { controller.navigate(Screen.ContinueWatching) },
        Page("History", "GET /api/profiles/1/history?", "Harbor Lights 1", "Clear history") { controller.navigate(Screen.History) },
        settings("Profile", "GET /api/profiles/1/kids?", "Name"),
        settings("Parental controls", "GET /api/profiles?", "parent PIN"),
        settings("VOD matches", "GET /api/iptv/matches?", "Quiet Orbit"))

    private fun everyPage(check: RetryApp.(Page) -> Unit) {
        val problems = pages.mapNotNull { page ->
            RetryApp(Surfaces.tv, images, density = 1f).use { app ->
                try {
                    app.frames(10)
                    app.fail(page.read, page.open)
                    app.reachRetry()
                    app.check(page)
                    null
                } catch (problem: Throwable) { "${page.name}: ${problem.message}" }
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
    }

    private fun RetryApp.fail(read: String, open: RetryApp.() -> Unit) {
        server.failing = { it.startsWith(read) }
        open()
        failed()
        server.failing = { false }
    }

    private fun RetryApp.failed() {
        until("Try again") { retry() != null && !state.busy }
        frames(30)
    }

    private fun RetryApp.on(spot: String, at: String) =
        assertTrue(focused().singleOrNull().orEmpty().contains(spot), "$at the remote is on ${focused()}, not on $spot")

    private fun RetryApp.waits(at: String) =
        assertTrue(focused().size == 1 && loading() && retry() == null && focused().single().let { it.startsWith("Loading") || it.startsWith("Searching") },
            "$at the remote is on ${focused()}")

    private fun RetryApp.answered() {
        until("the answer") { !state.busy && retry() == null && !loading() }
        frames(30)
    }

    private fun RetryApp.moveTo(spot: String) {
        focus(nodes().first { label(it) == spot && it.config.contains(SemanticsActions.RequestFocus) })
        on(spot, "after moving")
    }

    @Test fun itWaitsOnThePageAndLandsOnTheFirstItem() = everyPage { page ->
        val before = server.asked.size
        held {
            press()
            frames(4)
            waits("after the press")
            clock.settle()
            key(Key.Enter)
            clock.settle()
            frames(30)
            waits("after a second press")
        }
        val asked = server.asked.snapshot().drop(before)
        assertEquals(asked.distinct(), asked, "a second press asked again")
        answered()
        on(page.lands, "after the answer")
    }

    @Test fun anotherFailureBringsItBackToTryAgain() = everyPage { page ->
        server.failing = { it.startsWith(page.read) }
        held { press(); frames(4) }
        failed()
        assertEquals(listOf(label(checkNotNull(retry()))), focused())
    }

    @Test fun anAnswerThatBeatsThePlaceholderStillBringsItAlong() {
        for (wait in 0..3) everyPage { page ->
            for (fails in listOf(true, false)) {
                server.failing = { fails && it.startsWith(page.read) }
                press()
                frames(wait)
                clock.settle()
                assertTrue(page.name == "Search" || !state.busy, "the answer is not in after $wait frames")
                if (fails) failed() else answered()
                on(if (fails) label(checkNotNull(retry())) else page.lands, "with an answer after $wait frames")
            }
        }
    }

    @Test fun theAnswerLeavesItWhereItWasMoved() = everyPage { page ->
        held {
            press()
            frames(10)
            moveTo(page.elsewhere)
        }
        answered()
        on(page.elsewhere, "after the answer")
    }

    @Test fun anotherFailureLeavesItWhereItWasMoved() = everyPage { page ->
        held {
            press()
            frames(10)
            moveTo(page.elsewhere)
            server.failing = { it.startsWith(page.read) }
        }
        failed()
        on(page.elsewhere, "after another failure")
        server.failing = { false }
        reachRetry()
        press()
        frames(4)
        answered()
        on(page.lands, "after the answer")
    }

    @Test fun aSearchGroupThatFailedIsWhereItLands() = RetryApp(Surfaces.tv, images, density = 1f).use { app ->
        with(app) {
            val answered = listOf(server.found("addon:7", "movie"), server.found("addon:9", "series"))
            server.search = listOf(answered[0], answered[1].copy(cards = emptyList(), state = "Failed", message = "No answer"))
            controller.navigate(Screen.Search)
            controller.search("harbor")
            failed()
            reachRetry()
            server.search = answered
            held {
                press()
                frames(4)
                waits("after the press")
            }
            answered()
            on("Quiet Orbit 1", "after the answer")
        }
    }

    private fun details(type: String, check: RetryApp.() -> Unit) = RetryApp(Surfaces.tv, images, density = 1f).use { app ->
        app.frames(10)
        app.controller.open(app.server.card(type, 0))
        app.check()
    }

    @Test fun aTitleThatFailedKeepsItOnPlay() {
        for (type in listOf("movie", "series")) details(type) {
            server.failing = { it.startsWith("GET /api/meta/") }
            failed()
            for (fails in listOf(true, false)) {
                reachRetry()
                server.failing = { fails && it.startsWith("GET /api/meta/") }
                held {
                    press()
                    frames(30)
                    on("Play", "$type: while it loads")
                }
                until("the answer") { !state.busy && (retry() != null) == fails }
                frames(30)
                on("Play", "$type: after the answer")
            }
        }
    }

    @Test fun episodesThatFailedLandOnTheFirstNewOne() = details("series") {
        server.failing = { it.contains("offset=${RetryServer.EPISODES}") }
        until("the episodes") { shows("Episode 1") && !state.busy }
        frames(30)
        repeat(3) { if (focused().none { it.contains("Episode") }) { key(Key.DirectionDown); frames(20) } }
        repeat(RetryServer.EPISODES) { key(Key.DirectionRight); frames(20); clock.settle() }
        until("Retry after the last episode") { retry() != null }
        reachRetry()
        server.failing = { false }
        held {
            press()
            frames(20)
            waits("after the press")
        }
        until("the next episodes") { retry() == null && !loading() }
        frames(40)
        on("Episode ${RetryServer.EPISODES + 1}", "after the answer")
    }
}
