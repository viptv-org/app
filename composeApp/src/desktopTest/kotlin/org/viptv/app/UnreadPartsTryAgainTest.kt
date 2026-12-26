package org.viptv.app

import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.LOAD_RETRY
import org.viptv.app.connection.xtreamReadOnly
import org.viptv.app.features.settings.addonManagementUnavailable
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.refreshAccountAccess
import org.viptv.app.state.startBrowsingConfiguration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestTimeout(300)
@RunWith(CaseRunner::class)
internal class UnreadPartsTryAgainTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()
    private val layouts = settingsLayouts

    @Test @Each("layouts") fun streamHealth(surface: TestSurface) {
        val server = SettingsReadsServer().apply { answers += organizer; failing += HEALTH }
        SettingsReadsPage(surface, images, "Source integrations", server).use { page -> with(page) {
            settled()
            activate(if (surface.television) "Manage Live TV categories & lineups" else "Organize live channels")
            until("the organizer") { state.liveOrganize.loaded && !state.busy && button("Health & EPG") != null }
            activate("Health & EPG")
            until("the health card") { shows("Check stream health") }
            frames(20)
            reveal("Check stream health")
            capture("health-1-unread")
            assertFalse(shows("Idle") || shows("Alive"), "$surface: an unread status is shown as an answer: ${labels()}")
            asksAgain(HEALTH, "health", lands = "Check stream health")
            assertTrue(labels().any { "Alive" in it }, "$surface: the answer is not shown: ${labels()}")
        } }
    }

    @Test @Each("layouts") fun whatThisSessionMayChangeInSources(surface: TestSurface) =
        sessionAccess(surface, "Source integrations", "Harbor TV", xtreamReadOnly, "Add Xtream account")

    @Test @Each("layouts") fun whatThisSessionMayChangeInAddons(surface: TestSurface) =
        sessionAccess(surface, "Add-ons", "Quiet Orbit", addonManagementUnavailable, if (surface.compact || surface.television) "Add an add-on" else "Add from a link")

    @Test @Each("layouts") fun whatThisSessionMayChangeInVodMatches(surface: TestSurface) =
        sessionAccess(surface, "VOD matches", "The Glass Harbour", xtreamReadOnly, null)

    @Test @Each("layouts") fun aKnownSessionKeepsItsRightsWhenTheNextReadFails(surface: TestSurface) {
        SettingsReadsPage(surface, images, "Source integrations", addons()).use { page -> with(page) {
            settled()
            until("who is signed in") { state.accountIdentity != null }
            server.failing += ACCOUNT
            val asked = server.count(ACCOUNT)
            controller.refreshAccountAccess()
            until("the failed read") { server.count(ACCOUNT) > asked }
            frames(30)
            capture("access-known-then-failed")
            assertTrue(shows("Add Xtream account"), "$surface: a failed read took the rights away: ${labels()}")
            assertFalse(shows(xtreamReadOnly), "$surface: a failed read is shown as read-only")
            assertNull(tryAgain(), "$surface: nothing is missing")
        } }
    }

    @Test @Each("layouts") fun whatThisProfileMayChange(surface: TestSurface) {
        SettingsReadsPage(surface, images, "Add-ons", addons()).use { page -> with(page) {
            settled()
            until("the switches") { switches() > 0 }
            controller.mutable.value = state.copy(profileConfiguration = null)
            server.failing += CONFIGURATION
            controller.startBrowsingConfiguration("1")
            until("the page without switches") { switches() == 0 }
            frames(30)
            capture("profile-1-unread")
            asksAgain(CONFIGURATION, "profile", lands = "Quiet Orbit")
            assertTrue(switches() > 0, "$surface: the answer brings no switches: ${labels()}")
        } }
    }

    @Test @Each("layouts") fun aSlowReadThatFailsKeepsWhatThisProfileMayChange(surface: TestSurface) {
        SettingsReadsPage(surface, images, "Add-ons", addons()).use { page -> with(page) {
            settled()
            until("the switches") { switches() > 0 }
            val before = switches()
            val asked = server.count(CONFIGURATION)
            server.hold(CONFIGURATION)
            controller.startBrowsingConfiguration("1")
            until("the slow read") { server.count(CONFIGURATION) > asked }
            server.failing += CONFIGURATION
            server.release(CONFIGURATION)
            frames(30)
            capture("profile-known-then-failed")
            assertEquals(before, switches(), "$surface: a failed read took the switches away")
            assertNull(tryAgain(), "$surface: nothing is missing")
        } }
    }

    @Test fun theRemoteReachesTryAgainFromTheListAndMayLeaveIt() {
        val server = SettingsReadsServer().apply { failing += ACCOUNT }
        SettingsReadsPage(Surfaces.tv, images, "Source integrations", server).use { page -> with(page) {
            nothingKnown()
            settled()
            toSidebar("Source integrations")
            move(Key.DirectionRight, FocusDirection.Right)
            assertTrue(focused().single().contains("Harbor TV"), "Right goes to ${focused()}")
            move(Key.DirectionUp, FocusDirection.Up)
            assertTrue(focused().single().contains(LOAD_RETRY), "Up goes to ${focused()}")
            move(Key.DirectionDown, FocusDirection.Down)
            assertTrue(focused().single().contains("Harbor TV"), "Down goes to ${focused()}")
            move(Key.DirectionUp, FocusDirection.Up)
            server.failing -= ACCOUNT
            server.hold(ACCOUNT)
            key(Key.Enter)
            frames(20)
            toSidebar("About")
            server.release(ACCOUNT)
            until("the answer") { shows("Add Xtream account") }
            frames(30)
            assertEquals(listOf("About"), focused(), "the answer took the remote from the row it was moved to")
        } }
    }

    @Test fun anotherFailureLeavesTheRemoteOnTryAgain() {
        val server = SettingsReadsServer().apply { failing += ACCOUNT }
        SettingsReadsPage(Surfaces.tv, images, "Source integrations", server).use { page -> with(page) {
            nothingKnown()
            settled()
            focusTryAgain()
            repeat(2) {
                val asked = server.count(ACCOUNT)
                key(Key.Enter)
                until("the next failure") { server.count(ACCOUNT) == asked + 1 && tryAgain() != null }
                frames(20)
                assertTrue(focused().single().contains(LOAD_RETRY), "the remote is on ${focused()}")
            }
        } }
    }

    private fun sessionAccess(surface: TestSurface, section: String, first: String, readOnlyNote: String, offered: String?) {
        SettingsReadsPage(surface, images, section, addons().apply { failing += ACCOUNT }).use { page -> with(page) {
            nothingKnown()
            settled()
            until(first) { shows(first) }
            frames(20)
            capture("access-$slug-1-unread")
            assertFalse(shows(readOnlyNote), "$surface: an unread answer is shown as read-only")
            offered?.let { assertFalse(shows(it), "$surface: an unread answer offers $it") }
            asksAgain(ACCOUNT, "access-$slug", lands = first)
            offered?.let { assertTrue(shows(it), "$surface: the answer does not bring $it: ${labels()}") }
        } }
    }

    private fun SettingsReadsPage.asksAgain(path: String, name: String, lands: String) {
        assertNotNull(tryAgain(), "$surface: no $LOAD_RETRY in ${labels()}")
        server.failing -= path
        server.hold(path)
        val before = server.asked.size
        if (surface.television) {
            focusTryAgain()
            key(Key.Enter)
            frames(1)
            assertTrue(focused().single().contains(ASKING), "$surface: the frame of the press shows ${focused()}")
            key(Key.Enter)
        } else {
            tryAgain()!!.config[SemanticsActions.OnClick].action!!.invoke()
            frames(1)
            assertTrue(shows(ASKING), "$surface: the frame of the press shows ${labels()}")
        }
        until("the request") { server.asked.size > before }
        frames(20)
        capture("$name-2-asking")
        assertNull(tryAgain(), "$surface: $LOAD_RETRY can be pressed while it asks")
        assertEquals(listOf("GET $path"), server.asked.snapshot().drop(before), "$surface: only this part is asked for, once")
        if (surface.television) assertTrue(focused().single().contains(ASKING), "$surface: the remote waits on ${focused()}")
        server.release(path)
        until("the answer") { labels().none { ASKING in it } }
        frames(30)
        capture("$name-3-answered")
        assertNull(tryAgain(), "$surface: $LOAD_RETRY stays after the answer")
        if (surface.television) assertTrue(focused().singleOrNull().orEmpty().contains(lands), "$surface: the remote lands on ${focused()}")
    }

    private fun SettingsReadsPage.reveal(text: String) {
        val node = nodes().last { text in label(it) }
        val below = node.positionInRoot.y + node.size.height - surface.height * 0.8f
        if (below <= 0f) return
        nodes().filter { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) && it.config.contains(SemanticsActions.ScrollBy) }
            .maxBy { it.size.width * it.size.height }.config[SemanticsActions.ScrollBy].action!!.invoke(0f, below)
        frames(40)
    }

    private fun SettingsReadsPage.nothingKnown() {
        controller.mutable.value = state.copy(accountRole = "member", manageAccount = false, manageIntegrations = false)
    }

    private fun SettingsReadsPage.tryAgain(): SemanticsNode? = button { LOAD_RETRY in it }

    private fun SettingsReadsPage.focusTryAgain() = activateFocus(LOAD_RETRY)

    private fun SettingsReadsPage.activate(text: String) {
        until("$text to press") { button { text in it } != null }
        if (surface.television) { activateFocus(text); key(Key.Enter) }
        else button { text in it }!!.config[SemanticsActions.OnClick].action!!.invoke()
        frames(4)
    }

    private fun SettingsReadsPage.activateFocus(text: String) {
        button { text in it }!!.config[SemanticsActions.RequestFocus].action!!.invoke()
        until("the remote on $text") { focused().any { text in it } }
    }

    private fun SettingsReadsPage.switches() = nodes().count { it.config.contains(SemanticsProperties.ToggleableState) }

    private fun addons() = SettingsReadsServer().apply { addonCapabilities = listOf("Discovery", "Sources") }

    private companion object {
        const val ASKING = "Loading…"
        const val HEALTH = "/api/iptv/live/health-check"
        const val CONFIGURATION = "/api/profiles/1/integrations"
        val organizer = mapOf(
            "/api/iptv/live/settings" to """{"mode":"raw","active_lineup_id":null,"combine_sources":true,"auto_epg_heal":false}""",
            "/api/iptv/live/categories" to """{"items":[{"source_id":"xtream:1","source_name":"Harbor TV","category_id":"c1","name":"News","custom_name":null,"channel_count":12,"is_adult":false,"hidden":false,"sort_order":1}]}""",
            "/api/iptv/live/lineups" to """{"presets":[],"custom_categories":[]}""",
            HEALTH to """{"state":"completed","checked":100,"total":100,"alive":92,"dead":5,"skipped":3}""",
        )
    }
}
