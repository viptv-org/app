package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.state.*
import kotlin.test.*

class NativePasskeySignInTest {
    private class Store : RemoteSessionStore {
        var saved: SavedRemoteSession? = null
        override suspend fun read() = saved
        override suspend fun save(session: SavedRemoteSession) { saved = session }
        override suspend fun clear() { saved = null }
    }

    private class Prompt(private val answer: suspend () -> JsonObject) : PasskeyAuthenticator {
        override val available = true
        override suspend fun create(publicKey: JsonObject) = answer()
        override suspend fun get(publicKey: JsonObject, conditional: Boolean) = answer()
    }

    private class Saver(private val state: () -> ApplicationState) : PasswordSaver {
        val saved = mutableListOf<String>()
        override fun accepted(typed: TypedPassword, formOpen: Boolean) {
            saved += "${typed.username}/${typed.password} form=$formOpen screen=${state().screen} code=${state().signInCode != null}"
        }
    }

    private class Server(var finish: Pair<String, HttpStatusCode> = tokens to HttpStatusCode.OK, var login: Pair<String, HttpStatusCode> = tokens to HttpStatusCode.OK) {
        val bodies = EngineRequests<Pair<String, JsonObject>>()
        fun body(path: String) = bodies.last { it.first == path }.second
        fun asked(path: String) = bodies.any { it.first == path }
    }

    private companion object {
        const val ORIGIN = "https://watch.example"
        const val tokens = """{"access_token":"a0","refresh_token":"r0","session_id":"fam"}"""
        const val START = "/api/auth/passkeys/login/start"
        const val FINISH = "/api/auth/passkeys/login/finish"
        val answer = buildJsonObject { put("id", "cred") }
    }

    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val store = Store()

    private fun client(server: Server) = HttpClient(MockEngine { request ->
        val path = request.url.encodedPath
        (request.body as? TextContent)?.let { server.bodies += path to Json.parseToJsonElement(it.text).jsonObject }
        val (body, status) = when (path) {
            START -> """{"challenge_id":"c1","publicKey":{"challenge":"abc"}}""" to HttpStatusCode.OK
            FINISH -> server.finish
            "/api/auth/device/login" -> server.login
            "/api/auth/login/totp" -> tokens to HttpStatusCode.OK
            "/api/auth/device/register" -> """{"access_token":"a0","refresh_token":"r0","session_id":"fam","recovery_codes":["fixture-recovery"],"recovery_code":"fixture-recovery"}""" to HttpStatusCode.OK
            "/api/bootstrap" -> """{"identity":{"profiles":[{"id":"p1","name":"Viewer"}],"profile_id":"p1"},"home":null}""" to HttpStatusCode.OK
            else -> "{}" to HttpStatusCode.NotFound
        }
        respond(body, status, json)
    }) { configureTransport() }

    private fun withController(server: Server, check: suspend (ApplicationController, Saver) -> Unit) = runBlocking {
        lateinit var controller: ApplicationController
        val saver = Saver { controller.state.value }
        controller = ApplicationController(this, store, remoteFactory = { origin, storage ->
            RemoteConnection(origin, storage, client(server), browserMode = false, clientDeviceId = { "phone-install-1" })
        }, passwordSaver = saver)
        try { check(controller, saver) } finally { controller.disconnect() }
    }

    private suspend fun ApplicationController.settled() = apply { job?.join() }.state.value

    @Test fun aPasskeySignsTheDeviceInAndKeepsItsSession() {
        val server = Server()
        withController(server) { controller, saver ->
            controller.connectWithPasskey(ORIGIN, Prompt { answer })
            val pending = controller.state.value
            assertTrue(pending.busy && pending.passkeySignIn, "the button waits in the same frame")
            val signedIn = controller.settled()
            assertNull(signedIn.error)
            assertEquals("p1", signedIn.selectedProfile)
            assertEquals("r0", store.saved?.refreshToken)
            assertEquals(listOf("device", "device"), listOf(START, FINISH).map { server.body(it).getValue("session_kind").jsonPrimitive.content })
            assertEquals(answer, server.body(FINISH)["credential"])
            assertEquals("phone-install-1", server.body(FINISH)["client_device_id"]?.jsonPrimitive?.content)
            assertTrue(saver.saved.isEmpty(), "a passkey sign-in has no password to save")
        }
    }

