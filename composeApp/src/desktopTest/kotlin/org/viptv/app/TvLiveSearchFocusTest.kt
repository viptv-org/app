package org.viptv.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import org.viptv.app.components.LocalTvTabFocus
import org.viptv.app.components.TvNavigation
import org.viptv.app.components.TvTabFocus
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

    @Test fun matchingResultsRespectDownToGroupWhileTheSearchIsPending() = Fixture().use { page ->
        page.until("the guide taking initial focus") { page.focusedGuide() }
        assertTrue(page.editor().config[SemanticsActions.RequestFocus].action!!.invoke())
        page.until("search focus") { page.editorFocused() }
        assertTrue(page.type(Key.B, 'b'))
        page.until("the first directory search waiting for its answer") {
            page.queries.lastOrNull() == "b" && page.directoryPending() && !page.guideVisible()
        }
        page.down()
        page.until("Group focus while the search is pending") { page.groupFocused() }
        page.releaseReply()
        page.until("the completed search putting its rows back in the guide") { page.matchLoaded() && page.guideVisible() }
        assertTrue(page.groupFocused(), "matching rows must not take focus after Down to Group")
    }

    @Test fun openingWithCachedGuideRowsDoesNotPullFocusFromSearchBackToTheRail() = Fixture(withRail = true).use { page ->
        val restoring = page.placeBeforeEntrySettles()
        assertTrue(page.editor().config[SemanticsActions.RequestFocus].action!!.invoke())
        assertTrue(page.editorFocused())
        page.until("the guide and rail settling entry focus") { restoring.isCompleted }
        assertTrue(page.editorFocused(), "the rail must not take focus when Search has already taken it")
        assertTrue(page.type(Key.B, 'b'))
        page.until("the character going to Search") { page.text() == "b" }
    }

    @Test fun openingWithCachedGuideRowsFocusesTheGuideWhenTheViewerDoesNotMove() = Fixture(withRail = true).use { page ->
        val restoring = page.placeBeforeEntrySettles()
        page.until("normal cached guide entry") { restoring.isCompleted }
        assertTrue(page.focusedGuide())
    }

    @Test fun matchingResultsRespectUpToTheRailWhileTheSearchIsPending() = Fixture(withRail = true).use { page ->
        page.until("the guide taking initial focus") { page.focusedGuide() }
        assertTrue(page.editor().config[SemanticsActions.RequestFocus].action!!.invoke())
        page.until("search focus") { page.editorFocused() }
        assertTrue(page.type(Key.B, 'b'))
        page.until("the first directory search waiting for its answer") {
            page.queries.lastOrNull() == "b" && page.directoryPending() && !page.guideVisible()
        }
        page.up()
        page.until("Up focusing the Live tab") { page.tabFocused() }
        page.releaseReply()
        page.until("the completed search putting its rows back in the guide") { page.matchLoaded() && page.guideVisible() }
        assertTrue(page.tabFocused(), "matching rows must not take focus after Up to the rail")
    }

    @Test fun cachedGuideEntryDeclinesWhenTheViewerHasAlreadyReturnedToTheRail() = Fixture(withRail = true).use { page ->
        val restoring = page.placeBeforeEntrySettles()
        assertTrue(page.editor().config[SemanticsActions.RequestFocus].action!!.invoke())
        assertTrue(page.editorFocused())
        page.up()
        assertTrue(page.tabFocused())
        page.until("the guide declining entry focus") { restoring.isCompleted }
        assertEquals(false, page.entryOutcome(restoring))
        assertTrue(page.tabFocused())
    }

    @Test fun aLiveEntryRemovedBeforeSettlingDoesNotReportSuccessOnAnotherScreen() = Fixture(withRail = true).use { page ->
        val restoring = page.placeBeforeEntrySettles()
        assertTrue(page.editor().config[SemanticsActions.RequestFocus].action!!.invoke())
        page.up()
        assertTrue(page.tabFocused())
        page.leaveLive()
        page.until("the new screen owning focus") { restoring.isCompleted && !page.guideVisible() && page.tabFocused() }
        assertEquals(false, page.entryOutcome(restoring))
    }

    private class Fixture(withRail: Boolean = false) : AutoCloseable {
        private val tabs = TvTabFocus()
        private var showingLive by mutableStateOf(true)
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
                CompositionLocalProvider(LocalTvTabFocus provides tabs.takeIf { withRail }) {
                    Column {
                        if (withRail) TvNavigation(if (showingLive) Screen.Live else Screen.Library, null) {}
                        if (showingLive) LiveRoute(state, controller, true)
                    }
                }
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
        fun down() = press(Key.DirectionDown)
        fun up() = press(Key.DirectionUp)
        fun tabFocused() = tabs.tabFocused
        fun leaveLive() { showingLive = false }
        private fun press(key: Key) {
            assertTrue(scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        }
        fun entryOutcome(restoring: CompletableDeferred<Boolean>) = clock.act { restoring.await() }
        fun placeBeforeEntrySettles(): CompletableDeferred<Boolean> {
            scene.render(frame++ * FRAME_NANOS).close()
            return checkNotNull(tabs.restoring).also { check(!it.isCompleted) }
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
