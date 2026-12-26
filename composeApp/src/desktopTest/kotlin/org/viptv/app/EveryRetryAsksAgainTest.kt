package org.viptv.app

import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.connection.AccountIdentity
import org.viptv.app.connection.ProfileManagement
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.app.state.chooseSource
import org.viptv.app.state.navigate
import org.viptv.app.state.open
import org.viptv.app.state.openSettingsSection
import org.viptv.app.state.refresh
import org.viptv.app.state.search
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@TestTimeout(300)
@RunWith(CaseRunner::class)
internal class EveryRetryAsksAgainTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private val layouts = listOf(Surfaces.phone, Surfaces.tablet, Surfaces.desktop1280, Surfaces.tv, Surfaces.web, Surfaces.webPhone)

    inner class Page(val name: String, val fails: (String) -> Boolean = { true }, val on: List<TestSurface> = layouts,
        val open: RetryApp.() -> Unit)

    class Visit(val page: Page, val surface: TestSurface) {
        override fun toString() = "${page.name} on $surface"
    }

    private fun settings(section: String, on: List<TestSurface> = layouts, name: String = section, known: ProfileManagement? = null,
        fails: (String) -> Boolean = { true }) = Page("Settings $name", fails, on) {
        controller.mutable.value = state.copy(accountIdentity = AccountIdentity("1", "viewer", "Viewer", "owner"), accountRole = "owner", manageAccount = true,
            parentSettings = known)
        controller.openSettingsSection(section)
    }

    private fun browse(screen: Screen) = Page("$screen", fails = { it.startsWith("GET /api/discover?") }) { controller.navigate(screen) }

    private fun RetryApp.asksAgain(page: Page): List<String> = buildList {
        server.failing = page.fails
        page.open(this@asksAgain)
        try {
            until("Try again") { retry() != null && !state.busy }
            frames(20)
            reachRetry()
            capture("${page.name} 1 error")
            val before = server.asked.size
            held {
                press(times = 2) { clock.settle() }
                frames()
                capture("${page.name} 2 pressed")
                if (retry() != null) add("Try again still takes a press in the first frame")
                if (!loading()) add("nothing says it is loading in the first frame: ${labels().take(40)}")
                clock.pass(400.milliseconds)
                val asked = server.asked.snapshot().drop(before)
                if (asked.isEmpty()) add("sends nothing")
                if (asked != asked.distinct()) add("two presses sent $asked")
                frames(20)
                capture("${page.name} 3 loading")
                if (surface.television && focused().isEmpty()) add("the remote is on nothing while it loads")
            }
            until("Try again after another failure") { retry() != null && !state.busy }
            frames(20)
            if (surface.television && focused().isEmpty()) add("the remote is on nothing after the answer")
        } catch (missing: IllegalStateException) { add("${missing.message}") }
    }

    private val pages = listOf(
        Page("Home") { controller.mutable.value = state.copy(home = null); controller.refresh() },
        Page("Movies filters") { controller.navigate(Screen.Movies) },
        browse(Screen.Movies), browse(Screen.Series), browse(Screen.Anime), browse(Screen.Discover),
        Page("Search") { controller.navigate(Screen.Search); controller.search("harbor") },
        Page("My List") { controller.navigate(Screen.Library) },
        Page("Continue Watching") { controller.navigate(Screen.ContinueWatching) },
        Page("History") { controller.navigate(Screen.History) },
        Page("Calendar") { controller.navigate(Screen.Calendar) },
        Page("Live") { controller.navigate(Screen.Live) },
        Page("Details") { controller.open(server.card("movie", 0)) },
        Page("Sources") { controller.chooseSource(server.card("movie", 0)) },
        settings("Profile"), settings("Playback", on = layouts - Surfaces.tv), settings("Devices", on = layouts - Surfaces.tv),
        settings("Household PIN", on = layouts - Surfaces.tv), settings("Parental controls"),
        settings("Parental controls", name = "Parental controls of a known household", known = parentFixture(kids = true)),
        settings("Parental controls", on = layouts - Surfaces.tv, name = "One profile's limits", fails = { it.startsWith("GET /api/profiles/1/kids?") }),
        settings("Gateways", on = layouts - Surfaces.tv), settings("Playback gateways", on = listOf(Surfaces.tv)),
        settings("Source integrations"),
        settings("VOD matches"), settings("Account", fails = { it.startsWith("GET /api/auth/me?") }),
        settings("Account", on = layouts - Surfaces.tv, name = "Two-factor", fails = { it.startsWith("GET /api/auth/totp?") }),
        settings("Account", on = layouts - Surfaces.tv, name = "Allow new accounts", fails = { it.startsWith("GET /api/auth/admin/settings?") }))

    private val visits = pages.flatMap { page -> page.on.map { Visit(page, it) } }

    @Test @Each("visits") fun tryAgainAsksOnceMoreAndSaysItIsLoading(visit: Visit) {
        val problems = RetryApp(visit.surface, images, density = 1f).use { app -> app.asksAgain(visit.page) }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
    }
}
