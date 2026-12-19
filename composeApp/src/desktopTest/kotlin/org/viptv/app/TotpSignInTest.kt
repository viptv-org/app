package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.viptv.app.components.AuthCodeInput
import org.viptv.app.components.sanitizeAuthCode
import org.viptv.app.connection.*
import org.viptv.app.state.*
import kotlin.test.*

class TotpSignInTest {
    private class Store : RemoteSessionStore {
        var saved: SavedRemoteSession? = null
        override suspend fun read() = saved
        override suspend fun save(session: SavedRemoteSession) { saved = session }
        override suspend fun clear() { saved = null }
    }

    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val challenge = """{"error":"Enter your code","error_code":"totp_required","challenge_token":"ch-1"}"""
    private val bootstrap = """{"identity":{"profiles":[{"id":"p1","name":"Viewer"}],"profile_id":"p1"},"home":null}"""
    private val tokens = """{"access_token":"a0","refresh_token":"r0","session_id":"fam"}"""

    private class Server(var codeReply: Pair<String, HttpStatusCode>) {
        val codeBodies = EngineRequests<JsonObject>()
        val paths = EngineRequests<String>()
    }

    private fun client(server: Server) = HttpClient(MockEngine { request ->
        val path = request.url.encodedPath
        server.paths += path
        when (path) {
            "/api/auth/login", "/api/auth/device/login" -> respond(challenge, HttpStatusCode.Unauthorized, json)
            "/api/auth/login/totp" -> {
                server.codeBodies += Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                respond(server.codeReply.first, server.codeReply.second, json)
            }
            "/api/bootstrap" -> respond(bootstrap, HttpStatusCode.OK, json)
            else -> respond("{}", HttpStatusCode.NotFound, json)
        }
    }) { configureTransport() }

    private fun failure(code: String, status: HttpStatusCode, extra: String = "") =
        """{"error":"x","error_code":"$code"$extra}""" to status

    @Test fun aCorrectPasswordOnATwoFactorAccountAsksForTheCodeWithoutASession() = runBlocking {
        for (browser in listOf(false, true)) {
            val store = Store()
            val remote = RemoteConnection("https://watch.example", store, client(Server(tokens to HttpStatusCode.OK)), browserMode = browser)
            try {
                val required = assertFailsWith<SignInCodeRequired> { remote.login("member", "password") }
                assertEquals("ch-1", required.challengeToken)
                assertNull(store.saved, "no session before the code is accepted")
            } finally { remote.close() }
        }
    }

    @Test fun theCodeCompletesADeviceSignInWithItsTokens() = runBlocking {
        val store = Store()
        val server = Server(tokens to HttpStatusCode.OK)
        val remote = RemoteConnection("https://watch.example", store, client(server), browserMode = false)
        try {
            val result = remote.completeSignIn("ch-1", "123456")
            assertEquals("p1", result.selected)
            assertEquals("r0", store.saved?.refreshToken)
            assertEquals(buildJsonObject { put("challenge_token", "ch-1"); put("code", "123456") }, server.codeBodies.single())
        } finally { remote.close() }
    }

    private fun controller(scope: CoroutineScope, server: Server) = ApplicationController(scope, Store(), remoteFactory = { origin, storage ->
        RemoteConnection(origin, storage, client(server), browserMode = false)
    })

    private suspend fun ApplicationController.settle() { job?.join() }

    @Test fun signInMovesToTheCodeStepAndCompletesWithTheRightCode() = runBlocking {
        val server = Server(tokens to HttpStatusCode.OK)
        val controller = controller(this, server)
        try {
            controller.connect("https://watch.example", " member ", "password")
            controller.settle()
            assertEquals(SignInCodeState("member"), controller.state.value.signInCode)
            assertNull(controller.state.value.error)
            assertFalse(controller.state.value.busy)
            assertNull(controller.connection, "the challenge holds no connection")

            controller.verifySignInCode("123456")
            controller.settle()
            assertNull(controller.state.value.signInCode)
            assertNull(controller.state.value.error)
            assertNotNull(controller.connection)
            assertEquals("p1", controller.state.value.selectedProfile)
        } finally { controller.disconnect() }
    }

    @Test fun aWrongCodeKeepsTheStepAndClearsTheField() = runBlocking {
        val server = Server(failure("totp_incorrect", HttpStatusCode.Unauthorized, ""","attempts_left":4"""))
        val controller = controller(this, server)
        try {
            controller.connect("https://watch.example", "member", "password")
            controller.settle()
            controller.verifySignInCode("000000")
            controller.settle()
            assertEquals(SignInCodeState("member", CODE_INCORRECT, 1), controller.state.value.signInCode)
            assertNull(controller.state.value.error)
            assertNull(controller.connection)

            server.codeReply = tokens to HttpStatusCode.OK
            controller.verifySignInCode("123456")
            controller.settle()
            assertNull(controller.state.value.signInCode)
            assertEquals(listOf("ch-1", "ch-1"), server.codeBodies.map { it.getValue("challenge_token").jsonPrimitive.content })
        } finally { controller.disconnect() }
    }

