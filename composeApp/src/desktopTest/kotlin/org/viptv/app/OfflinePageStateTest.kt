package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.skia.EncodedImageFormat
import org.junit.After
import org.junit.Rule
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.SERVER_ADDRESS_ERROR
import org.viptv.app.downloads.DOWNLOAD_PROBE_VERSION
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadSink
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.downloadId
import org.viptv.app.state.*
import org.viptv.app.theme.ViptvTheme
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

@OptIn(ExperimentalComposeUiApi::class)
class OfflinePageStateTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val clock = ControllerClock()
    private val scope = clock.scope
    private val network = MutableStateFlow(DownloadNetwork.Unmetered)
    private val me = Profile("p1", "Me", null)
    private val held = CompletableDeferred<Unit>()
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? { held.await(); return null }
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    @After fun stop() { held.complete(Unit); clock.close() }

    @Test fun everyPageThatNeedsTheServerExplainsItselfWhileStartedOffline() {
        val app = offlineController()
        for (layout in Layouts) for (screen in ServerPages) {
            app.mutable.value = app.mutable.value.copy(screen = screen)
            scene(app, layout) { scene ->
                val shown = scene.renderUntil(clock, what = { "the offline page on $screen at $layout" }) { OFFLINE_PAGE_NO_SERVER in texts(scene) }
                    .let { texts(scene) }
                assertTrue(OFFLINE_PAGE_MESSAGE in shown, "$screen at $layout explains the page: $shown")
                assertTrue(OFFLINE_RETRY in shown && "Downloads" in shown, "$screen at $layout offers Retry and Downloads: $shown")
                assertFalse(shown.any { SERVER_ADDRESS_ERROR in it || "Couldn't load" in it }, "$screen at $layout shows no request error: $shown")
                assertFalse(OFFLINE_NO_SERVER in shown, "the page state replaces the banner on $screen: $shown")
            }
        }
    }

    @Test fun settingsStaysReachableSoTheViewerCanSignOutOffline() {
        val app = offlineController()
        app.mutable.value = app.mutable.value.copy(screen = Screen.Settings)
        scene(app, Phone) { scene ->
            repeat(30) { clock.settle(); scene.renderFrame(it * 16_666_667L); clock.settle() }
            assertFalse(OFFLINE_PAGE_NO_SERVER in texts(scene), "Settings draws itself: ${texts(scene)}")
            assertTrue(texts(scene).any { it.isNotBlank() && it != OFFLINE_NO_SERVER }, "Settings has content: ${texts(scene)}")
        }
    }

    @Test fun theMessageNamesTheCause() {
        val app = offlineController()
        app.mutable.value = app.mutable.value.copy(screen = Screen.Home)
        scene(app, Phone) { scene ->
            scene.renderUntil(clock, what = { "the server cause" }) { OFFLINE_PAGE_NO_SERVER in texts(scene) }
            network.value = DownloadNetwork.None
            scene.renderUntil(clock, what = { "the network cause" }) { OFFLINE_PAGE_NO_NETWORK in texts(scene) }
            assertEquals(OfflineCause.NoNetwork, app.state.value.offlineCause)
        }
        app.mutable.value = app.mutable.value.copy(screen = Screen.Downloads)
        scene(app, Phone) { scene ->
            scene.renderUntil(clock, what = { "the Downloads offline line" }) { OFFLINE_NO_NETWORK in texts(scene) }
            network.value = DownloadNetwork.Unmetered
            scene.renderUntil(clock, what = { "the server line" }) { OFFLINE_NO_SERVER in texts(scene) }
        }
    }

    @Test fun retryShowsCheckingInTheFrameOfTheTap() {
        val app = offlineController()
        app.mutable.value = app.mutable.value.copy(screen = Screen.Library)
        scene(app, Phone) { scene ->
            val frame = scene.renderUntil(clock, what = { "the offline page" }) { OFFLINE_RETRY in texts(scene) }
            click(scene, OFFLINE_RETRY)
            clock.settle(); scene.renderFrame(frame * 16_666_667L); clock.settle()
            assertTrue(OFFLINE_CHECKING in texts(scene), "Retry reads Checking… in the frame of the tap: ${texts(scene)}")
            held.complete(Unit)
            scene.renderUntil(clock, from = frame + 1, what = { "Retry again" }) { OFFLINE_RETRY in texts(scene) }
        }
    }

    @Test fun capturesTheOfflineStates() {
        val dir = System.getenv("VIPTV_OFFLINE_CAPTURE_DIR")?.let(::File) ?: return
        dir.mkdirs()
        val app = offlineController()
        for ((name, layout) in listOf("phone-390" to Layout(780, 1688, 2f), "desktop-1280" to Desktop)) {
            for (screen in listOf(Screen.Home, Screen.Live, Screen.Library, Screen.Downloads)) {
                app.mutable.value = app.mutable.value.copy(screen = screen)
                scene(app, layout) { scene ->
                    scene.renderUntil(clock, what = { "$screen" }) { texts(scene).any { it == OFFLINE_PAGE_NO_SERVER || it == OFFLINE_NO_SERVER } }
                    repeat(30) { clock.settle(); scene.renderFrame((200 + it) * 16_666_667L); clock.settle() }
                    save(scene, File(dir, "after-$name-${screen.name.lowercase()}-server.png"))
                }
            }
            network.value = DownloadNetwork.None
            app.mutable.value = app.mutable.value.copy(screen = Screen.Home)
            scene(app, layout) { scene ->
                scene.renderUntil(clock, what = { "no network" }) { OFFLINE_PAGE_NO_NETWORK in texts(scene) }
                repeat(30) { clock.settle(); scene.renderFrame((200 + it) * 16_666_667L); clock.settle() }
                save(scene, File(dir, "after-$name-home-network.png"))
            }
            network.value = DownloadNetwork.Unmetered
        }
        val tv = ApplicationController(scope, store, downloads = null).also {
            it.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = me.id, profiles = listOf(me),
                backendUnreachableSince = FakeDownloads.NOW, backendRetrySeconds = 10)
        }
        val desktop = uiScene(1280, 800) {
            ViptvTheme(true) { App(desktopChrome = true, providedController = tv, manageControllerLifecycle = false) }
        }
        try {
            desktop.renderUntil(clock, what = { "the desktop server banner" }) { OFFLINE_NO_SERVER_ONLY in texts(desktop) }
            repeat(30) { clock.settle(); desktop.renderFrame((200 + it) * 16_666_667L); clock.settle() }
            save(desktop, File(dir, "after-desktop-1280-nodownloads-home-server.png"))
        } finally { desktop.close() }
        val scene = uiScene(3840, 2160, Density(2f)) {
            ViptvTheme(true) { App(television = true, providedController = tv, manageControllerLifecycle = false) }
        }
        try {
            scene.renderUntil(clock, what = { "the TV server banner" }) { OFFLINE_NO_SERVER_ONLY in texts(scene) }
            assertFalse(texts(scene).any { it == OFFLINE_NO_SERVER || it == OFFLINE_PAGE_NO_SERVER }, "TV keeps the backend banner")
            repeat(30) { clock.settle(); scene.renderFrame((200 + it) * 16_666_667L); clock.settle() }
            save(scene, File(dir, "after-tv-1920-home-server.png"))
        } finally { scene.close() }
    }

    private fun offlineController(): ApplicationController {
        val episode = FakeDownloads.episode(1, 1)
        val book = Json.encodeToString(DownloadBook(listOf(
            DownloadRecord(downloadId(me.id, episode), me.id, episode, "Severance", DownloadState.Completed, 1, 1, addedAtMillis = FakeDownloads.NOW, probeVersion = DOWNLOAD_PROBE_VERSION))))
        val engine = DownloadEngine(BookFiles(book), clock.server { respondError(HttpStatusCode.NotFound) }, network, scope,
            clock = { FakeDownloads.NOW })
        return ApplicationController(scope, store, downloads = engine).also {
            it.offlineStart = true
            it.mutable.value = ApplicationState(screen = Screen.Downloads, offline = true, offlineSession = true, lastProfile = me)
        }
    }

    private fun scene(app: ApplicationController, layout: Layout, check: (ImageComposeScene) -> Unit) {
        val scene = uiScene(layout.width, layout.height, Density(layout.density)) {
            ViptvTheme(true) { App(providedController = app, manageControllerLifecycle = false) }
        }
        try { check(scene) } finally { scene.close() }
    }

    private fun save(scene: ImageComposeScene, file: File) {
        scene.render(10_000 * 16_666_667L).use { image -> file.writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes) }
    }

    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    private fun texts(scene: ImageComposeScene) = nodes(scene).map(::text)
    private fun click(scene: ImageComposeScene, label: String) {
        scene.clickWhenReady(what = "a clickable '$label'") {
            nodes(scene).lastOrNull { text(it) == label && it.config.contains(SemanticsActions.OnClick) }
        }
    }

    private class BookFiles(private var book: String?) : DownloadFiles {
        override fun size(name: String) = 1L
        override fun open(name: String, append: Boolean) = object : DownloadSink {
            override fun write(bytes: ByteArray, count: Int) = Unit
            override fun close() = Unit
        }
        override fun write(name: String, bytes: ByteArray) = Unit
        override fun read(name: String): ByteArray? = null
        override fun delete(name: String) = Unit
        override fun path(name: String) = "/memory/$name"
        override fun freeBytes() = 100L * FakeDownloads.GIB
        override fun readBook() = book
        override fun writeBook(text: String) { book = text }
    }

    private data class Layout(val width: Int, val height: Int, val density: Float = 1f)

    private companion object {
        val Phone = Layout(390, 844)
        val Desktop = Layout(1280, 800)
        val Layouts = listOf(Phone, Desktop)
        val ServerPages = listOf(Screen.Home, Screen.Discover, Screen.Movies, Screen.Search, Screen.Calendar, Screen.Live,
            Screen.Library, Screen.ContinueWatching, Screen.History, Screen.Details)
    }
}
