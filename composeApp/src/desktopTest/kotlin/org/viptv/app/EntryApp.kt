package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.skia.EncodedImageFormat
import org.viptv.app.connection.FeatureAvailability
import org.viptv.app.connection.ParentAccess
import org.viptv.app.connection.Profile
import org.viptv.app.connection.ProfileCapabilities
import org.viptv.app.connection.ProfileManagement
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedConnection
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.ServerProfile
import org.viptv.app.connection.deviceCapability
import org.viptv.app.downloads.*
import org.viptv.app.state.*
import org.viptv.app.theme.Palette
import org.viptv.app.updates.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

internal const val ENTRY_SERVER = "https://watch.example"
internal const val BUILT_IN_FEED = "https://releases.example/latest/update.json"

internal class EntryApp(saved: Boolean = false, network: DownloadNetwork? = null, val build: BuildFeeds = BuildFeeds(builtIn = BUILT_IN_FEED)) : AutoCloseable {
    val clock = ControllerClock()
    private val fixture = LocalSetupFixture()
    val database get() = fixture.path
    var answer: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { throw IOException("no route to host") }
    var storeAnswers: suspend () -> Unit = {}
    @Volatile var localFailure: Exception? = null
    private val movie = Card(MediaIdentity("tt1", "movie", emptyList()), provider_id = "catalog", title = "Movie", badges = emptyList())
    private val downloads = network?.let {
        val record = DownloadRecord(downloadId("1", movie), "1", movie, "Movie", DownloadState.Completed, bytesDone = 10, bytesTotal = 10,
            url = "https://cdn.example/1", addedAtMillis = 1)
        DownloadEngine(StoredFiles(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(record)))),
            clock.server { request -> answer(request) }, MutableStateFlow(it), clock.scope)
    }
    val controller = ApplicationController(clock.scope, EntryStore(if (saved) SavedRemoteSession(ENTRY_SERVER, "r1") else null) { storeAnswers() },
        localFactory = { localFailure?.let { throw it }; clock.waitingFor(fixture.local) }, startupRetryDelays = emptyList(),
        remoteFactory = { origin, storage ->
            RemoteConnection(origin, storage, clock.server { request -> answer(request) }, browserMode = false)
        }, downloads = downloads).also { it.capability = { clock.away { deviceCapability() } } }
    val state get() = controller.state.value
    val feeds get() = controller.updateFeeds(build)

    fun launch() { controller.restore(database); clock.settle() }
    fun signIn(address: String = ENTRY_SERVER) { controller.connect(address, "viewer", "password"); clock.settle() }
    fun serverIsBack(only: String? = null) {
        answer = { request -> if (only == null || only == "https://${request.url.host}") signedIn(request) else throw IOException("no route to host") }
    }
    fun serverRefusesThisApp() {
        answer = { respond("""{"error":"Update","error_code":"client_update_required"}""", HttpStatusCode.Conflict, json) }
    }

    override fun close() {
        controller.disconnect()
        clock.close()
        fixture.close(fixture.controller())
    }

    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val available = FeatureAvailability("Available")
    private val ownProfile = ProfileManagement(listOf(ServerProfile("1", "Viewer", kids = false)),
        ProfileCapabilities(available, available, available, available, available, available), ParentAccess(pin_configured = false, unlocked = true, restricted = false))

    private fun MockRequestHandleScope.signedIn(request: HttpRequestData) = when (request.url.encodedPath) {
        "/api/auth/device/login", "/api/auth/device/refresh" ->
            respond("""{"access_token":"a1","refresh_token":"r1","session_id":"s1"}""", HttpStatusCode.OK, json)
        "/api/bootstrap" -> respond("""{"identity":{"profile_id":"1"},"profile_management":${Json.encodeToString(ownProfile)},"home":null}""", HttpStatusCode.OK, json)
        "/api/auth/device/code" -> respond("""{"device_code":"d1","user_code":"ABCD-0001","verification_uri":"$ENTRY_SERVER/device",""" +
            """"verification_uri_complete":"$ENTRY_SERVER/device?code=ABCD-0001","expires_in":600,"interval":5}""", HttpStatusCode.OK, json)
        "/api/auth/device/token" -> respond("""{"error":"authorization_pending"}""", HttpStatusCode.BadRequest, json)
        else -> respond("{}", HttpStatusCode.OK, json)
    }

    private class EntryStore(var saved: SavedRemoteSession?, private val answers: suspend () -> Unit) : RemoteSessionStore {
        private var local = false
        override suspend fun savedConnection(): SavedConnection {
            val session = read()
            return if (local) SavedConnection.Local else session?.let { SavedConnection.Remote(it) } ?: SavedConnection.None
        }
        override suspend fun read(): SavedRemoteSession? { answers(); return saved }
        override suspend fun lastProfile() = saved?.let { Profile("1", "Viewer", null) }
        override suspend fun save(session: SavedRemoteSession) { saved = session }
        override suspend fun rememberLocalConnection() { saved = null; local = true }
        override suspend fun clear() { saved = null; local = false }
    }

    private class StoredFiles(private val book: String) : DownloadFiles {
        override fun size(name: String) = 10L
        override fun open(name: String, append: Boolean) = error("nothing is downloaded")
        override fun write(name: String, bytes: ByteArray) = Unit
        override fun read(name: String): ByteArray? = null
        override fun delete(name: String) = Unit
        override fun path(name: String) = "/memory/$name"
        override fun freeBytes() = 100L * FakeDownloads.GIB
        override fun readBook() = book
        override fun writeBook(text: String) = Unit
    }
}

