@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class, coil3.annotation.DelicateCoilApi::class)

package org.viptv.app

import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.compose.LocalPlatformContext
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.chooseSource
import org.viptv.app.state.disconnect
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertFalse
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class SourcePickerFocusTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

    private fun pane(nodes: List<SemanticsNode>, name: String) =
        nodes.firstOrNull { it.config.getOrNull(SemanticsProperties.PaneTitle) == name }

    @Test fun openingThePickerLogsNoFocusWarning() = app(browseSources = true)

    @Test fun openingTheDetailsDialogLogsNoFocusWarning() = app(browseSources = false)

    private fun app(browseSources: Boolean) = ControllerClock().use { clock ->
        val releaseSources = CompletableDeferred<Unit>()
        val client = clock.server { request ->
            val path = request.url.encodedPath
            val body = when {
                path == "/api/streams" -> """{"id":"job"}"""
                path == "/api/streams/job" -> {
                    releaseSources.await()
                    """{"done":true,"events":[{"source":"addon:torrentio","streams":[{"id":"s1","name":"Torrentio 4K","quality_height":2160,"release_type":"web_dl","delivery":"direct"}]}]}"""
                }
                path.endsWith("/source-ranking") -> """{"streams":[{"id":"s1"}],"best_match_id":"s1"}"""
                else -> return@server respond("{}", HttpStatusCode.NotFound, headersOf(HttpHeaders.ContentType, "application/json"))
            }
            respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }

        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(clock.scope, store)
        controller.connection = remote
        controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = PreviewData.profile.id,
            profiles = PreviewData.profiles, home = PreviewData.home, detail = PreviewData.detail, preferences = PreferencesSnapshot())
        var previousLoader: ImageLoader? = null
        var appLoader: ImageLoader? = null
        val scene = uiScene(1440, 900) {
            val context = LocalPlatformContext.current
            remember { previousLoader = SingletonImageLoader.get(context); SingletonImageLoader.reset() }
            App(browser = true, providedController = controller, manageControllerLifecycle = false)
            appLoader = SingletonImageLoader.get(context)
        }
        var frame = 0L
        fun frames(count: Int = 10) = repeat(count) { scene.renderFrame(frame++ * FRAME_NANOS) }
        fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        fun until(what: String, condition: () -> Boolean) {
            frame = scene.renderUntil(clock, from = frame, what = { what }, condition = condition)
        }

        val original = System.out
        val buf = ByteArrayOutputStream()
        System.setOut(PrintStream(buf, true))
        try {
            until("the browser Details dialog") { pane(nodes(), "The End of Oak Street") != null }
            frames(40)
            if (browseSources) {
                clock.act { controller.chooseSource(PreviewData.detail.item) }
                until("the source drawer") { pane(nodes(), "Choose a source") != null }
                frames(60)
                releaseSources.complete(Unit)
                until("the found source") { controller.state.value.sources.isNotEmpty() && !controller.state.value.busy }
                frames(60)
            }
        } finally {
            System.setOut(original)
            scene.close(); controller.disconnect(); remote.close(); appLoader?.shutdown()
            previousLoader?.let { SingletonImageLoader.setUnsafe(it) }
        }
        assertFalse(buf.toString().contains("FocusRequester is not initialized"), "no focus warning, got:\n$buf")
    }
}