    @Test fun anExpiredOrExhaustedChallengeReturnsToThePasswordPanel() = runBlocking {
        val cases = listOf(
            failure("challenge_expired", HttpStatusCode.Gone) to "This sign-in timed out. Enter your password again.",
            failure("totp_attempts_exhausted", HttpStatusCode.Unauthorized) to "Too many incorrect codes. Sign in again.",
        )
        for ((reply, message) in cases) {
            val server = Server(reply)
            val controller = controller(this, server)
            try {
                controller.connect("https://watch.example", "member", "password")
                controller.settle()
                controller.verifySignInCode("000000")
                controller.settle()
                assertNull(controller.state.value.signInCode)
                assertEquals(message, controller.state.value.error)
                controller.verifySignInCode("123456")
                controller.settle()
                assertEquals(1, server.codeBodies.size, "an ended challenge is never sent again")
            } finally { controller.disconnect() }
        }
    }

    @Test fun aRateLimitOrNetworkFailureKeepsTheStep() = runBlocking {
        val cases = listOf(
            failure("rate_limited", HttpStatusCode.TooManyRequests) to CODE_RATE_LIMITED,
            failure("internal", HttpStatusCode.InternalServerError) to "Could not check your code. Try again.",
        )
        for ((reply, message) in cases) {
            val controller = controller(this, Server(reply))
            try {
                controller.connect("https://watch.example", "member", "password")
                controller.settle()
                controller.verifySignInCode("123456")
                controller.settle()
                assertEquals(message, controller.state.value.signInCode?.error)
            } finally { controller.disconnect() }
        }
    }

    @Test fun backToSignInDiscardsTheChallenge() = runBlocking {
        val server = Server(tokens to HttpStatusCode.OK)
        val controller = controller(this, server)
        try {
            controller.connect("https://watch.example", "member", "password")
            controller.settle()
            controller.cancelSignInCode()
            assertNull(controller.state.value.signInCode)
            controller.verifySignInCode("123456")
            controller.settle()
            assertTrue(server.codeBodies.isEmpty())
        } finally { controller.disconnect() }
    }

    @Test fun deviceApprovalPageAsksForTheCodeAndSignsIn() = runBlocking {
        val server = Server(failure("totp_incorrect", HttpStatusCode.Unauthorized))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = DeviceApprovalController(scope) {
            RemoteConnection("https://watch.example", Store(), client(server), browserMode = true)
        }
        try {
            val asked = CompletableDeferred<Unit>()
            controller.signIn("member", "password", onCode = { asked.complete(Unit) }) { fail("expected the code step, got $it") }
            withTimeout(WAIT_TIMEOUT) { asked.await() }
            assertEquals("member", controller.pendingCodeUsername)
            assertNull(controller.username)

            awaitState(what = "the controller to go idle") { !controller.isBusy() }
            val wrong = CompletableDeferred<SignInCodeFailure?>()
            controller.verifyCode("000000") { wrong.complete(it) }
            assertEquals(CODE_INCORRECT, withTimeout(WAIT_TIMEOUT) { wrong.await() }?.message)
            assertEquals("member", controller.pendingCodeUsername)
            assertEquals(1, server.codeBodies.size, "a wrong code is sent once, never retried after a refresh")

            server.codeReply = """{"csrf_token":"c"}""" to HttpStatusCode.OK
            awaitState(what = "the controller to go idle") { !controller.isBusy() }
            val right = CompletableDeferred<SignInCodeFailure?>()
            controller.verifyCode("123456") { right.complete(it) }
            assertNull(withTimeout(WAIT_TIMEOUT) { right.await() })
            assertEquals("member", controller.username)
            assertNull(controller.pendingCodeUsername)
        } finally { controller.reset(); scope.cancel() }
    }

    @Test fun theCodeFieldDropsSpacesAndDashesAndRefusesOtherCharacters() {
        assertEquals("123456", sanitizeAuthCode("123 456"))
        assertEquals("123456", sanitizeAuthCode("123-456"))
        assertEquals("12", sanitizeAuthCode("12"))
        assertNull(sanitizeAuthCode("12a"))
        assertNull(sanitizeAuthCode("1234567"))
    }

    @Test fun sixDigitsSubmitOnceUntilTheFieldChanges() {
        val input = AuthCodeInput()
        val sent = mutableListOf<String>()
        input.change("12345", busy = false) { sent += it }
        assertTrue(sent.isEmpty())
        input.change("123 456", busy = false) { sent += it }
        input.change("123456", busy = false) { sent += it }
        assertEquals(listOf("123456"), sent)
        input.change("12345x", busy = false) { sent += it }
        assertEquals("123456", input.value, "a refused character leaves the field as it was")
        input.clear()
        input.change("654321", busy = true) { sent += it }
        assertEquals(listOf("123456"), sent, "nothing is sent while a request is in flight")
        input.submit(busy = false) { sent += it }
        assertEquals(listOf("123456", "654321"), sent)
    }
}
