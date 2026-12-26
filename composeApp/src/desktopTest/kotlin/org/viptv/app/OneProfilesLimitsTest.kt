package org.viptv.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import org.junit.Rule
import org.viptv.app.connection.ServerProfile
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.openSettingsSection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestTimeout(300)
class OneProfilesLimitsTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private val pages = listOf(Surfaces.phone, Surfaces.phoneLargeFont, Surfaces.tablet, Surfaces.desktop1280, Surfaces.web, Surfaces.webPhone)
    private val family = parentFixture(leavePin = true).copy(profiles = listOf(ServerProfile("1", "Sam"),
        ServerProfile("2", "Mia", kids = true, max_age = 7), ServerProfile("3", "Leo", kids = true, max_age = 13)))

    private fun household(on: List<TestSurface>, failing: String, check: RetryApp.() -> Unit) {
        val problems = on.mapNotNull { surface ->
            RetryApp(surface, images, density = if (System.getenv("VIPTV_RETRY_RENDERS") == null) 1f else surface.density).use { app ->
                try {
                    app.server.household = family
                    app.server.failing = { it == failing }
                    app.controller.openSettingsSection("Parental controls")
                    app.until("the household") { !app.state.busy && app.shows("Leo") && app.shows("unavailable") }
                    app.frames(20)
                    app.check()
                    null
                } catch (problem: Throwable) { "$surface: ${problem.message}" }
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
    }

    private fun RetryApp.buttons(name: String) = nodes().filter { it.config.contains(SemanticsActions.OnClick) && label(it) == name }
        .map { !it.config.contains(SemanticsProperties.Disabled) }

    private fun RetryApp.places(): List<Pair<String, Offset>> = nodes().map { label(it) to it.positionInRoot }
        .filter { (name) -> name in setOf("Profile restrictions", "Sam", "Mia", "Leo", "Edit restrictions") }

    private fun RetryApp.click(name: String, index: Int = 0) =
        nodes().filter { it.config.contains(SemanticsActions.OnClick) && label(it) == name }[index].config[SemanticsActions.OnClick].action!!.invoke()

    private fun RetryApp.row(start: String) = nodes().first { it.config.contains(SemanticsActions.OnClick) && label(it).startsWith(start) }

    private fun RetryApp.askedSince(before: Int) = server.asked.snapshot().drop(before).filter { "/api/profiles" in it }

    private fun RetryApp.spins() = nodes().any { it.config.contains(SemanticsProperties.ProgressBarRangeInfo) }

    @Test fun theProfileOffersItsOwnTryAgain() = household(pages, LIMITS) {
        capture("limits 1 not read")
        assertTrue(shows("Kids profile · limits unavailable"))
        assertEquals(listOf(true), buttons("Try again"), "one Try again, on the profile that needs it")
        assertEquals(listOf(true, false, true), buttons("Edit restrictions"))
        val places = places()
        val before = server.asked.size
        server.failing = { false }
        held {
            press(times = 2) { clock.settle() }
            frames()
            capture("limits 2 asked")
            assertNull(retry(), "the button takes no press while it asks")
            assertTrue(shows("Kids profile · loading limits…") && shows("Loading…") && spins(), "the first frame says it asks: ${labels()}")
            assertEquals(listOf(true, false, true), buttons("Edit restrictions"), "the other profiles stay usable")
            assertEquals(places, places(), "nothing moves while it asks")
            clock.settle()
            frames(20)
            assertEquals(listOf(LIMITS), askedSince(before))
        }
        until("the limits") { shows("Kids profile · up to age 7") }
        frames(20)
        capture("limits 3 read")
        assertEquals(listOf(true, true, true), buttons("Edit restrictions"))
        assertEquals(emptyList(), buttons("Try again"))
        assertEquals(places, places(), "nothing moves when the limits arrive")
    }

    @Test fun aSecondFailureOffersTryAgainInTheSamePlace() = household(pages, LIMITS) {
        val places = places()
        held { press(); frames() }
        until("Try again") { retry() != null }
        frames(20)
        assertTrue(shows("Kids profile · limits unavailable"))
        assertTrue(!shows("The server did not answer."), "the page has no failure of its own: ${labels()}")
        assertEquals(listOf(true, false, true), buttons("Edit restrictions"))
        assertEquals(places, places())
    }

    @Test fun anUnreadGrownUpProfileSaysSoToo() = household(pages, "GET /api/profiles/1/kids?") {
        assertTrue(shows("Kids restrictions off · limits unavailable"))
        assertEquals(listOf(false, true, true), buttons("Edit restrictions"))
        val places = places()
        server.failing = { false }
        press()
        until("the limits") { buttons("Edit restrictions").all { it } }
        frames(20)
        assertTrue(!shows("unavailable"))
        assertEquals(places, places())
    }

    @Test fun longerLimitsMoveNoOtherProfile() = household(pages, LIMITS) {
        fun others() = places().filterIndexed { index, _ -> index != 4 }
        val places = others()
        server.failing = { false }
        server.limits = { parentKids(it.kids, 7, movie = "PG-13") }
        press()
        until("the limits") { shows("Kids profile · movies PG-13 · other titles up to age 7") }
        frames(20)
        capture("limits 4 longer")
        assertEquals(places, others())
    }

    @Test fun anUnreadLeavePinIsAskedForAloneAndNotGuessed() = household(pages, LEAVE_PIN) {
        capture("leave PIN 1 not read")
        assertTrue(shows("Kids profile · up to age 7") && shows("Leave PIN status unavailable"))
        assertEquals(listOf(true, true, true), buttons("Edit restrictions"), "the limits are known")
        assertEquals(listOf(false), buttons("Change leave PIN"), "the PIN dialog would have to guess whether there is one")
        val places = places()
        val before = server.asked.size
        server.failing = { false }
        held {
            press(times = 2) { clock.settle() }
            frames()
            capture("leave PIN 2 asked")
            assertTrue(shows("Loading leave PIN status…") && spins())
            clock.settle()
            assertEquals(listOf(LEAVE_PIN), askedSince(before))
        }
        until("the status") { buttons("Set leave PIN") == listOf(true, true, true) }
        frames(20)
        assertEquals(places, places())
    }

    @Test fun theAnswerLeavesAnOpenDialogAlone() = household(pages, LIMITS) {
        server.failing = { false }
        held {
            press()
            frames()
            click("Edit restrictions", index = 2)
            until("the dialog") { shows("Restrictions for Leo") }
        }
        until("the limits") { state.parentControls["2"]?.policy != null }
        frames(20)
        assertTrue(shows("Restrictions for Leo"), "the dialog closed: ${labels()}")
    }

    @Test fun onTvTheRowAsksAgainAndKeepsTheRemote() = household(listOf(Surfaces.tv), LIMITS) {
        focus(row("Mia"))
        capture("limits 1 not read")
        assertTrue(focused().single().contains("limits unavailable"))
        val places = tvPlaces()
        val before = server.asked.size
        server.failing = { false }
        held {
            repeat(2) { key(Key.Enter); clock.settle() }
            frames()
            capture("limits 2 asked")
            assertTrue(focused().single().contains("loading limits…") && spins(), "the first frame says it asks: ${focused()}")
            assertEquals(places, tvPlaces(), "no row moves while it asks")
            frames(20)
            assertEquals(listOf(LIMITS), askedSince(before))
        }
        until("the limits") { shows("Kids profile · up to age 7") }
        frames(30)
        capture("limits 3 read")
        assertTrue(focused().single().startsWith("Mia"), "the remote is on ${focused()}")
        assertEquals(places, tvPlaces())
        key(Key.Enter)
        until("the dialog") { shows("Restrictions for Mia") }
    }

    @Test fun onTvAnUnreadLeavePinAsksInsteadOfGuessing() = household(listOf(Surfaces.tv), LEAVE_PIN) {
        focus(row("Change leave PIN"))
        val before = server.asked.size
        server.failing = { false }
        held {
            key(Key.Enter)
            frames()
            assertTrue(focused().single().contains("Loading leave PIN status…") && spins(), "the first frame says it asks: ${focused()}")
            clock.settle()
            frames(20)
            assertEquals(listOf(LEAVE_PIN), askedSince(before))
        }
        until("the status") { focused().single().contains("No leave PIN") }
    }

    private fun RetryApp.tvPlaces() = listOf("Change parent PIN", "Sam", "Mia", "Leo").map { it to row(it).positionInRoot }

    private companion object {
        const val LIMITS = "GET /api/profiles/2/kids?"
        const val LEAVE_PIN = "GET /api/profiles/2/pin?"
    }
}
