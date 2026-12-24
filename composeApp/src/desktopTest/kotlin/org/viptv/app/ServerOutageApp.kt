package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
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
import org.viptv.app.downloads.DOWNLOAD_PROBE_VERSION
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadSink
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.downloadId
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.MutationPhase
import org.viptv.app.state.Screen
import org.viptv.app.state.currentProfile
import org.viptv.app.state.disconnect
import org.viptv.app.state.navigateSystemBack
import org.viptv.app.state.systemBackStaysInApp
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import java.io.File
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal const val OLD_SERVER = "https://old.example"
internal const val NEW_SERVER = "https://new.example"
internal const val TYPO_SERVER = "https://typo.example"

internal enum class Outage { NoNetwork, Unreachable, NoAnswer, ServerError, BadGateway, WrongCertificate, NotViptv, SessionEnded, Gone }

internal enum class WalkLayout(val width: Int, val height: Int, val television: Boolean = false, val desktop: Boolean = false) {
    Phone(390, 844), Tablet(834, 1112), Desktop(1280, 800, desktop = true), Tv(960, 540, television = true);
    val touch get() = !television && !desktop
}

internal class OutageStore : RemoteSessionStore {
    var saved: SavedRemoteSession? = null
    var local = false
    var last: Profile? = null
    var kidsLast: Boolean? = null
    override suspend fun savedConnection(): SavedConnection = when {
        local -> SavedConnection.Local
        else -> saved?.let { SavedConnection.Remote(it) } ?: SavedConnection.None
    }
    override suspend fun read(): SavedRemoteSession? = saved
    override suspend fun save(session: SavedRemoteSession) { local = false; saved = session }
    override suspend fun rememberLocalConnection() { saved = null; local = true }
    override suspend fun clear() { saved = null; local = false; last = null }
    override suspend fun lastProfile() = last
    override suspend fun saveLastProfile(profile: Profile) { last = profile }
    override suspend fun kidsProfileLast() = kidsLast
    override suspend fun saveKidsProfileLast(kids: Boolean) { kidsLast = kids }
}

internal class OutageServers {
    var outage: Outage? = null
    var newOutage: Outage? = null
    var oldProfile: String? = "p1"
    var kids = false
    var firstProfile = false
    var approves = false
    val requests = EngineRequests<String>()
    private val closing = CompletableDeferred<Unit>()
    private var turn = 0
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val html = headersOf(HttpHeaders.ContentType, "text/html")

    fun close() { closing.complete(Unit) }

    suspend fun answer(scope: MockRequestHandleScope, request: HttpRequestData) = with(scope) {
        val host = request.url.host
        requests += "$host ${request.url.encodedPath}"
        if (host == "typo.example") throw UnknownHostException(host)
        when (outage.takeIf { host == "old.example" || it == Outage.NoNetwork } ?: newOutage.takeIf { host == "new.example" }) {
            null -> healthy(request)
            Outage.NoNetwork -> throw NoRouteToHostException("Network is unreachable")
            Outage.Unreachable -> throw ConnectException("Connection refused")
            Outage.NoAnswer -> { closing.await(); throw ConnectException("Connection closed") }
            Outage.Gone -> throw UnknownHostException(host)
            Outage.WrongCertificate -> throw SSLHandshakeException("No subject alternative DNS name matching $host found")
            Outage.ServerError -> respond("{}", HttpStatusCode.InternalServerError, json)
            Outage.BadGateway -> respond("<html>Bad gateway</html>", HttpStatusCode.BadGateway, html)
            Outage.NotViptv -> respond("<html>Welcome to nginx</html>", HttpStatusCode.OK, html)
            Outage.SessionEnded -> if (request.url.encodedPath == "/api/health") respond("{}", HttpStatusCode.OK, json)
                else respond("{}", HttpStatusCode.Unauthorized, json)
        }
    }