internal enum class EntryLayout(val width: Int, val height: Int, val density: Float = 1f, val television: Boolean = false, val desktop: Boolean = false) {
    Phone(390, 844, 2f), Tablet(834, 1112), Desktop(1280, 800, desktop = true), Tv(960, 540, 2f, television = true)
}

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
internal class EntryScene(val app: EntryApp, val layout: EntryLayout, images: DeterministicImageLoaderRule) : AutoCloseable {
    init { requireUiThread() }
    val platform = FakeUpdatePlatform(feedJson(1300))
    val updater = AppUpdater(platform, app.clock.scope) { app.feeds }
    private var focus: FocusManager? = null
    private var systemBack: (() -> Unit)? = null
    private var frame = 0L
    private val scene = uiScene((layout.width * layout.density).toInt(), (layout.height * layout.density).toInt(), Density(layout.density)) {
        focus = LocalFocusManager.current
        val state by app.controller.state.collectAsState()
        val updates by updater.state.collectAsState()
        Box(Modifier.fillMaxSize().background(Palette.background)) {
            AppWithUpdates(updater, layout.television, promptAllowed = state.let { app.controller.updatePromptAllowed(updates.asked) }) {
                App(television = layout.television, desktopChrome = layout.desktop, localDatabase = app.database,
                    providedController = app.controller, manageControllerLifecycle = false, entryBackChanged = { systemBack = it })
            }
        }
    }

    fun feedOf(url: String, answer: () -> String) { platform.answers[url] = answer }
    fun frames(count: Int = 8) = repeat(count) { app.clock.settle(); scene.renderFrame(frame++ * FRAME_NANOS) }

    fun until(what: String, step: Int = 2, condition: () -> Boolean) {
        val end = app.clock.now + 30.seconds
        while (true) {
            frames(step)
            if (condition()) return
            check(app.clock.now < end) { "$layout: timed out waiting for $what: ${texts()}" }
            app.clock.pass(FRAME * 4)
        }
    }

    private fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
    private fun label(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).distinct().joinToString(" ")
    fun texts() = nodes().map(::label).filter { it.isNotBlank() }.distinct()
    fun count(text: String) = nodes().count { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text in it.text } }
    fun text(text: String) = nodes().last { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text in it.text } }
    fun shows(text: String) = nodes().any { text in label(it) }
    fun control(name: String) = nodes().lastOrNull { it.config.contains(SemanticsActions.OnClick) && label(it) == name }
    fun offers(name: String) = control(name)?.config?.contains(SemanticsProperties.Disabled) == false
    fun inside(node: SemanticsNode) = node.boundsInWindow.let { it.width > 1 && it.height > 1 && it.left >= 0 && it.top >= 0 &&
        it.right <= layout.width * layout.density && it.bottom <= layout.height * layout.density }
    fun focused() = nodes().lastOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let(::label)

    fun press(name: String) {
        val target = checkNotNull(control(name)) { "$layout: no control '$name' among ${texts()}" }
        check(!target.config.contains(SemanticsProperties.Disabled)) { "$layout: '$name' can't be pressed" }
        target.config[SemanticsActions.OnClick].action!!.invoke()
        frames()
    }

    fun back() { checkNotNull(systemBack) { "$layout: Back leaves the app: ${texts()}" }(); frames() }

    fun type(text: String) {
        fun field() = nodes().first { it.config.contains(SemanticsActions.SetText) }
        field().config[SemanticsActions.OnClick].action!!.invoke()
        frames()
        field().config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text))
        frames()
    }
    fun typed(text: String) = nodes().any { it.config.getOrNull(SemanticsProperties.EditableText)?.text == text }

    fun key(key: Key) {
        val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        val direction = when (key) {
            Key.DirectionUp -> FocusDirection.Up; Key.DirectionDown -> FocusDirection.Down
            Key.DirectionLeft -> FocusDirection.Left; Key.DirectionRight -> FocusDirection.Right
            else -> null
        }
        if (!consumed && direction != null) requireNotNull(focus).moveFocus(direction)
        frames(4)
    }

    fun capture(name: String) {
        val folder = System.getenv("VIPTV_UPDATE_CAPTURE_DIR") ?: return
        frames(40)
        File(folder).mkdirs()
        scene.render(frame++ * FRAME_NANOS).use { File(folder, "${layout.name.lowercase()}-$name.png").writeBytes(it.encodeToData(EncodedImageFormat.PNG)!!.bytes) }
    }

    override fun close() {
        scene.close()
        app.close()
    }
}
