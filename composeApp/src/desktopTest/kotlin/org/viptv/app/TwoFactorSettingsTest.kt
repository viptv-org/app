package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.features.settings.*
import kotlin.test.*

class TwoFactorSettingsTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val setupBody = """{"secret_base32":"JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP","otpauth_uri":"otpauth://totp/VIPTV:viewer?secret=JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP&issuer=VIPTV&algorithm=SHA1&digits=6&period=30","expires_in":600}"""

    private class Server {
        var enabled = false
        var steppedUp = false
        var verifyReply: Pair<String, HttpStatusCode>? = null
        var totpStatus = HttpStatusCode.OK
        @Volatile var hold: CompletableDeferred<Unit>? = null
        val requests = EngineRequests<String>()
        val stepUps = EngineRequests<JsonObject>()
    }

    private fun fail(code: String, status: HttpStatusCode) = respondPair("""{"error":"x","error_code":"$code"}""", status)
    private fun respondPair(body: String, status: HttpStatusCode) = body to status

    private fun remote(server: Server) = RemoteConnection("https://watch.example", store, HttpClient(MockEngine { request ->
        val path = request.url.encodedPath
        val text = (request.body as? TextContent)?.text
        server.requests += "${request.method.value} $path"
        server.hold?.await()
        val (body, status) = when ("${request.method.value} $path") {
            "GET /api/auth/totp" -> """{"enabled":${server.enabled}}""" to server.totpStatus
            "POST /api/auth/step-up" -> {
                val sent = Json.parseToJsonElement(requireNotNull(text)).jsonObject
                server.stepUps += sent
                when {
                    sent["password"]?.jsonPrimitive?.content != "right-password" -> fail("password_incorrect", HttpStatusCode.BadRequest)
                    server.enabled && sent["code"] == null -> fail("totp_required", HttpStatusCode.BadRequest)
                    server.enabled && sent["code"]?.jsonPrimitive?.content != "123456" -> fail("totp_incorrect", HttpStatusCode.BadRequest)
                    else -> { server.steppedUp = true; """{"step_up_until":1}""" to HttpStatusCode.OK }
                }
            }
            "POST /api/auth/totp/setup" -> when {
                server.enabled -> fail("totp_already_enabled", HttpStatusCode.Conflict)
                !server.steppedUp -> fail("step_up_required", HttpStatusCode.Forbidden)
                else -> setupBody to HttpStatusCode.OK
            }
            "POST /api/auth/totp/verify" -> server.verifyReply ?: run {
                server.enabled = true; """{"enabled":true,"enabled_at":1}""" to HttpStatusCode.OK
            }
            "DELETE /api/auth/totp" -> if (!server.steppedUp) fail("step_up_required", HttpStatusCode.Forbidden)
                else { server.enabled = false; """{"enabled":false}""" to HttpStatusCode.OK }
            "GET /api/parent/status" -> """{"restricted":false}""" to HttpStatusCode.OK
            else -> "{}" to HttpStatusCode.NotFound
        }
        respond(body, status, json)
    }) { configureTransport() }, browserMode = true)

    private suspend fun until(message: String, condition: () -> Boolean) {
        awaitState(what = message, condition = condition)
    }

    private class Harness(val state: TwoFactorState, val confirmations: AccountConfirmations, val connection: RemoteConnection,
        val notices: MutableList<String>)

    private fun withState(server: Server, block: suspend CoroutineScope.(Harness) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val connection = remote(server)
        val confirmations = AccountConfirmations()
        val notices = EngineRequests<String>()
        try { block(Harness(TwoFactorState(connection, scope, confirmations) { notices += it }, confirmations, connection, notices)) }
        finally { scope.cancel(); connection.close() }
    }

    private val enrolling = Server()

    @Test fun enrollingStepsUpThroughTheSharedConfirmationThenTurnsOn() = withState(enrolling) { h ->
        val state = h.state
        state.load()
        until("the status") { state.enabled == false }
        state.open()
        until("the shared step-up") { h.confirmations.showing is AccountConfirmation.StepUp }
        assertFailsWith<RemoteFailure> { h.connection.stepUp("wrong-password", null) }
        h.connection.stepUp("right-password", null)
        h.confirmations.finish(true)
        until("the setup page") { state.setup != null }
        assertNull(h.confirmations.showing)
        assertEquals("JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP", state.setup?.setup?.secret)
        assertTrue(state.setup!!.setup.uri.startsWith("otpauth://totp/VIPTV:viewer"))
        assertEquals(2, enrolling.requests.count { it == "POST /api/auth/totp/setup" }, "the write is re-sent once after the step-up")

        state.verify("123456")
        until("2FA on") { state.enabled == true }
        assertNull(state.setup)
        assertEquals(listOf(TWO_FACTOR_ON), h.notices)
    }

    @Test fun cancellingTheStepUpLeavesTwoFactorOffWithoutAnError() = withState(Server()) { h ->
        val state = h.state
        state.load(); until("status") { state.enabled == false }
        state.open()
        until("the shared step-up") { h.confirmations.showing is AccountConfirmation.StepUp }
        h.confirmations.finish(false)
        until("idle") { !state.busy }
        assertNull(state.setup)
        assertNull(state.error)
        assertEquals(false, state.enabled)
    }

    @Test fun aWrongSetupCodeKeepsTheQrAndAnExpiredSetupStartsAgain() {
        val server = Server().apply { steppedUp = true }
        withState(server) { h ->
            val state = h.state
            state.load(); until("status") { state.enabled == false }
            state.open(); until("setup") { state.setup != null }

            server.verifyReply = fail("totp_incorrect", HttpStatusCode.BadRequest)
            state.verify("000000")
            until("the wrong-code error") { state.setup?.error != null }
            assertEquals(TWO_FACTOR_SETUP_INCORRECT, state.setup?.error)
            assertEquals(1, state.setup?.attempt)
            assertFalse(state.setup!!.expired)

            server.verifyReply = fail("totp_setup_expired", HttpStatusCode.Gone)
            state.verify("111111")
            until("expiry") { state.setup?.expired == true }
            assertEquals(TWO_FACTOR_SETUP_EXPIRED, state.setup?.error)
            state.verify("222222")
            assertEquals(2, server.requests.count { it == "POST /api/auth/totp/verify" }, "an expired setup sends no more codes")

            server.verifyReply = null
            state.startSetup()
            until("a fresh setup") { state.setup?.expired == false && state.setup?.error == null }
            state.verify("123456")
            until("2FA on") { state.enabled == true }
        }
    }

    @Test fun turningOffConfirmsWithPasswordAndCodeThenDeletes() {
        val server = Server().apply { enabled = true }
        withState(server) { h ->
            val state = h.state
            state.load(); until("status") { state.enabled == true }
            state.open()
            assertTrue(state.confirmingOff)
            state.turnOff()
            assertFalse(state.confirmingOff)
            until("the shared step-up") { h.confirmations.showing is AccountConfirmation.StepUp }
            assertEquals(totpRequiredCode, assertFailsWith<RemoteFailure> { h.connection.stepUp("right-password", null) }.code)
            h.connection.stepUp("right-password", "123456")
            h.confirmations.finish(true)
            until("2FA off") { state.enabled == false }
            assertEquals(listOf(TWO_FACTOR_OFF), h.notices)
            assertEquals(listOf("DELETE /api/auth/totp", "DELETE /api/auth/totp"), server.requests.filter { it.startsWith("DELETE") })
        }
    }

    @Test fun setupOnAnAccountTurnedOnElsewhereShowsItIsAlreadyOn() {
        val server = Server()
        withState(server) { h ->
            val state = h.state
            state.load(); until("status") { state.enabled == false }
            server.enabled = true
            state.startSetup()
            until("already on") { h.notices.isNotEmpty() }
            assertEquals(listOf(TWO_FACTOR_ALREADY_ON), h.notices)
            assertEquals(true, state.enabled)
        }
    }

    @Test fun aServerWithoutTwoFactorHidesTheGroup() {
        val server = Server().apply { totpStatus = HttpStatusCode.NotFound }
        withState(server) { h ->
            val state = h.state
            state.load()
            until("the probe") { !state.available }
            assertNull(state.enabled)
        }
    }

    @Test fun retryingAFailedStatusSaysItIsLoadingAndAsksOnce() {
        val server = Server().apply { totpStatus = HttpStatusCode.InternalServerError }
        withState(server) { h ->
            val state = h.state
            state.load()
            until("the failure") { state.loadFailed && !state.loading }
            val before = server.requests.size
            server.totpStatus = HttpStatusCode.OK
            val answer = CompletableDeferred<Unit>().also { server.hold = it }
            state.load()
            assertTrue(state.loading)
            assertFalse(state.loadFailed)
            state.load()
            answer.complete(Unit)
            until("the status") { state.enabled == false && !state.loading }
            assertEquals(listOf("GET /api/auth/totp"), server.requests.snapshot().drop(before))
        }
    }
}
