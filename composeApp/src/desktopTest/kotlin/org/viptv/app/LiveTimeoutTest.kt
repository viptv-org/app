package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.LIVE_TIMEOUT_MESSAGE
import org.viptv.app.state.Screen
import org.viptv.app.state.refreshLive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class LiveTimeoutTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private fun liveAfter(failure: () -> Throwable): ApplicationState = runBlocking {
        val paths = EngineRequests<String>()
        val client = HttpClient(MockEngine { request -> paths += request.url.encodedPath; throw failure() }) { configureTransport() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = ApplicationController(scope, store)
        try {
            controller.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
            controller.mutable.value = ApplicationState(screen = Screen.Live, selectedProfile = "12")
            controller.refreshLive()
            controller.job!!.join()
            assertEquals("/api/profiles/12/live/channels", paths.first(), "the Live directory was requested")
            controller.state.value
        } finally {
            controller.connection?.close()
            scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test fun aLiveDirectoryThatTimesOutReadsTakingLongerAndKeepsTheServerReachable() {
        for (failure in listOf<() -> Throwable>(
            { HttpRequestTimeoutException("https://watch.example/api/live", 15_000) },
            { SocketTimeoutException("read timed out") })) {
            val state = liveAfter(failure)
            assertEquals(LIVE_TIMEOUT_MESSAGE, state.error, "a slow server asks the viewer to try again")
            assertNull(state.backendUnreachableSince, "a slow answer never raises Can't reach your server")
        }
    }

    @Test fun aLiveDirectoryThatCannotConnectStillMarksTheServerUnreachable() {
        val state = liveAfter { java.io.IOException("connection refused") }
        assertEquals("Could not reach your server. Check the connection and try again.", state.error)
        assertNotNull(state.backendUnreachableSince, "a refused connection raises the banner")
    }
}
