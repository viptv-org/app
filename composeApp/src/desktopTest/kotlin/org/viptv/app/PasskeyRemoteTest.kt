package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.features.entry.passkeyOnlyAppMessage
import org.viptv.app.features.entry.passkeyOnlyTvMessage
import org.viptv.app.features.entry.signInErrorFor
import kotlin.test.*

class PasskeyRemoteTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private class RecordingAuthenticator(val failure: Exception? = null) : PasskeyAuthenticator {
        override val available = true
        val requested = mutableListOf<JsonObject>()
        override suspend fun create(publicKey: JsonObject): JsonObject { requested += publicKey; failure?.let { throw it }; return buildJsonObject { put("id", "cred") } }
        override suspend fun get(publicKey: JsonObject, conditional: Boolean): JsonObject { requested += publicKey; failure?.let { throw it }; return buildJsonObject { put("id", "cred") } }
    }

    private fun remote(browser: Boolean = true, handler: MockRequestHandler) =
        RemoteConnection("https://watch.example", store, HttpClient(MockEngine(handler)) { configureTransport() }, browserMode = browser,
            clientDeviceId = { "browser-install-1" })

    @Test fun passkeySignInSendsTheBrowserAssertionToFinish() = runBlocking {
        val bodies = mutableMapOf<String, JsonObject>()
        val connection = remote { request ->
            val path = request.url.encodedPath
            bodies[path] = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            when (path) {
                "/api/auth/passkeys/login/start" -> respond("""{"challenge_id":"c1","publicKey":{"challenge":"abc","userVerification":"required"}}""", headers = json)
                "/api/auth/passkeys/login/finish" -> respond("""{"csrf_token":"t"}""", headers = json)
                else -> error(path)
            }
        }
        val authenticator = RecordingAuthenticator()
        try { connection.signInWithPasskey(authenticator) } finally { connection.close() }
        assertEquals("abc", authenticator.requested.single()["challenge"]?.jsonPrimitive?.content)
        assertEquals("c1", bodies.getValue("/api/auth/passkeys/login/finish")["challenge_id"]?.jsonPrimitive?.content)
        assertEquals("cred", bodies.getValue("/api/auth/passkeys/login/finish")["credential"]?.jsonObject?.get("id")?.jsonPrimitive?.content)
        assertNotNull(bodies.getValue("/api/auth/passkeys/login/finish")["device_name"])
        assertEquals("browser-install-1", bodies.getValue("/api/auth/passkeys/login/finish")["client_device_id"]?.jsonPrimitive?.content)
    }

    @Test fun unknownPasskeyAndRejectionsReadAsSpecified() = runBlocking {
        for ((code, message) in listOf(passkeyNotFoundCode to passkeyUnknownMessage, "passkey_verification_failed" to passkeySignInFailedMessage)) {
            val connection = remote { request ->
                if (request.url.encodedPath.endsWith("/start")) respond("""{"challenge_id":"c1","publicKey":{"challenge":"abc"}}""", headers = json)
                else respond("""{"error":"x","error_code":"$code"}""", HttpStatusCode.Unauthorized, json)
            }
            val failure = assertFailsWith<RemoteFailure> { connection.signInWithPasskey(RecordingAuthenticator()) }
            connection.close()
            assertEquals(message, failure.message)
        }
    }

    @Test fun cancelledPromptNeverReachesFinish() = runBlocking {
        val paths = EngineRequests<String>()
        val connection = remote { request ->
            paths += request.url.encodedPath
            respond("""{"challenge_id":"c1","publicKey":{"challenge":"abc"}}""", headers = json)
        }
        assertFailsWith<PasskeyCancelled> { connection.signInWithPasskey(RecordingAuthenticator(PasskeyCancelled())) }
        connection.close()
        assertEquals(listOf("/api/auth/passkeys/login/start"), paths)
    }

    @Test fun passwordSignInOnAPasskeyOnlyAccountKeepsTheCode() = runBlocking {
        val connection = remote { respond("""{"error":"This account signs in with a passkey.","error_code":"passkey_only"}""", HttpStatusCode.Forbidden, json) }
        val failure = assertFailsWith<RemoteFailure> { connection.login("ana", "whatever") }
        connection.close()
        assertEquals(passkeyOnlyCode, failure.code)
        assertEquals(passkeyOnlyMessage, failure.message)
    }

    @Test fun passkeyOnlyCopyFollowsThePlatform() {
        assertEquals(passkeyOnlyMessage, signInErrorFor("x", passkeyOnlyCode, television = false, passkeys = true))
        assertEquals(passkeyOnlyAppMessage, signInErrorFor("x", passkeyOnlyCode, television = false, passkeys = false))
        assertEquals(passkeyOnlyTvMessage, signInErrorFor("x", passkeyOnlyCode, television = true, passkeys = false))
        assertNull(signInErrorFor(null, passkeyOnlyCode, television = true, passkeys = false))
        assertEquals("other", signInErrorFor("other", "rate_limited", television = false, passkeys = true))
    }

    @Test fun unsupportedPasskeySignInRoutesReturnTheUnsupportedCopy() = runBlocking {
        val missingStart = remote { respond("""{"error":"API route not found"}""", HttpStatusCode.NotFound, json) }
        val startFailure = assertFailsWith<RemoteFailure> { missingStart.signInWithPasskey(RecordingAuthenticator()) }
        missingStart.close()
        assertEquals(passkeyUnsupportedMessage, startFailure.message)

        val missingFinish = remote { request ->
            if (request.url.encodedPath.endsWith("/start")) respond("""{"challenge_id":"c1","publicKey":{"challenge":"abc"}}""", headers = json)
            else respond("""{"error":"API route not found"}""", HttpStatusCode.NotFound, json)
        }
        val finishFailure = assertFailsWith<RemoteFailure> { missingFinish.signInWithPasskey(RecordingAuthenticator()) }
        missingFinish.close()
        assertEquals(passkeyUnsupportedMessage, finishFailure.message)
    }

    @Test fun securityReadsListAndSummaryAndTreats404AsUnsupported() = runBlocking {
        val connection = remote { request ->
            when (request.url.encodedPath) {
                "/api/auth/passkeys" -> respond("""{"passkeys":[{"id":"a","name":"Old","transports":[],"backed_up":false,"created_at":1,"last_used_at":null},
                    {"id":"b","name":"New","transports":["internal"],"backed_up":true,"created_at":5,"last_used_at":6}],"password_login":false,"max_passkeys":20}""", headers = json)
                "/api/auth/security" -> respond("""{"password_login":false,"passkeys":2,"recovery_code_set":true}""", headers = json)
                else -> error(request.url.encodedPath)
            }
        }
        val security = assertNotNull(RemotePasskeyAccount(connection).security())
        connection.close()
        assertEquals(listOf("b", "a"), security.passkeys.map { it.id })
        assertFalse(security.passwordLogin); assertTrue(security.recoveryCodeSet)
        assertTrue(security.passkeys.first().backed_up)
        val old = remote { respond("""{"error":"Not found"}""", HttpStatusCode.NotFound, json) }
        assertNull(RemotePasskeyAccount(old).security())
        old.close()
        val disabledFlag = remote { request ->
            when (request.url.encodedPath) {
                "/api/auth/passkeys" -> respond("""{"passkeys":[],"password_login_disabled":true}""", headers = json)
                "/api/auth/security" -> respond("""{"password_login_disabled":true,"recovery_code_set":true}""", headers = json)
                else -> error(request.url.encodedPath)
            }
        }
        assertFalse(assertNotNull(RemotePasskeyAccount(disabledFlag).security()).passwordLogin)
        disabledFlag.close()
    }

    @Test fun registerSendsChallengeNameAndCredential() = runBlocking {
        var finish: JsonObject? = null
        val connection = remote { request ->
            when (request.url.encodedPath) {
                "/api/auth/passkeys/register/start" -> respond("""{"challenge_id":"r1","publicKey":{"challenge":"zz"}}""", headers = json)
                else -> {
                    finish = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    respond("""{"passkey":{"id":"n","name":"Chrome on Linux","transports":[],"backed_up":false,"created_at":9,"last_used_at":null}}""", headers = json)
                }
            }
        }
        val created = RemotePasskeyAccount(connection).register(RecordingAuthenticator(), "Chrome on Linux")
        connection.close()
        assertEquals("n", created.id)
        assertEquals("Chrome on Linux", finish!!["name"]?.jsonPrimitive?.content)
        assertEquals("r1", finish!!["challenge_id"]?.jsonPrimitive?.content)
    }
}
