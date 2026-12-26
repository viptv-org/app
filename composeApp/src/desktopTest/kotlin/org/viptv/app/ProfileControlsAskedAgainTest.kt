package org.viptv.app

import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodedPath
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import org.viptv.app.connection.ParentAccess
import org.viptv.app.connection.ParentProfileControls
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.SettingsPage
import org.viptv.app.state.askForProfileControls
import org.viptv.app.state.changeKidsPolicy
import org.viptv.app.state.refreshAdminServerSettings
import org.viptv.app.state.refreshParentControls
import org.viptv.app.state.showSettingsPage
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestTimeout(120)
class ProfileControlsAskedAgainTest {
    private val clock = ControllerClock()
    private val asked = EngineRequests<String>()
    private val failing = mutableMapOf<String, HttpStatusCode>()
    private val held = mutableMapOf<String, CompletableDeferred<Unit>>()
    private var household = parentFixture(kids = true, leavePin = true)
    private val remote = RemoteConnection("https://watch.example", NoSession, clock.server { request ->
        val ask = "${request.method.value} ${request.url.encodedPath}"
        asked += ask
        held[ask]?.await()
        val (status, body) = failing[ask]?.let { it to """{"error":"The server did not answer."}""" } ?: (HttpStatusCode.OK to when {
            ask == HOUSEHOLD -> Json.encodeToString(household)
            ask.endsWith("/kids") -> Json.encodeToString(parentKids(ask == LIMITS))
            ask.endsWith("/pin") -> """{"availability":"Available","configured":true}"""
            ask == SERVER -> """{"registration_enabled":true}"""
            else -> "{}"
        })
        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
    }, browserMode = false)
    private val controller = ApplicationController(clock.scope, NoSession).also {
        it.connection = remote
        it.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1", accountRole = "owner")
    }
    private val state get() = controller.state.value
    private val child get() = state.parentControls.getValue("2")

    @AfterTest fun close() { clock.close(); remote.close() }

    private fun openWithout(vararg reads: String, status: HttpStatusCode = HttpStatusCode.BadGateway) {
        reads.forEach { failing[it] = status }
        controller.refreshParentControls()
        clock.until("the household") { !state.busy }
        assertNull(state.error)
    }

    private fun hold(ask: String) = CompletableDeferred<Unit>().also { held[ask] = it }

    private fun answer(ask: String) { held.remove(ask)?.complete(Unit); clock.settle() }

    private fun askedSince(before: Int) = asked.snapshot().drop(before)

    @Test fun oneProfileIsAskedForAgainWhileTheOthersKeepTheirs() {
        openWithout(LIMITS)
        val parent = state.parentControls.getValue("1")
        assertEquals(ParentProfileControls(null, true), child)
        failing.clear()
        hold(LIMITS)
        val before = asked.size
        controller.askForProfileControls("2")
        assertEquals(setOf("2"), state.parentControlsAsked, "pending in the same frame")
        assertFalse(state.busy, "the rest of the page stays usable")
        clock.settle()
        controller.askForProfileControls("2")
        clock.settle()
        assertEquals(listOf(LIMITS), askedSince(before), "a second press sends nothing")
        answer(LIMITS)
        assertEquals(ParentProfileControls(parentKids(true), true), child)
        assertEquals(parent, state.parentControls.getValue("1"))
        assertEquals(emptySet(), state.parentControlsAsked)
        assertEquals(0, state.parentSettingsSaved, "nothing that is open closes")
    }

    @Test fun anotherFailureCanBeAskedAgain() {
        openWithout(LIMITS)
        controller.askForProfileControls("2")
        clock.settle()
        assertNull(child.policy)
        assertNull(state.error)
        assertEquals(emptySet(), state.parentControlsAsked)
        failing.clear()
        controller.askForProfileControls("2")
        clock.settle()
        assertEquals(parentKids(true), child.policy)
    }

    @Test fun anUnreadLeavePinIsAskedForAlone() {
        openWithout(LEAVE_PIN)
        assertEquals(ParentProfileControls(parentKids(true), null), child)
        failing.clear()
        val before = asked.size
        controller.askForProfileControls("2")
        clock.settle()
        assertEquals(listOf(LEAVE_PIN), askedSince(before))
        assertEquals(ParentProfileControls(parentKids(true), true), child)
    }

