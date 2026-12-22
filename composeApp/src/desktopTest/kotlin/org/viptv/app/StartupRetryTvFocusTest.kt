package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedConnection
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.Screen
import org.viptv.app.state.disconnect
import org.viptv.app.state.restore
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class StartupRetryTvFocusTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun theTvStartupKeepsTheReasonAndFocusWhileAnAutomaticRetryRuns() {
        val saved = SavedRemoteSession("https://fixture.example", "r1")
        val attempts = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        val store = object : RemoteSessionStore {
            override suspend fun read() = saved
            override suspend fun savedConnection() = SavedConnection.Remote(saved)
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = ApplicationController(scope, store, startupRetryDelays = emptyList(), reconnectDelays = listOf(60_000L),
            remoteFactory = { origin, storage ->
                RemoteConnection(origin, storage, HttpClient(MockEngine { request ->
                    when (val path = request.url.encodedPath) {
                        "/api/auth/device/refresh" -> {
                            if (attempts.incrementAndGet() == 1) throw IOException("no route to host")
                            gate.await()
                            respond("""{"access_token":"a1","refresh_token":"r1"}""", HttpStatusCode.OK, json)
                        }
                        "/api/bootstrap" -> respond("""{"identity":{"profiles":[{"id":"p1","name":"Me"}],"profile_id":"p1"},"home":null}""",
                            HttpStatusCode.OK, json)
                        else -> error("Unexpected $path")
                    }
                }) { configureTransport() }, browserMode = false)
            })
        var focusManager: FocusManager? = null
        var frame = 0L
        val scene = ImageComposeScene(1920, 1080, Density(1f)) {
            App(television = true, providedController = controller, manageControllerLifecycle = false)
            focusManager = LocalFocusManager.current
        }
        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        fun label(node: SemanticsNode): String =
            (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString(" ")
        fun frames(count: Int = 10) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        fun shows(text: String) = nodes().any { label(it).contains(text) }
        fun focused() = nodes().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.joinToString(" | ") { label(it) }
        fun until(what: String, condition: () -> Boolean) {
            val deadline = System.nanoTime() + 10_000_000_000L
            while (!condition()) {
                check(System.nanoTime() < deadline) { "timed out waiting for $what (focus: ${focused()})" }
                frames(2)
            }
        }
        fun focus(text: String) {
            val node = nodes().first { label(it) == text && it.config.contains(SemanticsActions.RequestFocus) }
            assertTrue(node.config[SemanticsActions.RequestFocus].action!!.invoke(), "$text takes focus")
            frames(4)
        }
        fun press(key: Key) {
            val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            val direction = when (key) {
                Key.DirectionLeft -> FocusDirection.Left
                Key.DirectionRight -> FocusDirection.Right
                else -> null
            }
            if (!consumed && direction != null) requireNotNull(focusManager).moveFocus(direction)
            frames(4)
        }
        try {
            controller.restore()
            frames()
            until("the reason and actions") {
                shows("Could not reach your server") && shows("Try again") && shows("Change connection")
            }
            focus("Try again")
            assertEquals("Try again", focused())

            controller.reconnectWake.trySend(Unit)
            until("the automatic retry") { attempts.get() >= 2 }
            frames(10)
            assertEquals("Try again", focused(), "the background attempt never moves focus")
            assertTrue(shows("Could not reach your server"), "the reason stays while it retries")
            assertTrue(shows("Try again"), "Try again stays available")
            assertTrue(shows("Change connection"), "Change connection stays available")
            assertFalse(shows("Getting VIPTV ready…"), "a background attempt never flashes the loading copy")

            press(Key.DirectionRight)
            assertEquals("Change connection", focused(), "Change connection stays reachable during a retry")
            press(Key.DirectionLeft)
            assertEquals("Try again", focused())

            gate.complete(Unit)
            until("Home") { controller.state.value.screen == Screen.Home }
            frames()
        } finally {
            gate.complete(Unit)
            scene.close()
            controller.disconnect()
            scope.cancel()
        }
    }
}
