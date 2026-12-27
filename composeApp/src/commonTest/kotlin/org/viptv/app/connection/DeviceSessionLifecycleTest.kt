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
import kotlin.test.*

class DeviceSessionLifecycleTest {
    private class Store : RemoteSessionStore {
        var saved: SavedRemoteSession? = null
        override suspend fun read(): SavedRemoteSession? = saved
        override suspend fun save(session: SavedRemoteSession) { saved = session }
        override suspend fun clear() { saved = null }
    }

    @Test fun deviceLoginPersistsItsRefreshTokenAndRelaunchSignsOutThroughTheStore() = runTest {
        withContext(Dispatchers.Default) {
            val calls = EngineRequests<String>()
            var refresh = 0
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            val client = HttpClient(MockEngine { request ->
                calls += "${request.method.value} ${request.url.encodedPath}"
                when (request.url.encodedPath) {
                    "/api/auth/device/login" -> respond(
                        """{"access_token":"access-1","refresh_token":"refresh-1","session_id":"session-1"}""",
                        HttpStatusCode.OK, json)
                    "/api/auth/device/refresh" -> {
                        refresh++
                        respond(
                            """{"access_token":"access-$refresh","refresh_token":"refresh-${refresh + 1}","session_id":"session-1"}""",
                            HttpStatusCode.OK, json)
                    }
                    "/api/bootstrap" -> respond("""{"identity":{"profiles":[],"profile_id":null},"home":null}""", HttpStatusCode.OK, json)
                    "/api/auth/logout" -> respond("{}", HttpStatusCode.OK, json)
                    else -> error("unexpected ${request.method.value} ${request.url.encodedPath}")
                }
            })
            val store = Store()
            val first = RemoteConnection("https://watch.example", store, client, browserMode = false)
            try {
                first.login("viewer", "secret")
                val saved = assertNotNull(store.saved)
                assertEquals("https://watch.example", saved.origin)
                assertEquals("refresh-1", saved.refreshToken)
                assertEquals("session-1", saved.sessionId)
                assertTrue("/api/auth/device/login" in calls.map { it.substringAfter(' ') })

                val relaunch = RemoteConnection("https://watch.example", store, client, browserMode = false)
                try {
                    relaunch.restoreFromStore()
                    assertEquals("refresh-2", store.saved?.refreshToken)
                    assertTrue("/api/auth/device/refresh" in calls.map { it.substringAfter(' ') })

                    relaunch.signOut()
                    assertNull(store.saved)
                    assertTrue("/api/auth/logout" in calls.map { it.substringAfter(' ') })
                } finally { relaunch.close() }
            } finally { first.close() }
        }
    }
}
