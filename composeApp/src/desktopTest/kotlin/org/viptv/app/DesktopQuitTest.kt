package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import java.awt.desktop.AboutHandler
import java.awt.desktop.PreferencesHandler
import java.awt.desktop.QuitHandler
import java.awt.desktop.QuitResponse
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

class DesktopQuitTest {
    private class Store : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private class RecordingHandlers : MacDesktopHandlers {
        var quit: QuitHandler? = null
        var about: AboutHandler? = null
        var preferences: PreferencesHandler? = null
        override fun setQuitHandler(handler: QuitHandler?) { quit = handler }
        override fun setAboutHandler(handler: AboutHandler?) { about = handler }
        override fun setPreferencesHandler(handler: PreferencesHandler?) { preferences = handler }
    }

    private class Response : QuitResponse {
        var cancelled = 0
        var performed = 0
        override fun cancelQuit() { cancelled++ }
        override fun performQuit() { performed++ }
    }

    private val card = Card(identity = MediaIdentity("opaque-movie", "movie", emptyList()), provider_id = "provider",
        title = "Movie", badges = emptyList())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val clients = mutableListOf<HttpClient>()
    private val serverAnswers = CompletableDeferred<Unit>()

    @AfterTest fun cancelControllerWork() {
        serverAnswers.complete(Unit)
        scope.cancel()
        clients.forEach(HttpClient::close)
    }

    private fun client(engine: MockEngine) = HttpClient(engine) { configureTransport() }.also(clients::add)

    private fun controller(remote: RemoteConnection): ApplicationController {
        val controller = ApplicationController(scope, Store())
        controller.connection = remote
        val input = PlaybackInput("lease", "https://media.example/movie", profileId = "12")
        controller.mutable.value = ApplicationState(selectedProfile = "12", sourceTitle = card, playback = input)
        controller.lastProgress = PlayerFact.Progress(12_345, 60_000)
        controller.remotePlayback = RemotePlaybackLease(input, 20, remote)
        return controller
    }

    @Test fun quitHandlerRunsTheGracefulCloseAndCancelsTheNativeQuit() = runBlocking {
        val events = EngineRequests<String>()
        val client = client(MockEngine { request ->
            when {
                request.url.encodedPath == "/api/profiles/12/progress" && request.method == HttpMethod.Put -> {
                    events += "progress"
                    respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                }
                request.url.encodedPath == "/api/playback/lease" && request.method == HttpMethod.Delete -> {
                    events += "delete"
                    respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                }
                else -> respond("{}", HttpStatusCode.NotFound)
            }
        })
        val remote = RemoteConnection("https://watch.example", Store(), client, browserMode = true)
        val controller = controller(remote)
        var hidden = 0
        val exited = CompletableDeferred<Unit>()
        val exit = DesktopGracefulExit(controller, scope, 3_000, hide = { hidden++ },
            exit = { events += "exit"; exited.complete(Unit) })
        val handlers = RecordingHandlers()
        installMacDesktopHandlers(handlers, exit::requestClose, openAbout = {}, openSettings = {})
        val response = Response()
        handlers.quit!!.handleQuitRequestWith(null, response)
        assertEquals(1, hidden, "the window hides as soon as quit is requested")
        assertEquals(1, response.cancelled, "the native quit waits for the graceful close")
        assertEquals(0, response.performed)
        withTimeout(WAIT_TIMEOUT) { exited.await() }
        assertEquals(listOf("progress", "delete", "exit"), events.toList())
    }

    @Test fun repeatedQuitRequestsCloseOnce() = runBlocking {
        var hides = 0
        var exits = 0
        val exited = CompletableDeferred<Unit>()
        val controller = ApplicationController(scope, Store())
        val exit = DesktopGracefulExit(controller, scope, 3_000, hide = { hides++ }, exit = { exits++; exited.complete(Unit) })
        val handlers = RecordingHandlers()
        installMacDesktopHandlers(handlers, exit::requestClose, openAbout = {}, openSettings = {})
        val first = Response()
        val second = Response()
        handlers.quit!!.handleQuitRequestWith(null, first)
        handlers.quit!!.handleQuitRequestWith(null, second)
        withTimeout(WAIT_TIMEOUT) { exited.await() }
        assertEquals(1, hides)
        assertEquals(1, exits)
        assertEquals(1, first.cancelled)
        assertEquals(1, second.cancelled)
    }

    @Test fun aboutAndSettingsHandlersRunTheirActions() {
        val handlers = RecordingHandlers()
        var about = 0
        var settings = 0
        installMacDesktopHandlers(handlers, requestClose = {}, openAbout = { about++ }, openSettings = { settings++ })
        handlers.about!!.handleAbout(null)
        handlers.preferences!!.handlePreferences(null)
        assertEquals(1, about)
        assertEquals(1, settings)
    }

    @Test fun clearingHandlersRemovesThem() {
        val handlers = RecordingHandlers()
        installMacDesktopHandlers(handlers, requestClose = {}, openAbout = {}, openSettings = {})
        clearMacDesktopHandlers(handlers)
        assertNull(handlers.quit)
        assertNull(handlers.about)
        assertNull(handlers.preferences)
    }

    @Test fun closeStillExitsWhenTheServerNeverAnswers() = runBlocking {
        val client = client(MockEngine { request ->
            when {
                request.url.encodedPath in setOf("/api/profiles/12/progress", "/api/playback/lease") -> {
                    serverAnswers.await()
                    respond("{}", HttpStatusCode.ServiceUnavailable)
                }
                else -> respond("{}", HttpStatusCode.NotFound)
            }
        })
        val remote = RemoteConnection("https://watch.example", Store(), client, browserMode = true)
        val controller = controller(remote)
        val started = TimeSource.Monotonic.markNow()
        val exited = CompletableDeferred<Unit>()
        val exit = DesktopGracefulExit(controller, scope, 300, hide = {}, exit = { exited.complete(Unit) })
        exit.requestClose()
        withTimeout(WAIT_TIMEOUT) { exited.await() }
        assertTrue(started.elapsedNow() >= 250.milliseconds)
    }
}
