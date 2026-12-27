package org.viptv.app

import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodedPath
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import org.viptv.app.connection.AccountAccess
import org.viptv.app.connection.LiveHealthStatus
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.PartRead
import org.viptv.app.state.Screen
import org.viptv.app.state.accept
import org.viptv.app.state.askForAccountAccess
import org.viptv.app.state.askForLiveHealth
import org.viptv.app.state.askForProfileConfiguration
import org.viptv.app.state.keepShell
import org.viptv.app.state.loadLiveOrganize
import org.viptv.app.state.managesOwnIntegrations
import org.viptv.app.state.managesProfileIntegrations
import org.viptv.app.state.pollLiveHealth
import org.viptv.app.state.readStart
import org.viptv.app.state.refreshAccountAccess
import org.viptv.app.state.refreshSnapshot
import org.viptv.app.state.startBrowsingConfiguration
import org.viptv.app.state.unreadProfileAccess
import org.viptv.app.state.unreadSourceAccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestTimeout(120)
class UnreadPartReadsTest {
    private val clock = ControllerClock()
    private val asked = EngineRequests<String>()
    private val failing = mutableMapOf<String, HttpStatusCode>()
    private val held = mutableMapOf<String, CompletableDeferred<Unit>>()
    private var health = """{"state":"completed","checked":100,"total":100,"alive":92,"dead":5,"skipped":3}"""
    private var bootCapabilities = ""
    private var bootProfile = "1"
    private val remote = connect()

    private fun connect() = RemoteConnection("https://watch.example", NoSession, clock.server { request ->
        val ask = "${request.method.value} ${request.url.encodedPath}"
        asked += ask
        held[ask]?.await()
        if (ask == "POST /api/v4/boot") return@server respond("{}", HttpStatusCode.NotFound)
        val (status, body) = failing[ask]?.let { it to """{"error":"The server did not answer."}""" } ?: (HttpStatusCode.OK to when (ask) {
            ACCESS -> """{"account":{"id":"1","username":"sam","name":"Sam","role":"owner"},"role":"owner","capabilities":{"manage_account":true,"manage_integrations":true,"manage_own_account":true}}"""
            CONFIGURATION -> """{"configuration":{"scope":{"connection_id":"server","account_id":"1","profile_id":"1","revision":1},"mode":"Server","name":"Sam","browsing_plugin":"stremio","assignments":[]},"connections":[]}"""
            HEALTH -> health
            "GET /api/iptv/live/categories" -> """{"items":[]}"""
            "GET /api/iptv/live/lineups" -> """{"presets":[],"custom_categories":[]}"""
            "GET /api/bootstrap" -> """{"contract_version":3,"identity":{"account_id":"1","role":"owner","profile_id":"$bootProfile","profiles":[{"id":"1","name":"Sam"},{"id":"2","name":"Ada"}]$bootCapabilities}}"""
            else -> "{}"
        })
        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
    }, browserMode = false)

    private val controller = ApplicationController(clock.scope, NoSession).also {
        it.connection = remote
        it.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1", addonsLoaded = true)
    }
    private val state get() = controller.state.value

    @AfterTest fun close() { clock.close(); remote.close() }

    private fun fails(ask: String, status: HttpStatusCode = HttpStatusCode.BadGateway) { failing[ask] = status }

    private fun hold(ask: String) = CompletableDeferred<Unit>().also { held[ask] = it }

    private fun answer(ask: String) { held.remove(ask)?.complete(Unit); clock.settle() }

    private fun askedSince(before: Int) = asked.snapshot().drop(before)

    private fun asksAgainOnce(ask: String, unread: () -> PartRead?, press: () -> Unit) {
        assertEquals(PartRead.Failed, unread())
        failing.clear()
        hold(ask)
        val before = asked.size
        press()
        assertEquals(PartRead.ReadingAgain, unread(), "pending in the same frame")
        assertFalse(state.busy, "the rest of the page stays usable")
        clock.settle()
        press()
        clock.settle()
        assertEquals(listOf(ask), askedSince(before), "a second press sends nothing")
        answer(ask)
        assertNull(unread())
        assertNull(state.error)
    }

    @Test fun whatThisSessionMayChangeIsAskedForAgain() {
        fails(ACCESS)
        controller.refreshAccountAccess()
        assertEquals(PartRead.Reading, state.unreadSourceAccess)
        clock.settle()
        assertFalse(state.managesOwnIntegrations)
        asksAgainOnce(ACCESS, { state.unreadSourceAccess }) { controller.askForAccountAccess() }
        assertTrue(state.managesOwnIntegrations)
    }

