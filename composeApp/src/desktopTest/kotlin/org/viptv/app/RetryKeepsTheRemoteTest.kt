package org.viptv.app

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.Rule
import org.viptv.app.connection.AccountIdentity
import org.viptv.app.connection.ProfileManagement
import org.viptv.app.features.home.CHOOSE_SOURCE_LABEL
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.app.state.chooseSource
import org.viptv.app.state.navigate
import org.viptv.app.state.open
import org.viptv.app.state.openParentTitles
import org.viptv.app.state.openSettingsSection
import org.viptv.app.state.search
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@TestTimeout(300)
class RetryKeepsTheRemoteTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private inner class Page(val name: String, val read: String, val lands: String, val elsewhere: String,
        val move: RetryApp.() -> Unit = { moveTo(elsewhere) }, val open: RetryApp.() -> Unit)

    private fun settings(section: String, read: String, lands: String, known: ProfileManagement? = null) = Page(section, read, lands, "Display") {
        controller.mutable.value = state.copy(accountIdentity = AccountIdentity("1", "viewer", "Viewer", "owner"), accountRole = "owner", manageAccount = true,
            parentSettings = known)
        controller.openSettingsSection(section)
    }

    private fun details(type: String) = Page("Details of a $type", "GET /api/meta/", "Play", CHOOSE_SOURCE_LABEL,
        move = { key(Key.DirectionUp); frames(40); key(Key.DirectionRight); frames(10); on(CHOOSE_SOURCE_LABEL, "after moving") }) {
        controller.open(server.card(type, 0))
    }

    private val pages = listOf(
        Page("Search", "GET /api/search?", "Harbor Lights 1", "All") { controller.navigate(Screen.Search); controller.search("harbor") },
        Page("My List", "GET /api/profiles/1/library?", "Harbor Lights 1", "My List") { controller.navigate(Screen.Library) },
        Page("Continue Watching", "GET /api/profiles/1/continue?", "Harbor Lights 1", "My List") { controller.navigate(Screen.ContinueWatching) },
        Page("History", "GET /api/profiles/1/history?", "Harbor Lights 1", "My List") { controller.navigate(Screen.History) },
        details("movie"), details("series"),
        Page("Sources", "POST /api/streams?", "Harbor release", "Source: All sources", move = { key(Key.DirectionUp); frames(10); on("Source: All sources", "after moving") }) {
            controller.chooseSource(server.card("movie", 0))
        },
        settings("Profile", "GET /api/profiles?", "Name"),
        settings("Parental controls", "GET /api/profiles?", "parent PIN"),
        settings("Parental controls", "GET /api/profiles?", "parent PIN", known = parentFixture()),
        Page("Approved and blocked titles", "GET /api/profiles/2/approvals?", "Refresh approved titles", "Display") {
            controller.mutable.value = state.copy(parentSettings = parentFixture(kids = true))
            controller.openSettingsSection("Parental controls")
            until("the parental controls") { !state.busy }
            controller.openParentTitles("2")
        },
        settings("VOD matches", "GET /api/iptv/matches?", "Quiet Orbit"),
        settings("Account", "GET /api/auth/me?", "Devices & sessions"))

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
            page.move(this)
        }
        answered()
        on(page.elsewhere, "after the answer")
    }

    @Test fun anotherFailureLeavesItWhereItWasMoved() = everyPage { page ->
        held {
            press()
            frames(10)
            page.move(this)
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

    @Test fun aButtonThatIsOffCannotTakeItWhileHistoryLoads() = RetryApp(Surfaces.tv, images, density = 1f).use { app ->
        with(app) {
            fail("GET /api/profiles/1/history?") { controller.navigate(Screen.History) }
            reachRetry()
            held {
                press()
                frames(4)
                key(Key.DirectionUp)
                frames(10)
                assertEquals(1, focused().size, "after Up the remote is on nothing")
                val clear = nodes().single { label(it) == "Clear history" }
                assertFalse(clear.config.contains(SemanticsActions.RequestFocus), "Clear history takes the remote while it is off")
            }
        }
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

    @Test fun episodesThatFailedLandOnTheFirstNewOne() = RetryApp(Surfaces.tv, images, density = 1f).use { app -> with(app) {
        frames(10)
        controller.open(server.card("series", 0))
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
    } }
}