    private fun MockRequestHandleScope.healthy(request: HttpRequestData) = when (request.url.encodedPath) {
        "/api/auth/device/login", "/api/auth/device/refresh" -> respond(tokens(request.url.host).toString(), HttpStatusCode.OK, json)
        "/api/auth/device/register" -> respond(Json.encodeToString(buildJsonObject {
            tokens(request.url.host).forEach { (key, value) -> put(key, value) }
            put("recovery_code", "ABCD-EFGH-JKLM")
        }), HttpStatusCode.OK, json)
        "/api/auth/device/code" -> respond("""{"device_code":"secret","user_code":"ABCD-1234","verification_uri":"https://${request.url.host}/device","verification_uri_complete":"https://${request.url.host}/device?code=ABCD-1234","expires_in":600,"interval":1}""",
            HttpStatusCode.OK, json)
        "/api/auth/device/token" -> if (approves) respond(tokens(request.url.host).toString(), HttpStatusCode.OK, json)
            else respond("""{"error":"authorization_pending"}""", HttpStatusCode.BadRequest, json)
        "/api/bootstrap" -> respond(bootstrap(request.url.host), HttpStatusCode.OK, json)
        "/api/health", "/api/auth/logout", "/api/auth/profile" -> respond("{}", HttpStatusCode.OK, json)
        else -> respond("""{"error":"not in this fixture"}""", HttpStatusCode.NotFound, json)
    }

    private fun tokens(host: String) = buildJsonObject {
        turn++
        put("access_token", "access-$turn"); put("refresh_token", "refresh-$turn"); put("session_id", "family-$host")
    }

    private fun bootstrap(host: String): String {
        val old = host == "old.example"
        val selected = if (old) oldProfile else "n1"
        val available = FeatureAvailability("Available")
        val profiles = if (old) listOf(ServerProfile("p1", "Alex", is_primary = true), ServerProfile("p2", "Sam", locked = true),
            ServerProfile("p3", "Robin", kids = true, max_age = 7)) else listOf(ServerProfile("n1", "Alex", is_primary = true))
        val management = ProfileManagement(profiles, ProfileCapabilities(available, available, available, available, available, available),
            ParentAccess(pin_configured = kids, unlocked = !kids, restricted = kids))
        return Json.encodeToString(buildJsonObject {
            putJsonObject("identity") {
                put("account_id", "1"); put("profile_id", selected)
                putJsonArray("profiles") {}
                if (old && firstProfile) put("profile_setup_required", true)
            }
            put("profile_management", Json.encodeToJsonElement(management))
            if (selected != null) put("home", Json.encodeToJsonElement(home(selected)))
            putJsonObject("library") { putJsonArray("cards") {}; put("complete", true) }
            putJsonObject("preferences") {}
        })
    }