    @Test fun whatThisProfileMayChangeIsAskedForAgain() {
        controller.refreshAccountAccess()
        clock.settle()
        fails(CONFIGURATION)
        controller.startBrowsingConfiguration("1")
        clock.settle()
        assertFalse(state.managesProfileIntegrations)
        asksAgainOnce(CONFIGURATION, { state.unreadProfileAccess }) { controller.askForProfileConfiguration() }
        assertTrue(state.managesProfileIntegrations)
    }

    @Test fun streamHealthIsAskedForAgain() {
        fails(HEALTH)
        controller.loadLiveOrganize()
        clock.settle()
        assertTrue(state.liveOrganize.loaded, "the other parts are there")
        assertNull(state.liveOrganize.healthStatus)
        asksAgainOnce(HEALTH, { state.liveOrganize.unreadHealth }) { controller.askForLiveHealth() }
        assertEquals(92, state.liveOrganize.healthStatus?.alive)
    }

    @Test fun aKnownAnswerSurvivesTheNextFailure() {
        controller.refreshAccountAccess()
        controller.startBrowsingConfiguration("1")
        controller.askForLiveHealth()
        clock.settle()
        val known = state
        assertNotNull(known.profileConfiguration)
        assertNotNull(known.liveOrganize.healthStatus)
        listOf(ACCESS, CONFIGURATION, HEALTH).forEach { fails(it) }
        controller.refreshAccountAccess()
        controller.startBrowsingConfiguration("1")
        controller.askForLiveHealth()
        clock.settle()
        assertTrue(state.managesOwnIntegrations && state.managesProfileIntegrations)
        assertEquals(known.accountAccess, state.accountAccess)
        assertEquals(known.profileConfiguration, state.profileConfiguration)
        assertEquals(known.liveOrganize.healthStatus, state.liveOrganize.healthStatus)
        assertNull(state.unreadSourceAccess ?: state.unreadProfileAccess ?: state.liveOrganize.unreadHealth)
    }

    private fun knownHealth() = controller.pollLiveHealth().also { clock.settle() }.let { checkNotNull(state.liveOrganize.healthStatus) }

    @Test fun aRefreshOfAKnownStatusSaysWhatBecameOfIt() {
        val known = knownHealth()
        fails(HEALTH)
        hold(HEALTH)
        val before = asked.size
        controller.askForLiveHealth()
        assertEquals(PartRead.ReadingAgain, state.liveOrganize.refreshedHealth, "pending in the same frame")
        assertEquals(known, state.liveOrganize.healthStatus)
        clock.settle()
        controller.askForLiveHealth()
        controller.pollLiveHealth()
        clock.settle()
        assertEquals(listOf(HEALTH), askedSince(before), "one question at a time")
        answer(HEALTH)
        assertEquals(PartRead.Failed, state.liveOrganize.refreshedHealth)
        assertEquals(known, state.liveOrganize.healthStatus)
        assertNull(state.liveOrganize.unreadHealth)
        assertNull(state.error)
        failing.clear()
        health = """{"state":"completed","checked":100,"total":100,"alive":95,"dead":2,"skipped":3}"""
        controller.askForLiveHealth()
        assertEquals(PartRead.ReadingAgain, state.liveOrganize.refreshedHealth)
        clock.settle()
        assertEquals(PartRead.Reading, state.liveOrganize.refreshedHealth)
        assertEquals(95, state.liveOrganize.healthStatus?.alive)
    }

    @Test fun thePollOfARunningCheckIsQuiet() {
        health = """{"state":"running","checked":40,"total":100,"alive":38,"dead":1,"skipped":1}"""
        val known = knownHealth()
        for (failed in listOf(false, true)) {
            if (failed) fails(HEALTH)
            hold(HEALTH)
            controller.pollLiveHealth()
            clock.settle()
            assertEquals(PartRead.Reading, state.liveOrganize.refreshedHealth, "failing $failed: nobody pressed")
            answer(HEALTH)
            assertEquals(PartRead.Reading, state.liveOrganize.refreshedHealth, "failing $failed: the next poll follows")
            assertEquals(known, state.liveOrganize.healthStatus)
        }
    }

    @Test fun aPollThatFailsLeavesTheAnswerToThePress() {
        knownHealth()
        fails(HEALTH)
        controller.askForLiveHealth()
        clock.settle()
        controller.pollLiveHealth()
        clock.settle()
        assertEquals(PartRead.Failed, state.liveOrganize.refreshedHealth)
        failing.clear()
        controller.pollLiveHealth()
        clock.settle()
        assertEquals(PartRead.Reading, state.liveOrganize.refreshedHealth, "the numbers are fresh again")
    }

