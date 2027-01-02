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
import org.viptv.app.updates.WindowClose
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

    private class Response(private val onPerform: () -> Unit = {}) : QuitResponse {
        var cancelled = 0
        var performed = 0
        override fun cancelQuit() { cancelled++ }
        override fun performQuit() { performed++; onPerform() }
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

    private fun graceful(controller: ApplicationController, timeoutMillis: Long = 3_000, installTimeoutMillis: Long = 5_000,
        windowClose: () -> WindowClose = { WindowClose.Exit }, awaitInstall: suspend () -> Unit = {}, hide: () -> Unit = {},
        exit: () -> Unit) =
        DesktopGracefulExit({ listOf(controller) }, scope, timeoutMillis, installTimeoutMillis, windowClose, awaitInstall, hide, exit)

    @Test fun quitHandlerAnswersTheNativeQuitAfterTheGracefulClose() = runBlocking {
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
        val exit = graceful(controller, hide = { hidden++ }, exit = { events += "exit"; exited.complete(Unit) })
        val handlers = RecordingHandlers()
        installMacDesktopHandlers(handlers, exit::requestQuit, openAbout = {}, openSettings = {})
        val response = Response { events += "performQuit" }
        handlers.quit!!.handleQuitRequestWith(null, response)
        assertEquals(1, hidden, "the window hides as soon as quit is requested")
        withTimeout(WAIT_TIMEOUT) { exited.await() }
        assertEquals(0, response.performed, "performQuit ends the process, so the app is torn down first")
        exit.answerQuits()
        assertEquals(listOf("progress", "delete", "exit", "performQuit"), events.toList())
        assertEquals(0, response.cancelled, "cancelling would abort a logout, restart or shutdown")
    }

    @Test fun repeatedQuitRequestsCloseOnce() = runBlocking {
        var hides = 0
        var exits = 0
        val exited = CompletableDeferred<Unit>()
        val controller = ApplicationController(scope, Store())
        val exit = graceful(controller, hide = { hides++ }, exit = { exits++; exited.complete(Unit) })
        val first = Response()
        val second = Response()
        exit.requestQuit(first)
        exit.requestQuit(second)
        withTimeout(WAIT_TIMEOUT) { exited.await() }
        exit.answerQuits()
        assertEquals(1, hides)
        assertEquals(1, exits)
        listOf(first, second).forEach {
            assertEquals(1, it.performed)
            assertEquals(0, it.cancelled)
        }
    }

    @Test fun quitDuringAWindowCloseIsAnswered() = runBlocking {
        val exited = CompletableDeferred<Unit>()
        val exit = graceful(ApplicationController(scope, Store()), exit = { exited.complete(Unit) })
        exit.requestClose()
        val response = Response()
        exit.requestQuit(response)
        withTimeout(WAIT_TIMEOUT) { exited.await() }
        exit.answerQuits()
        assertEquals(1, response.performed)
        assertEquals(0, response.cancelled)
    }

    @Test fun quitIsCancelledOnlyWhenTheUpdaterKeepsTheAppOpen() = runBlocking {
        var outcome = WindowClose.Stay
        var hides = 0
        val exited = CompletableDeferred<Unit>()
        val exit = graceful(ApplicationController(scope, Store()), windowClose = { outcome }, hide = { hides++ },
            exit = { exited.complete(Unit) })
        val kept = Response()
        exit.requestQuit(kept)
        assertEquals(1, kept.cancelled)
        assertEquals(0, hides)
        outcome = WindowClose.Exit
        val next = Response()
        exit.requestQuit(next)
        withTimeout(WAIT_TIMEOUT) { exited.await() }
        exit.answerQuits()
        assertEquals(1, next.performed)
        assertEquals(0, kept.performed)
    }

    @Test fun quitDuringAnInstallIsAnsweredWhenTheInstallFinishes() = runBlocking {
        val installed = CompletableDeferred<Unit>()
        val exited = CompletableDeferred<Unit>()
        val exit = graceful(ApplicationController(scope, Store()), installTimeoutMillis = 600_000,
            windowClose = { WindowClose.ExitAfterInstall }, awaitInstall = { installed.await() }, exit = { exited.complete(Unit) })
        val response = Response()
        exit.requestQuit(response)
        assertEquals(0, response.cancelled)
        assertFalse(exited.isCompleted)
        installed.complete(Unit)
        withTimeout(WAIT_TIMEOUT) { exited.await() }
        exit.answerQuits()
        assertEquals(1, response.performed)
    }

    @Test fun quitDuringAnInstallThatNeverReportsBackStillExits() = runBlocking {
        val exited = CompletableDeferred<Unit>()
        val exit = graceful(ApplicationController(scope, Store()), installTimeoutMillis = 50,
            windowClose = { WindowClose.ExitAfterInstall }, awaitInstall = { awaitCancellation() }, exit = { exited.complete(Unit) })
        exit.requestClose()
        val response = Response()
        exit.requestQuit(response)
        withTimeout(WAIT_TIMEOUT) { exited.await() }
        exit.answerQuits()
        assertEquals(1, response.performed)
        assertEquals(0, response.cancelled)
    }

    @Test fun closingTheWindowStillExitsAfterAnEarlierBackgroundFailure() = runBlocking {
        val failedScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        failedScope.cancel()
        val exited = CompletableDeferred<Unit>()
        var hidden = 0
        val exit = DesktopGracefulExit({ listOf(ApplicationController(failedScope, Store())) }, failedScope, 3_000,
            hide = { hidden++ }, exit = { exited.complete(Unit) })
        exit.requestClose()
        withTimeout(WAIT_TIMEOUT) { exited.await() }
        assertEquals(1, hidden)
    }

    @Test fun aboutAndSettingsHandlersRunTheirActions() {
        val handlers = RecordingHandlers()
        var about = 0
        var settings = 0
        installMacDesktopHandlers(handlers, requestQuit = {}, openAbout = { about++ }, openSettings = { settings++ })
        handlers.about!!.handleAbout(null)
        handlers.preferences!!.handlePreferences(null)
        assertEquals(1, about)
        assertEquals(1, settings)
    }

    @Test fun clearingHandlersRemovesThem() {
        val handlers = RecordingHandlers()
        installMacDesktopHandlers(handlers, requestQuit = {}, openAbout = {}, openSettings = {})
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
        val exit = graceful(controller, timeoutMillis = 300, exit = { exited.complete(Unit) })
        val response = Response()
        exit.requestQuit(response)
        withTimeout(WAIT_TIMEOUT) { exited.await() }
        exit.answerQuits()
        assertEquals(1, response.performed)
        assertTrue(started.elapsedNow() >= 250.milliseconds)
    }
}
