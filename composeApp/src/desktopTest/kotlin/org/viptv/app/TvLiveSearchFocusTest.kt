package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.*
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.viptv.app.connection.AccountAccess
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.features.live.LiveRoute
import org.viptv.app.images.ConfigureImageLoading
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.answering
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import java.awt.event.KeyEvent as AwtKeyEvent
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvLiveSearchFocusTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun matchingResultsKeepTheEditorFocusedForTheNextKey() = Fixture().use { page ->
        page.until("the guide taking initial focus") { page.focusedGuide() }
        assertTrue(page.editor().config[SemanticsActions.RequestFocus].action!!.invoke())
        page.until("search focus") { page.editorFocused() }
        assertTrue(page.type(Key.B, 'b'))
        page.until("the first directory search waiting for its answer") {
            page.queries.lastOrNull() == "b" && page.directoryPending() && !page.guideVisible()
        }
        assertEquals("b", page.text())
        assertTrue(page.editorFocused(), "the pending search keeps focus in the editor")

        page.releaseReply()
        page.until("the completed search putting its rows back in the guide") { page.matchLoaded() && page.guideVisible() }
        assertTrue(page.editorFocused(), "matching rows must not take focus from the editor")
        assertTrue(page.type(Key.R, 'r'), "the editor accepts the next key without refocusing")
        page.until("both typed letters") { page.text() == "br" }
        assertTrue(page.editorFocused())

        page.down()
        page.until("Down from the editor focusing Group") { page.groupFocused() }
    }

    private class Fixture : AutoCloseable {
        private val clock = ControllerClock()
        private val release = CompletableDeferred<Unit>()
        val queries = EngineRequests<String>()
        private val keyboard = JPanel()
        private val match = channel("one", "Brook News")
        private val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        private val client = clock.server { request ->
            val path = request.url.encodedPath
            val body = when {
                path.endsWith("/live/channels") -> {
                    queries += requireNotNull(request.url.parameters["search"])
                    release.await()
                    Json.encodeToString(page(listOf(match)))
                }
                path.endsWith("/favorites") -> """{"channel_ids":[]}"""
                path.endsWith("/guides") -> """{"guides":[]}"""
                path.endsWith("/guide") -> Json.encodeToString(LiveGuide(match.id, emptyList(), Availability.UNSUPPORTED))
                else -> error("Unexpected fixture request: $path")
            }
            respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        private val controller = ApplicationController(clock.scope, store).also {
            it.connection = RemoteConnection("https://fixture.invalid", store, client, browserMode = false)
            it.mutable.value = ApplicationState(screen = Screen.Live, selectedProfile = "1", accountAccess = AccountAccess("owner", true),
                livePage = page(listOf(match, channel("two", "Meadow Sport")))).answering(Screen.Live)
        }
        private val scene = uiScene(1920, 1080) {
            ViptvTheme(true) { Surface(Modifier.fillMaxSize()) {
                ConfigureImageLoading()
                val state by controller.state.collectAsState()
                LiveRoute(state, controller, true)
            } }
        }
        private var frame = 0L

        private fun page(rows: List<LiveChannel>) = LivePage(channels = rows, groups = emptyList(), complete = true,
            availability = Availability.AVAILABLE, connections = listOf(
                IntegrationConnection("m3u:fixture", "m3u", "1", "1", "Fixture", true, 1, listOf(Capability.LIVETV))))

        private fun channel(id: String, title: String) = LiveChannel(id, "m3u:fixture",
            Card(MediaIdentity(id, "live", emptyList()), provider_id = "m3u:fixture", title = title, badges = emptyList()))

        private fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        fun editor() = nodes().single { it.config.contains(SemanticsActions.SetText) }
        fun editorFocused() = editor().config.getOrNull(SemanticsProperties.Focused) == true
        fun text() = editor().config[SemanticsProperties.EditableText].text
        private fun guide() = nodes().firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { "Brook News" in it }
        }
        fun focusedGuide() = guide()?.config?.getOrNull(SemanticsProperties.Focused) == true
        fun guideVisible() = guide() != null
        fun groupFocused() = nodes().any {
            it.config.getOrNull(SemanticsProperties.Focused) == true && it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Group: All" }
        }
        fun directoryPending() = controller.state.value.let { it.busy && it.livePage?.channels.orEmpty().isEmpty() }
        fun matchLoaded() = controller.state.value.let { !it.busy && it.livePage?.channels == listOf(match) }
        fun releaseReply() { release.complete(Unit) }
        fun type(key: Key, ch: Char): Boolean = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown, codePoint = ch.code,
            nativeEvent = AwtKeyEvent(keyboard, AwtKeyEvent.KEY_TYPED, 0L, 0, AwtKeyEvent.VK_UNDEFINED, ch)))
        fun down() {
            assertTrue(scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyDown)))
            scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyUp))
        }
        fun until(what: String, condition: () -> Boolean) {
            frame = scene.renderUntil(clock, from = frame, what = { what }, condition = condition)
        }
        override fun close() {
            scene.close()
            clock.close()
            client.close()
        }
    }
}