    @Test fun anAnswerAfterThePageClosedStaysInTheBackground() {
        openWithout(LIMITS)
        failing.clear()
        hold(LIMITS)
        controller.askForProfileControls("2")
        clock.settle()
        controller.showSettingsPage(SettingsPage("About"))
        val left = state
        answer(LIMITS)
        assertEquals(left.copy(parentControls = state.parentControls, parentControlsAsked = emptySet()), state)
        assertEquals(parentKids(true), child.policy)
    }

    @Test fun anAnswerForAnotherViewerIsDropped() {
        openWithout(LIMITS)
        failing.clear()
        hold(LIMITS)
        controller.askForProfileControls("2")
        clock.settle()
        val next = ApplicationState(screen = Screen.Home, selectedProfile = "2")
        controller.mutable.value = next
        answer(LIMITS)
        assertEquals(next, state)
    }

    @Test fun aFailedSaveOfAnotherProfileKeepsTheLimitsThatArrivedMeanwhile() {
        openWithout(LIMITS)
        failing.clear()
        val save = "PUT /api/profiles/1/kids"
        failing[save] = HttpStatusCode.BadGateway
        hold(save); hold(LIMITS)
        controller.askForProfileControls("2")
        controller.changeKidsPolicy("1", parentKids(true, 5))
        clock.settle()
        answer(LIMITS)
        answer(save)
        clock.until("the refused save") { !state.busy }
        assertEquals(parentKids(false), state.parentControls.getValue("1").policy, "the refused change is taken back")
        assertEquals(parentKids(true), child.policy)
    }

    @Test fun aReloadThatFailsKeepsTheLimitsThatArrivedMeanwhile() {
        openWithout(LIMITS)
        failing.clear()
        hold(LIMITS)
        controller.askForProfileControls("2")
        clock.settle()
        val first = held.remove(LIMITS)!!
        hold(LIMITS)
        controller.refreshParentControls()
        clock.settle()
        first.complete(Unit)
        clock.settle()
        assertEquals(parentKids(true), child.policy)
        failing[LIMITS] = HttpStatusCode.BadGateway
        answer(LIMITS)
        clock.until("the reload") { !state.busy }
        assertEquals(parentKids(true), child.policy)
    }

    @Test fun aRefusedReadShowsThatTheHouseholdIsLocked() {
        openWithout(LIMITS)
        failing[LIMITS] = HttpStatusCode.Forbidden
        household = household.copy(parent = ParentAccess(pin_configured = true, unlocked = false, restricted = true))
        controller.askForProfileControls("2")
        clock.settle()
        assertEquals(household.parent, state.parentSettings?.parent)
        assertNull(child.policy)
        assertEquals(emptySet(), state.parentControlsAsked)
    }

    @Test fun anEndedSessionAsksToSignIn() {
        openWithout(LIMITS)
        failing[LIMITS] = HttpStatusCode.Unauthorized
        controller.askForProfileControls("2")
        clock.settle()
        assertNull(controller.connection)
        assertEquals("Session expired. Sign in again.", state.error)
    }

    @Test fun whoCanCreateAccountsIsAskedForAgain() {
        failing[SERVER] = HttpStatusCode.BadGateway
        controller.refreshAdminServerSettings()
        clock.settle()
        assertTrue(state.serverRegistrationUnread && !state.serverRegistrationAsked)
        failing.clear()
        hold(SERVER)
        val before = asked.size
        repeat(2) { controller.refreshAdminServerSettings(); clock.settle() }
        assertTrue(state.serverRegistrationAsked)
        assertEquals(listOf(SERVER), askedSince(before))
        answer(SERVER)
        assertEquals(true, state.serverRegistrationEnabled)
        assertFalse(state.serverRegistrationUnread || state.serverRegistrationAsked)
    }

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private companion object {
        const val HOUSEHOLD = "GET /api/profiles"
        const val LIMITS = "GET /api/profiles/2/kids"
        const val LEAVE_PIN = "GET /api/profiles/2/pin"
        const val SERVER = "GET /api/auth/admin/settings"
    }
}
