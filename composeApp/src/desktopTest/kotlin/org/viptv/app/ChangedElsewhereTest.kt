package org.viptv.app

import androidx.compose.ui.input.key.Key
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.ServerMessages
import org.viptv.app.connection.AccountIdentity
import org.viptv.app.features.settings.skipIntrosRow
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.FailureKind
import org.viptv.app.state.MutationKind
import org.viptv.app.state.MutationTarget
import org.viptv.app.state.SETTINGS_CHANGED
import org.viptv.app.state.addonTarget
import org.viptv.app.state.addonTrackingTarget
import org.viptv.app.state.changeKidsPolicy
import org.viptv.app.state.kidsPolicyTarget
import org.viptv.app.state.openSettingsSection
import org.viptv.app.state.preferenceTarget
import org.viptv.app.state.profileAvatarTarget
import org.viptv.app.state.removeSourceIntegration
import org.viptv.app.state.retryMutation
import org.viptv.app.state.setAddonTrackingConsent
import org.viptv.app.state.setSelectedProfileAvatar
import org.viptv.app.state.toggleAddon
import org.viptv.app.state.updatePreferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestTimeout(300)
@RunWith(CaseRunner::class)
internal class ChangedElsewhereTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    class Shared(val name: String, val target: MutationTarget, val section: String, val writes: String, val reads: String,
        val before: Map<String, String>, val others: String, val chosen: String, val shows: RetryApp.() -> Boolean,
        val unread: String = reads, val choose: RetryApp.() -> Unit) {
        override fun toString() = name
    }

    private fun preferences(intros: Boolean, credits: Boolean, revision: Int) =
        """{"revision":$revision,"preferences":{"skip_intros":$intros,"skip_credits":$credits}}"""

    private fun sources(vararg connected: String) = connected.joinToString(",", """{"revision":2,"connections":[],"schemas":[""", "]}") {
        """{"plugin_id":"$it","name":"Harbor $it","state":"Ready","runtime_enabled":true,"connection_id":"$it"}""" }

    private val shared = listOf(
        Shared("a setting", preferenceTarget(skipIntrosRow), "Playback", "PUT $PREFERENCES", "GET $PREFERENCES",
            mapOf("PUT $PREFERENCES" to preferences(intros = false, credits = false, revision = 3)),
            others = preferences(intros = true, credits = false, revision = 2), chosen = preferences(intros = false, credits = false, revision = 2),
            shows = { state.preferences!!.preferences.let { it.skip_credits == false && it.skip_intros } }) {
            val now = state.preferences!!.preferences
            controller.updatePreferences(now.copy(skip_intros = false), skipIntrosRow)
        },
        Shared("a source to remove", MutationTarget(MutationKind.SourceIntegration, "source0"), "Source integrations", "DELETE $SOURCES/source0", "GET $SOURCES",
            mapOf("GET $SOURCES" to sources("source0"), "DELETE $SOURCES/source0" to "{}"),
            others = sources("source0", "source1"), chosen = sources("source1"),
            shows = { state.sourceIntegrations.schemas.size == 2 }) { controller.removeSourceIntegration("source0") },
        Shared("an add-on to turn off", addonTarget("addon:1"), "Add-ons", "PUT $INTEGRATIONS", "GET $INTEGRATIONS",
            sharingAnswers + ("PUT $INTEGRATIONS" to "{}"),
            others = assigned("Discovery", "Search"), chosen = assigned(),
            shows = { state.addons.single().capabilities.size == 2 && "addon:1" in state.enabledAddonIds },
            unread = "GET $ADDONS") { controller.toggleAddon("addon:1", false) },
        Shared("sharing watch activity", addonTrackingTarget("addon:1"), "Add-ons", "PUT /api/profiles/1/addons/1/tracking-consent", "GET $ADDONS",
            sharingAnswers + ("PUT /api/profiles/1/addons/1/tracking-consent" to sharingConsent(true)),
            others = sharedAddon(on = false, scope = "fp-v2"), chosen = sharedAddon(on = true, scope = "fp-v2"),
            shows = { state.addonTracking["addon:1"]?.let { !it.consented && it.scopeFingerprint == "fp-v2" } == true }) {
            controller.setAddonTrackingConsent("addon:1", consented = true)
        })

    private fun app(surface: TestSurface = Surfaces.phone, check: RetryApp.() -> Unit) = RetryApp(surface, images, density = 1f).use { it.frames(10); it.check() }

    private fun open(write: Shared, check: RetryApp.() -> Unit) = app {
        server.answers += write.before
        controller.mutable.value = state.copy(accountIdentity = AccountIdentity("1", "viewer", "Viewer", "owner"), accountRole = "owner",
            manageAccount = true, manageIntegrations = true)
        controller.openSettingsSection(write.section)
        until(write.section) { !state.busy }
        clock.settle()
        frames(10)
        check()
    }

    private fun RetryApp.sent(write: Shared) = server.asked.snapshot().count { it.startsWith(write.writes) }

    private fun RetryApp.settled(write: Shared) {
        clock.settle()
        until("the answer") { !state.mutations.isPending(write.target) }
        frames(10)
    }

    private fun RetryApp.chooseWhile(write: Shared, now: String) {
        server.answers[write.reads] = now
        server.changedElsewhere = { it.startsWith(write.writes) }
        write.choose(this)
        settled(write)
        server.changedElsewhere = { false }
    }

    @Test @Each("shared") fun theOtherDevicesValueIsShownAndOnlyRetrySendsTheChoiceAgain(write: Shared) = open(write) {
        chooseWhile(write, write.others)
        assertTrue(write.shows(this), "the value of the other device is not on screen")
        assertEquals(1, sent(write), "the choice was sent again without a press")
        val failure = assertNotNull(state.mutations.failed(write.target), "nothing says it was changed elsewhere")
        assertEquals(FailureKind.ChangedElsewhere, failure.kind)
        assertTrue("changed" in failure.reason, failure.reason)
        clock.finish()
        assertEquals(1, sent(write), "the choice was sent again later")
        controller.retryMutation(write.target)
        settled(write)
        assertEquals(2, sent(write))
        assertNull(state.mutations.failed(write.target))
    }

    @Test @Each("shared") fun nothingIsSaidWhenItAlreadyIsWhatTheyChose(write: Shared) = open(write) {
        chooseWhile(write, write.chosen)
        assertNull(state.mutations.failed(write.target))
        assertEquals(1, sent(write))
    }

    @Test @Each("shared") fun aValueThatCannotBeReadIsNoAnswer(write: Shared) {
        for (refused in listOf(false, true)) open(write) {
            if (refused) server.refusing = { it.startsWith(write.unread) } else server.unreachable = { it.startsWith(write.unread) }
            chooseWhile(write, write.others)
            val failure = assertNotNull(state.mutations.failed(write.target))
            assertEquals(FailureKind.NoAnswer, failure.kind, failure.reason)
            assertTrue(failure.reason.contains("try again", ignoreCase = true) && ServerMessages.REQUEST_REFUSED !in failure.reason, failure.reason)
            assertFalse(write.shows(this))
            assertEquals(1, sent(write))
            server.refusing = { false }
            server.unreachable = { false }
            controller.retryMutation(write.target)
            settled(write)
            assertEquals(2, sent(write))
            assertNull(state.mutations.failed(write.target))
        }
    }

    @Test fun aSettingChangedElsewhereKeepsTheRemoteOnItsRow() = app(Surfaces.tv) {
        val write = shared.first()
        server.answers += write.before
        controller.openSettingsSection(write.section)
        until(skipIntrosRow) { !state.busy && control(skipIntrosRow) != null }
        frames(30)
        server.answers[write.reads] = write.others
        server.changedElsewhere = { it.startsWith(write.writes) }
        tap(skipIntrosRow)
        until("the reason") { shows(SETTINGS_CHANGED) }
        frames(30)
        assertTrue(focused().single().startsWith(skipIntrosRow), "the remote is on ${focused()}")
        server.changedElsewhere = { false }
        repeat(2) { focus(checkNotNull(again())) }
        key(Key.Enter)
        until("the saved choice") { state.mutations.entries.isEmpty() }
        frames(30)
        assertTrue(focused().single().startsWith(skipIntrosRow), "after Retry the remote is on ${focused()}")
    }

    @Test fun whatTheAppItselfRefusesHasNoRetry() = app {
        val policy = parentKids(true, 12)
        controller.changeKidsPolicy("1", policy)
        val failure = assertNotNull(state.mutations.failed(preferenceTarget(kidsPolicyTarget("1"))), "the app sent it: ${server.asked.snapshot().takeLast(3)}")
        assertEquals(FailureKind.Refused, failure.kind)
        controller.retryMutation(preferenceTarget(kidsPolicyTarget("1")))
        assertEquals(failure, state.mutations.failed(preferenceTarget(kidsPolicyTarget("1"))))
    }

    @Test fun anAvatarIsShownAtOnceAndItsReasonBelongsToItsProfile() = app {
        server.answers["PATCH /api/profiles/1"] = "{}"
        fun shown() = state.profiles.first { it.id == "1" }.let { it.avatarStyle to it.avatarChoice }
        val before = shown()
        server.unreachable = { it.startsWith("PATCH /api/profiles/1") }
        controller.setSelectedProfileAvatar("adventurer", 3, "")
        assertEquals<Any>("adventurer" to 3, shown(), "the press does not show the avatar")
        clock.settle()
        assertEquals<Any>(before, shown(), "the avatar that was not saved stays")
        assertTrue(state.mutations.canRetry(profileAvatarTarget("1")))
        assertNull(state.mutations.failed(profileAvatarTarget("2")))
        server.unreachable = { false }
        controller.retryMutation(profileAvatarTarget("1"))
        assertEquals<Any>("adventurer" to 3, shown(), "Retry does not show the avatar")
        clock.settle()
        assertNull(state.mutations.failed(profileAvatarTarget("1")))
    }

    private companion object {
        const val INTEGRATIONS = "/api/profiles/1/integrations"

        fun assigned(vararg capabilities: String): String {
            val listed = capabilities.joinToString(",") { "\"$it\"" }
            val assignment = if (capabilities.isEmpty()) "" else """{"connection_id":"addon:1","enabled":[$listed]}"""
            return """{"configuration":{"scope":{"connection_id":"server","account_id":"1","profile_id":"1","revision":1},"mode":"Server","name":"Viewer","browsing_plugin":"stremio","assignments":[$assignment]},""" +
                """"connections":[{"id":"addon:1","plugin_id":"stremio","account_id":"1","name":"Quiet Orbit","enabled":true,"revision":1,"capabilities":[${listed.ifEmpty { "\"Discovery\"" }}]}]}"""
        }

        fun tracking(on: Boolean, scope: String) = """{"tracking":true,"capability":"Tracking","events":["player"],"scope_fingerprint":"$scope","state":"${if (on) "active" else "not_sharing"}",""" +
            """"dispatch":$on,"profile_id":"1","kids":false,"profile_enabled":true,"consented":$on,"native_overlap_opt_in":false,""" +
            """"consent":{"granted":$on,"stored":$on,"needs_reconsent":false,"covers_current_scope":$on,"scope_fingerprint":null,"native_overlap_opt_in":false},""" +
            """"overlap":{"provider":null,"provider_name":null,"linked":false,"opt_in":false,"dispatch_allowed":true}}"""

        fun sharingConsent(on: Boolean) = """{"id":1,"profile_id":1,"state":"${if (on) "active" else "not_sharing"}","tracking":${tracking(on, "fp-v2")}}"""

        fun sharedAddon(on: Boolean, scope: String) =
            """{"items":[{"id":1,"name":"Quiet Orbit","enabled":true,"priority":1,"tracking":${tracking(on, scope)}}],"next_cursor":null}"""

        val sharingAnswers = mapOf(
            "GET $INTEGRATIONS" to assigned("Discovery"),
            "GET $ADDONS" to sharedAddon(on = false, scope = "fp-v1"))
    }
}
