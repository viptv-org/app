package org.viptv.app

import androidx.compose.runtime.CompositionLocalProvider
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
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodedPath
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.viptv.app.connection.DiscoveryCatalog
import org.viptv.app.connection.DiscoveryControls
import org.viptv.app.connection.FeatureAvailability
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.deviceCapability
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.accept
import org.viptv.app.state.navigateBack
import org.viptv.app.theme.LocalTvTextScale
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CatalogPage
import org.viptv.engine.wire.Choice
import org.viptv.engine.wire.ControlKind
import org.viptv.engine.wire.HomeBrowseAction
import org.viptv.engine.wire.HomeBrowseTarget
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.QueryControl
import org.viptv.engine.wire.QueryValue
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal class RetryServer(private val addons: List<Long> = listOf(7L)) {
    val asked = EngineRequests<String>()
    var failing: (asked: String) -> Boolean = { false }
    var hold: CompletableDeferred<Unit>? = null
    var discovery = "Available"
    var size = 24

    private val names = mapOf("movie" to "Harbor Lights", "series" to "Quiet Orbit", "anime" to "Paper Lantern")

    fun card(type: String, index: Int) = Card(MediaIdentity("$type-$index", type, emptyList()), provider_id = "addon:7",
        title = "${names.getValue(type)} ${index + 1}", subtitle = if (type == "movie") "Movie" else "Series", badges = emptyList())

    fun title(type: String) = "${names.getValue(type)} 1"

    fun home() = HomeSnapshot(Scope("viptv:remote", "account", "1", 1), 1, rows = addons.map { addon ->
        HomeRow(id = "addon:$addon:movie:popular", title = "Popular", provider_id = "addon:$addon", state = RowState.READY, next_cursor = "12",
            browse = HomeBrowseAction(HomeBrowseTarget.DISCOVER, mapOf("type" to "movie", "catalog" to "popular", "addon_id" to "$addon").map { (id, value) -> QueryValue(id, listOf(value)) }),
            cards = List(12) { card("movie", it) })
    }, complete = true, featured = emptyList())

    private fun controls(type: String) = FeatureAvailability("Available").let { available ->
        DiscoveryControls("stremio", names.keys.toList(), emptyList(), addons.map { addon ->
            DiscoveryCatalog("popular", "Popular", type, "addon:$addon", addon,
                listOf(QueryControl("genre", "Genre", ControlKind.SINGLECHOICE, false, listOf("Comedy", "Drama").map { Choice(it, it) })), "Add-on $addon")
        }, discovery = FeatureAvailability(discovery, "Browsing is not set up yet.".takeIf { discovery != "Available" }),
            search = available, filters = available, calendar = available)
    }

    private fun bootstrap() = Json.encodeToString(buildJsonObject {
        put("contract_version", 3)
        putJsonObject("identity") {
            put("account_id", "1"); put("profile_id", "1")
            putJsonArray("profiles") { add(buildJsonObject { put("id", "1"); put("name", "Preview") }) }
        }
        put("home", Json.encodeToJsonElement(home()))
        putJsonObject("library") { putJsonArray("cards") {}; put("complete", true) }
        putJsonObject("preferences") {}
    })

    suspend fun answer(scope: MockRequestHandleScope, request: HttpRequestData) = with(scope) {
        val path = request.url.encodedPath
        val query = request.url.parameters
        val ask = "${request.method.value} $path" + query.entries().sortedBy { it.key }.joinToString("&", prefix = "?") { "${it.key}=${it.value.first()}" }
        asked += ask
        hold?.await()
        when {
            failing(ask) -> json("""{"error":"The server did not answer."}""", HttpStatusCode.BadGateway)
            path == "/api/bootstrap" -> json(bootstrap())
            path == "/api/discovery-controls" -> json(Json.encodeToString(controls(query["type"]!!)))
            path.endsWith("/browse") -> json(browse(query["type"]!!))
            path == "/api/discover" -> {
                val from = query["skip"]!!.toInt()
                val type = query["type"]!!
                val end = from + 24
                json(Json.encodeToString(CatalogPage(cards = (from until minOf(end, size)).map { card(type, it) },
                    next_cursor = "$end".takeIf { end < size }, complete = end >= size)))
            }
            else -> json("""{"error":"The server did not answer."}""", HttpStatusCode.NotFound)
        }
    }

    private fun browse(type: String) = Json.encodeToString(buildJsonObject {
        put("controls", Json.encodeToJsonElement(controls(type)))
        put("cards", Json.encodeToJsonElement(List(24) { card(type, it) }))
        put("complete", true)
    })

    private fun MockRequestHandleScope.json(text: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))
}

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
internal class RetryApp(val surface: TestSurface, @Suppress("UNUSED_PARAMETER") images: DeterministicImageLoaderRule,
    val server: RetryServer = RetryServer(), v4: Boolean = false, density: Float = surface.density) : AutoCloseable {
    val clock = ControllerClock()
    private val remote = RemoteConnection("https://watch.example", NoSession, clock.server { server.answer(this, it) }, browserMode = false)
    val controller = ApplicationController(clock.scope, NoSession)
    val state get() = controller.state.value
    private var frame = 0L
    private var pageBack: (() -> Unit)? = null
    private var focusManager: FocusManager? = null
    val scene: ImageComposeScene

    init {
        requireUiThread()
        controller.capability = { clock.away { deviceCapability() } }
        val boot = clock.act { remote.bootstrap() }
        remote.v4Supported = v4
        controller.connection = remote
        controller.accept(boot)
        clock.settle()
        scene = uiScene((surface.widthDp * density).toInt(), (surface.heightDp * density).toInt(), Density(density, surface.fontScale)) {
            focusManager = LocalFocusManager.current
            CompositionLocalProvider(LocalTvTextScale provides surface.tvTextScale) {
                App(television = surface.television, browser = surface.browser, desktopChrome = surface.desktop,
                    providedController = controller, manageControllerLifecycle = false, entryBackChanged = { pageBack = it })
            }
        }
    }

    fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
    fun label(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).distinct().joinToString(" ")
    fun labels() = nodes().map(::label).filter(String::isNotBlank)
    fun focused() = nodes().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.map(::label)
    fun shows(text: String) = labels().any { it.contains(text) }

    fun frames(count: Int = 1) = repeat(count) {
        pumpSceneEvents()
        scene.renderFrame(frame++ * FRAME)
    }

    fun until(what: String, condition: () -> Boolean) {
        var waited = Duration.ZERO
        while (true) {
            frames(2)
            if (condition()) return
            check(waited < WAIT_TIMEOUT) {
                "timed out waiting for $what on $surface (screen ${state.screen}, busy ${state.busy}, error ${state.error}, focus ${focused()}, " +
                    "asked ${server.asked.snapshot().takeLast(6)}, shown ${labels().take(40)})"
            }
            clock.pass(16.milliseconds)
            waited += 16.milliseconds
        }
    }

    fun retry(): SemanticsNode? = nodes().firstOrNull { node ->
        val click = node.config.getOrNull(SemanticsActions.OnClick) ?: return@firstOrNull false
        !node.config.contains(SemanticsProperties.Disabled) && (label(node) in RETRIES || click.label in RETRIES)
    }

    fun loading() = nodes().any { it.config.contains(SemanticsProperties.ProgressBarRangeInfo) || label(it).startsWith("Loading") }

    fun press(times: Int = 1, between: () -> Unit = {}) {
        val button = checkNotNull(retry()) { "no Try again on $surface: ${labels()}" }
        repeat(times) { index ->
            if (index > 0) between()
            if (surface.television) key(Key.Enter) else button.config[SemanticsActions.OnClick].action!!.invoke()
        }
    }

    fun reachRetry() {
        if (!surface.television) return
        repeat(2) { focus(checkNotNull(retry())) }
        check(retry()?.config?.getOrNull(SemanticsProperties.Focused) == true) { "the remote cannot reach Try again on $surface, it is on ${focused()}" }
    }

    fun focus(node: SemanticsNode) {
        node.config.getOrNull(SemanticsActions.RequestFocus)?.action?.invoke()
        frames(4)
    }

    fun choose(name: String) {
        fun named() = nodes().firstOrNull { it.config.contains(SemanticsActions.RequestFocus) && label(it) == name }
        until(name) { named() != null }
        focus(named()!!)
        check(focused() == listOf(name)) { "the remote cannot reach $name on $surface, it is on ${focused()}" }
        key(Key.Enter)
    }

    fun back() = pageBack?.invoke() ?: controller.navigateBack()

    fun key(key: Key) {
        val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        val direction = when (key) {
            Key.DirectionUp -> FocusDirection.Up; Key.DirectionDown -> FocusDirection.Down
            Key.DirectionLeft -> FocusDirection.Left; Key.DirectionRight -> FocusDirection.Right
            else -> null
        }
        if (!consumed && direction != null) requireNotNull(focusManager).moveFocus(direction)
    }

    fun scrollToEnd() {
        val list = nodes().filter { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) && it.config.contains(SemanticsActions.ScrollBy) }
            .maxBy { it.boundsInRoot.width * it.boundsInRoot.height }
        list.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 100_000f)
        frames(4)
    }

    fun held(block: () -> Unit) {
        val answer = CompletableDeferred<Unit>()
        server.hold = answer
        try { block() } finally { server.hold = null; answer.complete(Unit) }
    }

    fun capture(name: String) = scene.capture("VIPTV_RETRY_RENDERS", surface, name, frame * FRAME)

    override fun close() {
        scene.close(); controller.job?.cancel(); clock.close(); remote.close()
    }

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private companion object {
        const val FRAME = 16_666_667L
        val RETRIES = setOf("Try again", "Retry", "Retry settings", "Retry account", "Retry the household PIN", "Retry parental controls")
    }
}
