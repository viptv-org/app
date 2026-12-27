package org.viptv.app.connection

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.viptv.app.EngineRequests
import platform.Foundation.NSUserDefaults
import kotlin.test.*

class IosDeviceSessionTest {
    private class FakeVault(var failWrites: Boolean = false) : SessionVault {
        var raw: String? = null
        override fun read(): String? = raw
        override fun write(raw: String) {
            if (failWrites) error("keychain write failed")
            this.raw = raw
        }
        override fun clear() { raw = null }
    }

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private fun client(calls: EngineRequests<String>, refresh: IntArray) = HttpClient(MockEngine { request ->
        calls += "${request.method.value} ${request.url.encodedPath}"
        when (request.url.encodedPath) {
            "/api/auth/device/login" -> respond(
                """{"access_token":"access-1","refresh_token":"refresh-1","session_id":"session-1"}""",
                HttpStatusCode.OK, json)
            "/api/auth/device/refresh" -> {
                refresh[0]++
                respond(
                    """{"access_token":"access-${refresh[0]}","refresh_token":"refresh-${refresh[0] + 1}","session_id":"session-1"}""",
                    HttpStatusCode.OK, json)
            }
            "/api/bootstrap" -> respond("""{"identity":{"profiles":[],"profile_id":null},"home":null}""", HttpStatusCode.OK, json)
            "/api/auth/logout" -> respond("{}", HttpStatusCode.OK, json)
            else -> error("unexpected ${request.method.value} ${request.url.encodedPath}")
        }
    })

    @Test fun theProductionStoreKeepsTheSessionInTheKeychainVault() {
        val store = remoteSessionStore()
        assertTrue(store is IOSRemoteSessionStore, "the iOS store is the Keychain-backed implementation")
        assertSame(KeychainSessionVault, (store as IOSRemoteSessionStore).vault)
    }

    @Test fun deviceTokenIsKeptOutOfPreferencesAndRelaunchStaysSignedInUntilSignOut() = runTest {
        withContext(Dispatchers.Default) {
            val vault = FakeVault()
            val store = IOSRemoteSessionStore(vault)
            val calls = EngineRequests<String>()
            val refresh = intArrayOf(0)
            val first = RemoteConnection("https://watch.example", store, client(calls, refresh), browserMode = false)
            try {
                first.login("viewer", "secret")
                assertNull(NSUserDefaults.standardUserDefaults.stringForKey("viptv.remote.session"),
                    "the device session must not be written to plain preferences")
                assertNotNull(vault.raw)
                assertEquals(SavedRemoteSession("https://watch.example", "refresh-1", "session-1"), store.read())

                val relaunch = RemoteConnection("https://watch.example", store, client(calls, refresh), browserMode = false)
                try {
                    relaunch.restoreFromStore()
                    assertTrue("/api/auth/device/refresh" in calls.map { it.substringAfter(' ') })
                    assertEquals("refresh-2", store.read()?.refreshToken)

                    relaunch.signOut()
                    assertNull(vault.raw, "sign out removes the Keychain session")
                    assertTrue("/api/auth/logout" in calls.map { it.substringAfter(' ') })
                } finally { relaunch.close() }
            } finally {
                first.close()
                store.clear()
            }
        }
    }

    @Test fun legacyDefaultsSessionMigratesIntoTheKeychain() = runTest {
        val vault = FakeVault()
        val store = IOSRemoteSessionStore(vault)
        store.clear()
        NSUserDefaults.standardUserDefaults.setObject("https://legacy.example\nlegacy-refresh", "viptv.remote.session")
        try {
            assertEquals(SavedRemoteSession("https://legacy.example", "legacy-refresh"), store.read())
            assertNull(NSUserDefaults.standardUserDefaults.stringForKey("viptv.remote.session"))
            assertNotNull(vault.raw)
        } finally {
            store.clear()
        }
    }

    @Test fun legacyDefaultsSessionStaysReadableWhenTheKeychainWriteFails() = runTest {
        val vault = FakeVault(failWrites = true)
        val store = IOSRemoteSessionStore(vault)
        store.clear()
        NSUserDefaults.standardUserDefaults.setObject("https://legacy.example\nlegacy-refresh", "viptv.remote.session")
        try {
            assertEquals(SavedRemoteSession("https://legacy.example", "legacy-refresh"), store.read())
            assertNull(vault.raw)
            assertEquals("https://legacy.example\nlegacy-refresh",
                NSUserDefaults.standardUserDefaults.stringForKey("viptv.remote.session"))
        } finally {
            store.clear()
            NSUserDefaults.standardUserDefaults.removeObjectForKey("viptv.remote.session")
        }
    }
}