    private fun home(profile: String) = HomeSnapshot(Scope("viptv:remote", "account", profile, 1), 1,
        rows = listOf("Popular", "New this week").map { title ->
            HomeRow(id = title, title = title, provider_id = "addon:1", state = RowState.READY, cards = (1..6).map {
                Card(MediaIdentity("$title-$it", "movie", emptyList()), provider_id = "addon:1", title = "$title $it", badges = emptyList())
            })
        }, complete = true)
}

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
internal class ServerOutageApp(val layout: WalkLayout, images: DeterministicImageLoaderRule, downloaded: Boolean = false, density: Float = 1f,
    val store: OutageStore = OutageStore()) : AutoCloseable {
    init { requireUiThread() }

    val clock = ControllerClock()
    val servers = OutageServers()
    val network = MutableStateFlow(DownloadNetwork.Unmetered)
    val alex = Profile("p1", "Alex", null, kids = false)
    val records = if (!downloaded) emptyList() else FakeDownloads.episode(1, 1).let { episode ->
        listOf(DownloadRecord(downloadId(alex.id, episode), alex.id, episode, "Severance", DownloadState.Completed, 1, 1,
            addedAtMillis = FakeDownloads.NOW, probeVersion = DOWNLOAD_PROBE_VERSION))
    }
    val files = MemoryFiles(Json.encodeToString(DownloadBook(records)))
    val engine = if (!layout.touch) null else DownloadEngine(files,
        HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) }), network, clock.scope, clock = { FakeDownloads.NOW })
    val controller = ApplicationController(clock.scope, store, downloads = engine, startupRetryDelays = emptyList(),
        remoteFactory = { origin, storage -> RemoteConnection(origin, storage, clock.server { servers.answer(this, it) }, browserMode = false) },
        localFactory = { error("this device's own engine did not open") })
    val state get() = controller.state.value
    val waiting get() = state.busy || state.mutations.entries.values.any { it.phase == MutationPhase.Running }
    var systemBack: (() -> Unit)? = null
        private set
    private var focusManager: FocusManager? = null
    private var time = 0L
    private var drawing by mutableStateOf(false)
    private val view = Rect(0f, 0f, layout.width * density, layout.height * density)
    private val scene = uiScene(view.width.toInt(), view.height.toInt(), Density(density)) {
        focusManager = LocalFocusManager.current
        Box(Modifier.fillMaxSize().drawWithContent { if (drawing) drawContent() }.background(Palette.background)) {
            App(television = layout.television, desktopChrome = layout.desktop, localDatabase = "/memory/local.sqlite",
                providedController = controller, manageControllerLifecycle = false, entryBackChanged = { systemBack = it })
        }
    }

    fun lose(outage: Outage) {
        servers.outage = outage
        network.value = if (outage == Outage.NoNetwork) DownloadNetwork.None else DownloadNetwork.Unmetered
    }

    fun frames(count: Int = 6, step: Long = FRAME_NANOS) = repeat(count) { clock.settle(); scene.renderFrame(time); time += step }
    fun wait(time: Duration) { clock.pass(time); frames() }

    fun until(what: String, condition: () -> Boolean) {
        val end = clock.now + 30.seconds
        while (true) {
            frames(2)
            if (condition()) return
            check(clock.now < end) { "$layout: timed out waiting for $what on ${place()}: ${texts()}" }
            clock.pass(STEP)
        }
    }

    fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
    fun label(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).distinct().joinToString(" ")
    fun texts() = nodes().map(::label).filter { it.isNotBlank() }.distinct()
    fun shows(text: String) = nodes().any { text in label(it) }
    fun focused(): SemanticsNode? = nodes().lastOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
    fun place() = when {
        state.starting || state.startupRetryable && state.screen == Screen.Connect -> "Startup"
        else -> state.screen.name
    } + " as ${state.currentProfile?.name ?: "nobody"}"

    fun sign(name: String): SemanticsNode? {
        val signs = nodes().filter { it.config.contains(SemanticsActions.OnClick) && !it.config.contains(SemanticsProperties.Disabled) }
        return signs.lastOrNull { node -> label(node).let { it == name || it.startsWith("$name ") } } ?: checkbox(name, signs)
    }

    private fun checkbox(name: String, signs: List<SemanticsNode>): SemanticsNode? {
        val title = nodes().lastOrNull { label(it) == name }?.boundsInWindow ?: return null
        return signs.lastOrNull { it.config.contains(SemanticsProperties.ToggleableState) && it.boundsInWindow.center.y in title.top..title.bottom }
    }

    private fun isAt(name: String): Boolean {
        val target = sign(name) ?: return false
        val here = focused() ?: return false
        return here.id == target.id || layer(here) == layer(target) && label(here).let { it == name || it.startsWith("$name ") }
    }

    private fun layer(node: SemanticsNode) = scene.semanticsOwners.indexOfFirst { owner -> owner.getAllSemanticsNodes(true).any { it.id == node.id } }

    fun press(name: String): Boolean {
        val reached = when {
            layout.television -> remoteTo(name)
            layout.desktop -> tabTo(name)
            else -> return touch(name)
        }
        if (reached) key(Key.Enter)
        return reached
    }

    fun reaches(name: String) = if (layout.television) remoteTo(name) else tabTo(name)

    fun pressForOneFrame(name: String) {
        if (layout.touch) {
            val at = checkNotNull(sign(name)) { "$layout: no '$name' on ${place()}: ${texts()}" }.boundsInWindow.center
            scene.sendPointerEvent(PointerEventType.Press, at, type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Release, at, type = PointerType.Touch)
        } else {
            scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyUp))
        }
        frames(1)
    }

    fun type(field: String, value: String) {
        val target = checkNotNull(field(field)) {
            "$layout: no field '$field' on ${place()}: ${texts()}"
        }
        target.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value))
        frames(2)
    }

    fun field(name: String): SemanticsNode? {
        val fields = nodes().filter { it.config.contains(SemanticsActions.SetText) }
        fields.lastOrNull { label(it).startsWith(name) }?.let { return it }
        val title = nodes().lastOrNull { !it.config.contains(SemanticsActions.OnClick) && label(it) == name }?.boundsInWindow ?: return null
        return fields.filter { it.boundsInWindow.top >= title.bottom - 1 }.minByOrNull { it.boundsInWindow.top }
    }

    fun goesBack() = systemBack != null || state.systemBackStaysInApp()
    fun back() { systemBack?.invoke() ?: controller.navigateSystemBack(); frames() }

    fun key(key: Key) {
        val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        val direction = when (key) {
            Key.DirectionUp -> FocusDirection.Up; Key.DirectionDown -> FocusDirection.Down
            Key.DirectionLeft -> FocusDirection.Left; Key.DirectionRight -> FocusDirection.Right
            Key.Tab -> FocusDirection.Next
            else -> null
        }
        if (!consumed && direction != null) requireNotNull(focusManager).moveFocus(direction)
        frames(4)
    }

    private fun touch(name: String): Boolean {
        repeat(SCROLLS) {
            val target = sign(name)
            if (target != null && inView(target.boundsInWindow)) {
                val at = target.boundsInWindow.center
                scene.sendPointerEvent(PointerEventType.Press, at, type = PointerType.Touch)
                scene.sendPointerEvent(PointerEventType.Release, at, type = PointerType.Touch)
                frames()
                return true
            }
            if (!scroll(down = true)) return false
        }
        return false
    }

    private fun inView(bounds: Rect) = bounds.width > 1 && bounds.height > 1 && view.contains(bounds.center)

    fun scrollsTo(name: String): Boolean {
        while (scroll(down = false)) if (sign(name) != null) return true
        while (sign(name) == null) if (!scroll(down = true)) return false
        return true
    }

    private fun scroll(down: Boolean): Boolean {
        val list = nodes().lastOrNull { node ->
            node.config.contains(SemanticsActions.ScrollBy) && node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
                ?.let { if (down) it.value() < it.maxValue() else it.value() > 0f } == true
        } ?: return false
        list.config[SemanticsActions.ScrollBy].action!!.invoke(0f, list.boundsInWindow.height * if (down) .6f else -.6f)
        frames(6, SCROLL_NANOS / 6)
        return true
    }

    private fun tabTo(name: String): Boolean {
        repeat(TAB_STOPS) {
            if (isAt(name)) return true
            key(Key.Tab)
        }
        return false
    }

    private fun remoteTo(name: String): Boolean {
        val tried = HashSet<Pair<String, Key>>()
        repeat(REMOTE_PRESSES) {
            val target = sign(name)
            val here = focused()
            val seen = here?.let(::label).orEmpty()
            if (isAt(name)) return true
            val from = here?.boundsInWindow ?: Rect.Zero
            val place = "$seen@${from.left.toInt()},${from.top.toInt()}"
            val next = directions(from, target?.boundsInWindow).firstOrNull { place to it !in tried } ?: return false
            tried += place to next
            key(next)
        }
        return false
    }

    private fun directions(from: Rect, to: Rect?): List<Key> {
        val down = to == null || to.center.y > from.center.y
        val right = to != null && to.center.x > from.center.x
        val vertical = if (down) listOf(Key.DirectionDown, Key.DirectionUp) else listOf(Key.DirectionUp, Key.DirectionDown)
        val horizontal = if (right) listOf(Key.DirectionRight, Key.DirectionLeft) else listOf(Key.DirectionLeft, Key.DirectionRight)
        val level = to != null && abs(to.center.y - from.center.y) < from.height / 2
        return if (level) listOf(horizontal[0], vertical[0], vertical[1], horizontal[1])
            else listOf(vertical[0], horizontal[0], vertical[1], horizontal[1])
    }

    fun capture(file: File) {
        file.parentFile.mkdirs()
        drawing = true
        frames(10, 4 * FRAME_NANOS)
        scene.render(time).use { image -> file.writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes) }
        time += FRAME_NANOS
        drawing = false
    }

    override fun close() {
        servers.close()
        scene.close()
        controller.disconnect()
        clock.close()
    }

    internal class MemoryFiles(private var book: String?) : DownloadFiles {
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

    private companion object {
        const val SCROLLS = 14
        // A list at its end stands still while its scroll animation runs on, and a tap then only stops the animation.
        const val SCROLL_NANOS = 660_000_000L
        const val TAB_STOPS = 70
        const val REMOTE_PRESSES = 60
        val STEP = 200.milliseconds
    }
}