    @Test fun aRefreshDuringAPollTakesItsAnswer() {
        for (failed in listOf(false, true)) {
            knownHealth()
            if (failed) fails(HEALTH)
            hold(HEALTH)
            controller.pollLiveHealth()
            clock.settle()
            val before = asked.size
            controller.askForLiveHealth()
            assertEquals(PartRead.ReadingAgain, state.liveOrganize.refreshedHealth)
            answer(HEALTH)
            assertEquals(if (failed) PartRead.Failed else PartRead.Reading, state.liveOrganize.refreshedHealth)
            assertEquals(before, asked.size, "the running question answers the press")
        }
    }

    @Test fun aRefreshEndsWhenANewerStatusArrives() {
        knownHealth()
        hold(HEALTH)
        controller.askForLiveHealth()
        clock.settle()
        val started = LiveHealthStatus("running", total = 40)
        controller.mutable.value = state.copy(liveOrganize = state.liveOrganize.copy(healthStatus = started))
        answer(HEALTH)
        assertEquals(started, state.liveOrganize.healthStatus)
        assertEquals(PartRead.Reading, state.liveOrganize.refreshedHealth)
    }

    @Test fun aHealthAnswerOlderThanTheStatusIsDropped() {
        hold(HEALTH)
        controller.askForLiveHealth()
        clock.settle()
        val started = LiveHealthStatus("running", total = 40)
        controller.mutable.value = state.copy(liveOrganize = state.liveOrganize.copy(healthStatus = started))
        answer(HEALTH)
        assertEquals(started, state.liveOrganize.healthStatus)
    }

    @Test fun aFinishedCheckSaysSo() {
        controller.mutable.value = state.copy(liveOrganize = state.liveOrganize.copy(healthStatus = LiveHealthStatus("running", total = 100)))
        controller.askForLiveHealth()
        clock.settle()
        assertEquals("Stream health check complete.", state.liveOrganize.notice)
    }

    @Test fun anAnswerForAnotherViewerIsDropped() {
        listOf(ACCESS, CONFIGURATION, HEALTH).forEach { hold(it) }
        controller.askForAccountAccess()
        controller.askForProfileConfiguration()
        controller.askForLiveHealth()
        clock.settle()
        val next = ApplicationState(screen = Screen.Home, selectedProfile = "2")
        controller.mutable.value = next
        listOf(ACCESS, CONFIGURATION, HEALTH).forEach(::answer)
        assertEquals(next, state)
    }

    @Test fun anEndedSessionAsksToSignIn() {
        for (ask in listOf(ACCESS, CONFIGURATION, HEALTH)) {
            controller.connection = connect()
            controller.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1")
            fails(ask, HttpStatusCode.Unauthorized)
            when (ask) {
                ACCESS -> controller.askForAccountAccess()
                CONFIGURATION -> controller.askForProfileConfiguration()
                else -> controller.askForLiveHealth()
            }
            clock.settle()
            assertNull(controller.connection, ask)
            assertEquals("Session expired. Sign in again.", state.error, ask)
        }
    }

    @Test fun anotherProfileStartsWithNothingKnown() {
        controller.refreshAccountAccess()
        clock.settle()
        assertTrue(state.managesOwnIntegrations)
        bootProfile = "2"
        clock.act { remote.switchProfile("2") }
        controller.accept(clock.act { remote.bootstrap() }, Screen.Settings)
        clock.settle()
        assertNull(state.accountAccess)
        assertFalse(state.managesOwnIntegrations, "the last profile's rights are not carried over")
        assertNotNull(state.unreadSourceAccess)
    }

    @Test fun aSnapshotWithoutCapabilitiesKeepsWhatWasRead() {
        controller.refreshAccountAccess()
        clock.settle()
        val known = state.accountAccess
        assertEquals(AccountAccess("owner", true, manageIntegrations = true, manageOwnAccount = true), known)
        controller.refreshSnapshot(controller.readStart(), clock.act { remote.bootstrap() })
        assertEquals(known, state.accountAccess)
        assertTrue(state.managesOwnIntegrations)
        val shell = state.keepShell()
        assertEquals(known, shell.accountAccess)
        assertEquals(state.manageIntegrations, shell.manageIntegrations)
    }

    @Test fun aSnapshotThatTakesTheRightsAwayWins() {
        controller.refreshAccountAccess()
        clock.settle()
        bootCapabilities = ""","capabilities":{"manage_account":false,"manage_integrations":false}"""
        controller.refreshSnapshot(controller.readStart(), clock.act { remote.bootstrap() })
        assertFalse(state.managesOwnIntegrations)
        assertNull(state.unreadSourceAccess, "read-only is known here")
    }

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private companion object {
        const val ACCESS = "GET /api/auth/me"
        const val CONFIGURATION = "GET /api/profiles/1/integrations"
        const val HEALTH = "GET /api/iptv/live/health-check"
    }
}
