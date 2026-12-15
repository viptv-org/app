package org.viptv.app.connection

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import kotlin.test.*

class ClientDeviceIdTest {
    private class MemoryStore(var value: String? = null, val failing: Boolean = false) : InstallationIdStore {
        var writes = 0
        override fun read(): String? = if (failing) error("storage blocked") else value
        override fun write(value: String) { if (failing) error("storage blocked"); writes++; this.value = value }
    }

    private val sessions = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    @Test fun anInstallationKeepsOneIdAcrossReadsAndOnlyWritesItOnce() {
        val store = MemoryStore()
        val first = resolveClientDeviceId(store)
        assertTrue(isClientDeviceId(first), first)
        assertEquals(first, resolveClientDeviceId(store))
        assertEquals(1, store.writes)
    }

    @Test fun aStoredValueTheServerWouldRejectIsReplaced() {
        val store = MemoryStore("short")
        val id = resolveClientDeviceId(store) { "fresh-installation-id" }
        assertEquals("fresh-installation-id", id)
        assertEquals("fresh-installation-id", store.value)
    }

    @Test fun blockedStorageStillYieldsAUsableId() {
        assertEquals("fallback-installation", resolveClientDeviceId(MemoryStore(failing = true)) { "fallback-installation" })
    }

    @Test fun theIdMatchesTheServersGrammar() {
        assertTrue(isClientDeviceId("abcd-1234"))
        assertTrue(isClientDeviceId("a.b:c_d-1"))
        assertFalse(isClientDeviceId("short"))
        assertFalse(isClientDeviceId("has spaces in it"))
        assertFalse(isClientDeviceId("x".repeat(129)))
        assertTrue(isClientDeviceId(newClientDeviceId()))
    }

    @Test fun everySignInRouteSendsTheInstallationAndItsName(): Unit = runBlocking {
        val bodies = mutableMapOf<String, JsonObject>()
        val client = HttpClient(MockEngine { request ->
            (request.body as? io.ktor.http.content.TextContent)?.let { bodies[request.url.encodedPath] = Json.parseToJsonElement(it.text).jsonObject }
            val body = when (request.url.encodedPath) {
                "/api/bootstrap" -> """{"identity":{"profiles":[],"profile_id":null},"home":null}"""
                "/api/auth/register", "/api/auth/recover" -> """{"csrf_token":"c","recovery_code":"AAAA-BBBB"}"""
                else -> """{"csrf_token":"c"}"""
            }
            respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", sessions, client, browserMode = true,
            clientDeviceId = { "install-aaaa-1111" })
        try {
            remote.login("viewer", "fixture-password")
            runCatching { remote.registerAccount("new", "New", "a-long-fixture-password") }
            runCatching { remote.recoverAccount("viewer", "AAAA-BBBB", "a-long-fixture-password") }
            for (path in listOf("/api/auth/login", "/api/auth/register", "/api/auth/recover")) {
                val body = assertNotNull(bodies[path], path)
                assertEquals("install-aaaa-1111", body["client_device_id"]?.jsonPrimitive?.content, path)
                assertEquals(deviceDisplayName(), body["device_name"]?.jsonPrimitive?.content, path)
            }
        } finally { remote.close() }
    }

    @Test fun pairingCarriesTheInstallationToTheTvSession(): Unit = runBlocking {
        var body: JsonObject? = null
        val pairing = RemoteDevicePairing(send = { _, payload ->
            body = payload
            throw RemoteFailure(503, "offline")
        }, adopt = { error("unused") }, clientDeviceId = { "fire-tv-install-1" })
        assertFailsWith<RemoteFailure> { pairing.create() }
        assertEquals("fire-tv-install-1", body?.get("client_device_id")?.jsonPrimitive?.content)
        assertNotNull(body?.get("device_name"))
    }
}
