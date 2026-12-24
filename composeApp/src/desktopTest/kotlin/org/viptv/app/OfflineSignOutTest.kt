package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.viptv.app.connection.NativeLocalConnection
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedConnection
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.SeriesMemoryBook
import org.viptv.app.state.connect
import org.viptv.app.state.changeServer
import org.viptv.app.state.disconnect
import org.viptv.app.state.expireSession
import org.viptv.app.state.navigate
import org.viptv.app.state.signOut
import org.viptv.app.state.startOffline
import org.viptv.app.state.useLocal
import uniffi.viptv_core.SecretStore
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OfflineSignOutTest {
    private class Store : RemoteSessionStore {
        var saved: SavedRemoteSession? = null
        var local = false
        var clears = 0
        override suspend fun savedConnection(): SavedConnection = when {
            local -> SavedConnection.Local
            saved != null -> SavedConnection.Remote(requireNotNull(saved))
            else -> SavedConnection.None
        }
        override suspend fun read(): SavedRemoteSession? = saved
        override suspend fun save(session: SavedRemoteSession) { local = false; saved = session }
        override suspend fun rememberLocalConnection() { saved = null; local = true }
        override suspend fun clear() { clears++; saved = null; local = false }
    }

    private val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
    private val bootstrapBody = """{"identity":{"profiles":[{"id":"p1","name":"Viewer"}],"profile_id":"p1"},"home":null}"""

    private inner class Harness(
        scope: CoroutineScope,
        val store: Store = Store(),
        signOutTimeoutMillis: Long = 5_000L,
    ) {
        val paths = EngineRequests<String>()
        var refreshRevision = 0
        var onRefresh: (suspend () -> Pair<String, HttpStatusCode>)? = null
        var onLogout: (suspend () -> Pair<String, HttpStatusCode>)? = null
        var client: HttpClient? = null
            private set

        val controller = ApplicationController(
            scope = scope,
            sessionStore = store,
            remoteFactory = { origin, storage ->
                val http = HttpClient(MockEngine { request ->
                    val path = request.url.encodedPath
                    paths += "${request.method.value} $path"
                    val (body, status) = when (path) {
                        "/api/auth/device/login" -> """{"access_token":"a0","refresh_token":"r0","session_id":"fam"}""" to HttpStatusCode.OK
                        "/api/bootstrap" -> bootstrapBody to HttpStatusCode.OK
                        "/api/auth/device/refresh" -> onRefresh?.invoke() ?: run {
                            refreshRevision++
                            """{"access_token":"a$refreshRevision","refresh_token":"r$refreshRevision","session_id":"fam"}""" to HttpStatusCode.OK
                        }
                        "/api/auth/logout" -> onLogout?.invoke() ?: ("{}" to HttpStatusCode.OK)
                        else -> error("Unexpected request ${request.method.value} $path")
                    }
                    respond(body, status, jsonHeaders)
                }) { configureTransport() }
                client = http
                RemoteConnection(origin, storage, http, browserMode = false)
            },
            signOutTimeoutMillis = signOutTimeoutMillis,
        )

        suspend fun signInAndOpenSettings(): RemoteConnection {
            controller.connect("https://watch.example", "viewer", "password")
            requireNotNull(controller.job).join()
            controller.navigate(Screen.Settings)
            assertEquals(Screen.Settings, controller.state.value.screen)
            assertNotNull(store.saved)
            return requireNotNull(controller.connection)
        }
    }

    private suspend fun assertSignedOut(controller: ApplicationController, remote: RemoteConnection, client: HttpClient, store: Store) {
        assertEquals(Screen.Connect, controller.state.value.screen)
        assertNull(controller.state.value.error)
        assertFalse(controller.state.value.busy)
        assertNull(controller.connection)
        assertNull(store.saved)
        assertEquals(1, store.clears)
        assertFailsWith<CancellationException> { remote.bootstrap() }
        withTimeout(WAIT_TIMEOUT) { client.coroutineContext.job.join() }
        assertFalse(client.isActive)
    }

    @Test fun signOutClearsSessionWhenServerIsUnreachable() = runBlocking {
        val harness = Harness(this)
        try {
            val remote = harness.signInAndOpenSettings()
            val client = requireNotNull(harness.client)
            harness.onRefresh = { throw IOException("no route to host") }
            harness.onLogout = { throw IOException("no route to host") }

            harness.controller.signOut()
            requireNotNull(harness.controller.job).join()

            assertSignedOut(harness.controller, remote, client, harness.store)
            assertTrue("POST /api/auth/device/refresh" in harness.paths)
        } finally { harness.controller.disconnect() }
    }

    @Test fun signingOutForgetsEverySeriesAndLosingTheSessionKeepsThem() = runBlocking {
        val signedOut = Harness(this)
        val expired = Harness(this)
        try {
            val saved = savedSeriesMemory("p1", "p2")
            signedOut.controller.seriesMemory = SeriesMemoryBook(saved)
            signedOut.signInAndOpenSettings()
            signedOut.controller.signOut()
            requireNotNull(signedOut.controller.job).join()
            assertFalse(saved.remembers("p1") || saved.remembers("p2"))

            val kept = savedSeriesMemory("p1", "p2")
            expired.controller.seriesMemory = SeriesMemoryBook(kept)
            expired.controller.expireSession(expired.signInAndOpenSettings(), null)
            assertEquals(Screen.Connect, expired.controller.state.value.screen)
            assertTrue(kept.remembers("p1") && kept.remembers("p2"))
        } finally { signedOut.controller.disconnect(); expired.controller.disconnect() }
    }

    @Test fun signOutClearsSessionWhenLogoutRequestThrowsIoException() = runBlocking {
        val harness = Harness(this)
        try {
            val remote = harness.signInAndOpenSettings()
            val client = requireNotNull(harness.client)
            harness.onLogout = { throw IOException("no route to host") }

            harness.controller.signOut()
            requireNotNull(harness.controller.job).join()

            assertSignedOut(harness.controller, remote, client, harness.store)
            assertTrue("POST /api/auth/logout" in harness.paths)
        } finally { harness.controller.disconnect() }

        val paths = EngineRequests<String>()
        val store = Store()
        val client = HttpClient(MockEngine { request ->
            paths += "${request.method.value} ${request.url.encodedPath}"
            throw IOException("no route to host")
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(this, store)
        try {
            controller.connection = remote
            controller.mutable.value = ApplicationState(screen = Screen.Settings)
            controller.signOut()
            requireNotNull(controller.job).join()

            assertEquals(Screen.Connect, controller.state.value.screen)
            assertNull(controller.state.value.error)
            assertNull(controller.connection)
            assertEquals(listOf("POST /api/auth/logout"), paths)
            assertFailsWith<CancellationException> { remote.bootstrap() }
            withTimeout(WAIT_TIMEOUT) { client.coroutineContext.job.join() }
            assertFalse(client.isActive)
        } finally { controller.disconnect() }
    }

    @Test fun signOutClearsSessionWhenServerReturns5xx() = runBlocking {
        for (status in listOf(HttpStatusCode.InternalServerError, HttpStatusCode.BadGateway, HttpStatusCode.ServiceUnavailable)) {
            val refreshFail = Harness(this)
            try {
                val remote = refreshFail.signInAndOpenSettings()
                val client = requireNotNull(refreshFail.client)
                refreshFail.onRefresh = { "{}" to status }

                refreshFail.controller.signOut()
                requireNotNull(refreshFail.controller.job).join()

                assertSignedOut(refreshFail.controller, remote, client, refreshFail.store)
            } finally { refreshFail.controller.disconnect() }

            val logoutFail = Harness(this)
            try {
                val remote = logoutFail.signInAndOpenSettings()
                val client = requireNotNull(logoutFail.client)
                logoutFail.onLogout = { "{}" to status }

                logoutFail.controller.signOut()
                requireNotNull(logoutFail.controller.job).join()

                assertSignedOut(logoutFail.controller, remote, client, logoutFail.store)
                assertTrue("POST /api/auth/logout" in logoutFail.paths)
            } finally { logoutFail.controller.disconnect() }
        }
    }

    @Test fun signOutBoundsAHangingServerAndStillClearsSession() = runBlocking {
        val hangingRefresh = Harness(this, signOutTimeoutMillis = 150L)
        try {
            val remote = hangingRefresh.signInAndOpenSettings()
            val client = requireNotNull(hangingRefresh.client)
            hangingRefresh.onRefresh = { delay(10_000); "{}" to HttpStatusCode.OK }

            val started = System.nanoTime()
            hangingRefresh.controller.signOut()
            withTimeout(WAIT_TIMEOUT) { requireNotNull(hangingRefresh.controller.job).join() }
            val elapsedMillis = (System.nanoTime() - started) / 1_000_000

            assertTrue(elapsedMillis < 2_000, "sign-out hung for ${elapsedMillis}ms")
            assertSignedOut(hangingRefresh.controller, remote, client, hangingRefresh.store)
        } finally { hangingRefresh.controller.disconnect() }

        val hangingLogout = Harness(this, signOutTimeoutMillis = 150L)
        try {
            val remote = hangingLogout.signInAndOpenSettings()
            val client = requireNotNull(hangingLogout.client)
            hangingLogout.onLogout = { delay(10_000); "{}" to HttpStatusCode.OK }

            val started = System.nanoTime()
            hangingLogout.controller.signOut()
            withTimeout(WAIT_TIMEOUT) { requireNotNull(hangingLogout.controller.job).join() }
            val elapsedMillis = (System.nanoTime() - started) / 1_000_000

            assertTrue(elapsedMillis < 2_000, "sign-out hung for ${elapsedMillis}ms")
            assertSignedOut(hangingLogout.controller, remote, client, hangingLogout.store)
            assertTrue("POST /api/auth/logout" in hangingLogout.paths)
        } finally { hangingLogout.controller.disconnect() }
    }

    @Test fun signOutIgnores401AndStillAttemptsLogoutWhenReachable() = runBlocking {
        val expiredRefresh = Harness(this)
        try {
            val remote = expiredRefresh.signInAndOpenSettings()
            val client = requireNotNull(expiredRefresh.client)
            expiredRefresh.onRefresh = { "{}" to HttpStatusCode.Unauthorized }

            expiredRefresh.controller.signOut()
            requireNotNull(expiredRefresh.controller.job).join()

            assertSignedOut(expiredRefresh.controller, remote, client, expiredRefresh.store)
        } finally { expiredRefresh.controller.disconnect() }

        val expiredLogout = Harness(this)
        try {
            val remote = expiredLogout.signInAndOpenSettings()
            val client = requireNotNull(expiredLogout.client)
            expiredLogout.onLogout = { "{}" to HttpStatusCode.Unauthorized }

            expiredLogout.controller.signOut()
            requireNotNull(expiredLogout.controller.job).join()

            assertSignedOut(expiredLogout.controller, remote, client, expiredLogout.store)
            assertTrue("POST /api/auth/logout" in expiredLogout.paths)
        } finally { expiredLogout.controller.disconnect() }

        val reachable = Harness(this)
        try {
            val remote = reachable.signInAndOpenSettings()
            val client = requireNotNull(reachable.client)

            reachable.controller.signOut()
            requireNotNull(reachable.controller.job).join()

            assertSignedOut(reachable.controller, remote, client, reachable.store)
            assertEquals(1, reachable.paths.count { it == "POST /api/auth/logout" })
        } finally { reachable.controller.disconnect() }
    }

    @Test fun signOutFromOfflineStartClearsSavedRemoteSession() = runBlocking {
        val store = Store().apply { saved = SavedRemoteSession("https://watch.example", "r1", "fam") }
        val controller = ApplicationController(this, store, reconnectDelays = listOf(60_000L), remoteFactory = { origin, storage ->
            val http = HttpClient(MockEngine { throw IOException("no route to host") }) { configureTransport() }
            RemoteConnection(origin, storage, http, browserMode = false)
        })
        val memory = savedSeriesMemory("p1", "p2")
        controller.seriesMemory = SeriesMemoryBook(memory)
        try {
            controller.startOffline(Profile("p1", "Viewer", null))
            controller.navigate(Screen.Settings)
            controller.signOut()
            requireNotNull(controller.job).join()

            assertEquals(Screen.Connect, controller.state.value.screen)
            assertNull(controller.state.value.error)
            assertNull(controller.connection)
            assertNull(store.saved)
            assertEquals(1, store.clears)
            assertFalse(memory.remembers("p1") || memory.remembers("p2"))
        } finally { controller.disconnect() }
    }

    @Test fun changingServerInLocalModeKeepsTheDeviceUntilAnotherServerSignedIn() = runBlocking {
        val dir = Files.createTempDirectory("viptv-offline-leave-local-")
        val dbPath = dir.resolve("local.sqlite").toString()
        val vault = object : SecretStore {
            val values = ConcurrentHashMap<String, String>()
            override fun get(key: String) = values[key]
            override fun put(key: String, value: String) { values[key] = value }
            override fun remove(key: String) { values.remove(key) }
        }
        val store = Store()
        val controller = ApplicationController(
            scope = this,
            sessionStore = store,
            localFactory = { path ->
                NativeLocalConnection(path, vault, HttpClient(MockEngine { throw IOException("offline") }) { configureTransport() })
            },
        )
        try {
            controller.useLocal(dbPath)
            requireNotNull(controller.job).join()
            assertEquals(SavedConnection.Local, store.savedConnection())

            val device = controller.local
            controller.changeServer()

            assertEquals(Screen.Connect, controller.state.value.screen)
            assertNull(controller.state.value.error)
            assertNull(controller.local)
            assertEquals(SavedConnection.Local, store.savedConnection())

            controller.useLocal(dbPath)

            assertTrue(controller.state.value.localMode)
            assertSame(device, controller.local)
            assertEquals(SavedConnection.Local, store.savedConnection())
        } finally {
            controller.disconnect()
            dir.toFile().deleteRecursively()
        }
    }

    @Test fun browserSignOutClearsSessionOnTransportError5xxAndTimeout() = runBlocking {
        val scenarios: List<suspend (String) -> Pair<String, HttpStatusCode>> = listOf(
            { throw IOException("no route to host") },
            { "{}" to HttpStatusCode.ServiceUnavailable },
            { path ->
                if (path == "/api/auth/status") """{"authenticated":true,"csrf_token":"c1"}""" to HttpStatusCode.OK
                else { delay(10_000); "{}" to HttpStatusCode.OK }
            },
        )
        for (handler in scenarios) {
            val store = Store().apply { saved = SavedRemoteSession("https://watch.example", "cookie") }
            val client = HttpClient(MockEngine { request ->
                val (body, status) = handler(request.url.encodedPath)
                respond(body, status, jsonHeaders)
            }) { configureTransport() }
            val remote = RemoteConnection("https://watch.example", store, client, browserMode = true)
            try {
                withTimeout(WAIT_TIMEOUT) { remote.signOut(timeoutMillis = 150L) }
                assertNull(store.saved)
                assertEquals(1, store.clears)
            } finally { remote.close() }
        }
    }
}