    @Test fun aClosedSheetLeavesThePageAsItWas() = withController(Server()) { controller, _ ->
        controller.connectWithPasskey(ORIGIN, Prompt { throw PasskeyCancelled() })
        val after = controller.settled()
        assertNull(after.error)
        assertFalse(after.busy)
        assertEquals(Screen.Connect, after.screen)
        assertNull(controller.connection)
    }

    @Test fun everyOtherOutcomeSaysWhatHappened() {
        val cases = listOf(
            PasskeyNotOnDevice() to "There's no passkey for this server on this device.",
            PasskeyProviderMissing() to "Turn on a password manager in Android settings to use passkeys.",
            PasskeyFailed() to passkeySignInFailedMessage,
        )
        for ((failure, message) in cases) {
            val server = Server()
            withController(server) { controller, _ ->
                controller.connectWithPasskey(ORIGIN, Prompt { throw failure })
                assertEquals(message, controller.settled().error)
                assertFalse(server.asked(FINISH))
            }
        }
        val refused = listOf(
            """{"error":"x","error_code":"$passkeyNotFoundCode"}""" to HttpStatusCode.Unauthorized to passkeyUnknownMessage,
            """{"error":"x","error_code":"passkey_verification_failed"}""" to HttpStatusCode.Unauthorized to passkeySignInFailedMessage,
            """{"error":"API route not found"}""" to HttpStatusCode.NotFound to passkeyUnsupportedMessage,
        )
        for ((finish, message) in refused) withController(Server(finish = finish)) { controller, _ ->
            controller.connectWithPasskey(ORIGIN, Prompt { answer })
            val after = controller.settled()
            assertEquals(message, after.error)
            assertFalse(after.busy)
            assertNull(store.saved)
        }
    }

    @Test fun anotherOperationNeverReadsAsAPasskeyWait() = withController(Server()) { controller, _ ->
        controller.connectWithPasskey(ORIGIN, Prompt { throw PasskeyCancelled() })
        controller.settled()
        controller.connect(ORIGIN, "made-up", "a made-up password")
        assertTrue(controller.state.value.busy)
        assertFalse(controller.state.value.passkeySignIn)
        controller.settled()
    }

    @Test fun anAcceptedPasswordIsSavedWhileItsFormIsStillThere() = withController(Server()) { controller, saver ->
        controller.connect(ORIGIN, " made-up ", "a made-up password")
        assertTrue(saver.saved.isEmpty())
        assertEquals("p1", controller.settled().selectedProfile)
        assertEquals(listOf("made-up/a made-up password form=true screen=Connect code=false"), saver.saved)
    }

    @Test fun aRefusedPasswordIsNeverSaved() {
        val refused = """{"error":"Invalid credentials"}""" to HttpStatusCode.Unauthorized
        withController(Server(login = refused)) { controller, saver ->
            controller.connect(ORIGIN, "made-up", "a made-up password")
            assertNotNull(controller.settled().error)
            assertTrue(saver.saved.isEmpty())
        }
    }

    @Test fun withTwoFactorThePasswordIsSavedOnlyAfterTheCode() {
        val challenge = """{"error":"Enter your code","error_code":"totp_required","challenge_token":"ch-1"}""" to HttpStatusCode.Unauthorized
        withController(Server(login = challenge)) { controller, saver ->
            controller.connect(ORIGIN, "made-up", "a made-up password")
            assertNotNull(controller.settled().signInCode)
            assertTrue(saver.saved.isEmpty())
            controller.verifySignInCode("123456")
            controller.settled()
            assertEquals(listOf("made-up/a made-up password form=false screen=Connect code=true"), saver.saved)
        }
        withController(Server(login = challenge)) { controller, saver ->
            controller.connect(ORIGIN, "made-up", "a made-up password")
            controller.settled()
            controller.cancelSignInCode()
            controller.verifySignInCode("123456")
            controller.settled()
            assertTrue(saver.saved.isEmpty())
        }
    }

    @Test fun aNewAccountAndAChangedPasswordAreSaved() = withController(Server()) { controller, saver ->
        controller.registerAccount(ORIGIN, " made-up ", "Made Up", "a made-up password")
        assertEquals(Screen.RecoveryCodes, controller.settled().screen)
        controller.savePassword("ignored without a username")
        controller.mutable.value = controller.state.value.copy(accountIdentity = AccountIdentity("1", "made-up", "Made Up", "owner"))
        controller.savePassword("another made-up password")
        assertEquals(listOf("a made-up password form=true", "another made-up password form=true"),
            saver.saved.map { it.substringAfter('/').substringBefore(" screen") })
    }
}
