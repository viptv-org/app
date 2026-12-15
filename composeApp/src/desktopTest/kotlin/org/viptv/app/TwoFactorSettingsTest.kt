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
        val requests = mutableListOf<String>()
        val stepUps = mutableListOf<JsonObject>()
    }

    private fun fail(code: String, status: HttpStatusCode) = respondPair("""{"error":"x","error_code":"$code"}""", status)
    private fun respondPair(body: String, status: HttpStatusCode) = body to status

    private fun remote(server: Server) = RemoteConnection("https://watch.example", store, HttpClient(MockEngine { request ->
        val path = request.url.encodedPath
        val text = (request.body as? TextContent)?.text
        synchronized(server) { server.requests += "${request.method.value} $path" }
        val (body, status) = when ("${request.method.value} $path") {
            "GET /api/auth/totp" -> """{"enabled":${server.enabled}}""" to server.totpStatus
            "POST /api/auth/step-up" -> {
                val sent = Json.parseToJsonElement(requireNotNull(text)).jsonObject
                synchronized(server) { server.stepUps += sent }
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
        withTimeoutOrNull(5_000) { while (!condition()) delay(10) } ?: fail("timed out waiting for $message")
    }

    private fun withState(server: Server, block: suspend CoroutineScope.(TwoFactorState) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val connection = remote(server)
        try { block(TwoFactorState(connection, scope)) }
        finally { scope.cancel(); connection.close() }
    }

    @Test fun enrollingStepsUpThenTurnsOnWithTheAppCode() = withState(Server()) { state ->
        state.load()
        until("the status") { state.enabled == false }
        state.open()
        until("the step-up") { state.dialog == TwoFactorDialog.StepUp }
        assertFalse(state.stepUpNeedsCode, "no code is asked while 2FA is off")

        state.stepUp("wrong-password", null)
        until("the password error") { state.stepUpError != null }
        assertEquals(passwordIncorrectMessage, state.stepUpError)

        state.stepUp("right-password", null)
        until("the setup page") { state.setup != null }
        assertNull(state.dialog)
        assertEquals("JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP", state.setup?.setup?.secret)
        assertTrue(state.setup!!.setup.uri.startsWith("otpauth://totp/VIPTV:viewer"))

        state.verify("123456")
        until("2FA on") { state.enabled == true }
        assertNull(state.setup)
        assertEquals(TWO_FACTOR_ON, state.notice)
    }

    @Test fun aWrongSetupCodeKeepsTheQrAndAnExpiredSetupStartsAgain() {
        val server = Server().apply { steppedUp = true }
        withState(server) { state ->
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

    @Test fun turningOffAsksForPasswordAndCodeThenDeletes() {
        val server = Server().apply { enabled = true }
        withState(server) { state ->
            state.load(); until("status") { state.enabled == true }
            state.open()
            assertEquals(TwoFactorDialog.TurnOff, state.dialog)
            state.turnOff()
            until("the step-up") { state.dialog == TwoFactorDialog.StepUp }
            assertTrue(state.stepUpNeedsCode, "a 2FA account confirms with password and code")

            state.stepUp("right-password", "000000")
            until("the code error") { state.stepUpError != null }
            assertEquals(CODE_INCORRECT, state.stepUpError)

            state.stepUp("right-password", "123456")
            until("2FA off") { state.enabled == false }
            assertEquals(TWO_FACTOR_OFF, state.notice)
            assertEquals(listOf("DELETE /api/auth/totp", "DELETE /api/auth/totp"), server.requests.filter { it.startsWith("DELETE") })
        }
    }

    @Test fun setupOnAnAccountTurnedOnElsewhereShowsItIsAlreadyOn() {
        val server = Server()
        withState(server) { state ->
            state.load(); until("status") { state.enabled == false }
            server.enabled = true
            state.startSetup()
            until("already on") { state.notice != null }
            assertEquals(TWO_FACTOR_ALREADY_ON, state.notice)
            assertEquals(true, state.enabled)
        }
    }

    @Test fun aServerWithoutTwoFactorHidesTheGroup() {
        val server = Server().apply { totpStatus = HttpStatusCode.NotFound }
        withState(server) { state ->
            state.load()
            until("the probe") { !state.available }
            assertNull(state.enabled)
        }
    }
}
