package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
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
import androidx.compose.ui.unit.Density
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.compose.LocalPlatformContext
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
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
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.*
import org.viptv.engine.wire.CatalogPage
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal class CatalogList(val addon: Long, val type: String, val catalog: String, val title: String, val size: Int) {
    val row = "addon:$addon:$type:$catalog"
}

private const val HOME_TITLES = 12
private const val PAGE_TITLES = 24

internal class CatalogServer(private val lists: List<CatalogList>, private val cursors: Boolean = true) {
    val pages = EngineRequests<String>()
    var hold: CompletableDeferred<Unit>? = null
    var failing: (skip: Int) -> Boolean = { false }
    var inserted = 0
    var hero: Card? = null

    private fun card(list: CatalogList, index: Int) = Card(MediaIdentity("${list.addon}-${list.catalog}-$index", list.type, emptyList()),
        provider_id = "addon:${list.addon}", title = if (index < 0) "${list.title} Arrival ${-index}" else "${list.title} ${index + 1}",
        badges = emptyList())

    private fun cards(list: CatalogList, from: Int, count: Int) =
        (from - inserted until list.size).take(count).map { card(list, it) }

    private fun query(list: CatalogList) = listOf(QueryValue("type", listOf(list.type)), QueryValue("catalog", listOf(list.catalog)),
        QueryValue("addon_id", listOf("${list.addon}")))

    private fun home() = HomeSnapshot(Scope("viptv:remote", "account", "1", 1), 1, rows = lists.map { list ->
        HomeRow(browse = HomeBrowseAction(HomeBrowseTarget.DISCOVER, query(list)), id = list.row, title = list.title,
            provider_id = "addon:${list.addon}", state = RowState.READY, cards = cards(list, 0, HOME_TITLES),
            next_cursor = "$HOME_TITLES".takeIf { cursors && HOME_TITLES < list.size + inserted })
    }, complete = true, featured = listOfNotNull(hero))

    private val genres = listOf("Adventure", "Comedy", "Drama", "Mystery").map { Choice(it, it) }

    private fun controls(type: String) = FeatureAvailability("Available").let { available ->
        DiscoveryControls("stremio", listOf("movie", "series"), emptyList(), lists.filter { it.type == type }.map { list ->
            DiscoveryCatalog(list.catalog, list.title, list.type, "addon:${list.addon}", list.addon,
                listOf(QueryControl("genre", "Genre", ControlKind.SINGLECHOICE, false, genres)), "Add-on ${list.addon}", list.title)
        }, discovery = available, search = available, filters = available, calendar = available)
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
        putJsonObject("revisions") {
            for (key in listOf("library", "configuration", "addons", "policy", "preferences", "profiles", "home")) put(key, "1")
        }
    })

    suspend fun answer(scope: MockRequestHandleScope, request: HttpRequestData) = with(scope) {
        val parameters = request.url.parameters
        when (request.url.encodedPath) {
            "/api/bootstrap" -> json(bootstrap())
            "/api/discovery-controls" -> {
                hold?.await()
                json(Json.encodeToString(controls(parameters["type"]!!)))
            }
            "/api/discover" -> {
                hold?.await()
                val skip = parameters["skip"]!!.toInt()
                pages += "${parameters["addon_id"]}:${parameters["type"]}:${parameters["catalog"]}@$skip"
                val list = lists.first { it.catalog == parameters["catalog"] && it.type == parameters["type"] &&
                    (parameters["addon_id"] == null || "${it.addon}" == parameters["addon_id"]) }
                if (failing(skip)) json("""{"error":"The add-on did not answer."}""", HttpStatusCode.BadGateway)
                else {
                    val end = skip + PAGE_TITLES
                    val more = end < list.size + inserted
                    json(Json.encodeToString(CatalogPage(cards = cards(list, skip, PAGE_TITLES),
                        next_cursor = "$end".takeIf { more }, complete = !more)))
                }
            }
            else -> json("""{"error":"not in this fixture"}""", HttpStatusCode.NotFound)
        }
    }

    private fun MockRequestHandleScope.json(text: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))
}

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class, DelicateCoilApi::class)
internal class CatalogHomeApp(images: DeterministicImageLoaderRule, val server: CatalogServer, width: Int = 390, height: Int = 844,
    television: Boolean = false, desktopChrome: Boolean = false, browser: Boolean = false) : AutoCloseable {
    val clock = ControllerClock()
    private val remote = RemoteConnection("https://watch.example", NoSession, clock.server { server.answer(this, it) }, browserMode = false)
    val controller = ApplicationController(clock.scope, NoSession)
    val state get() = controller.state.value
    private var previousLoader: ImageLoader? = null
    private var appLoader: ImageLoader? = null
    private var focusManager: FocusManager? = null
    private var frame = 0L
    private val scene: ImageComposeScene

    init {
        requireUiThread()
        controller.capability = { clock.away { deviceCapability() } }
        val boot = clock.act { remote.bootstrap() }
        controller.connection = remote
        controller.accept(boot)
        clock.settle()
        scene = uiScene(width, height, Density(1f)) {
            val context = LocalPlatformContext.current
            remember { previousLoader = SingletonImageLoader.get(context); SingletonImageLoader.reset() }
            focusManager = LocalFocusManager.current
            Box(Modifier.fillMaxSize().background(Palette.background)) {
                App(television = television, browser = browser, desktopChrome = desktopChrome, providedController = controller,
                    manageControllerLifecycle = false)
            }
            appLoader = SingletonImageLoader.get(context)
        }
    }

    fun row(list: CatalogList) = state.home!!.rows.single { it.id == list.row }
    fun titles(list: CatalogList) = row(list).cards.map { it.title }
    fun frames(count: Int = 10) = repeat(count) { scene.renderFrame(frame++ * 16_666_667L) }
    fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
    fun label(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).distinct().joinToString(" ")
    fun shown(text: String) = nodes().any { it.config.contains(SemanticsActions.OnClick) && label(it).contains(text) }
    fun focused() = nodes().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.map(::label)

    fun until(what: String, condition: () -> Boolean) {
        var waited = Duration.ZERO
        while (true) {
            frames(2)
            if (condition()) return
            check(waited < WAIT_TIMEOUT) { "timed out waiting for $what (focus: ${focused()}, screen: ${state.screen}, error: ${state.error})" }
            clock.pass(16.milliseconds)
            waited += 16.milliseconds
        }
    }

    fun press(key: Key, frames: Int = 6) {
        val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        val direction = when (key) {
            Key.DirectionUp -> FocusDirection.Up; Key.DirectionDown -> FocusDirection.Down
            Key.DirectionLeft -> FocusDirection.Left; Key.DirectionRight -> FocusDirection.Right
            else -> null
        }
        if (!consumed && direction != null) requireNotNull(focusManager).moveFocus(direction)
        frames(frames)
    }

    fun headingLinks() = nodes().filter { it.config.contains(SemanticsActions.OnClick) && label(it) == "See all" }
        .sortedBy { it.boundsInRoot.top }.map { it.config[SemanticsActions.OnClick].action!! }

    private fun rowNode(list: CatalogList): SemanticsNode {
        val heading = nodes().filter { label(it) == list.title }.minOf { it.boundsInRoot.top }
        return nodes().filter { it.config.contains(SemanticsProperties.HorizontalScrollAxisRange) && it.boundsInRoot.top >= heading }
            .minBy { it.boundsInRoot.top }
    }

    fun scrollToEnd(list: CatalogList) {
        rowNode(list).config[SemanticsActions.ScrollBy].action!!.invoke(100_000f, 0f)
        frames(4)
    }

    override fun close() {
        scene.close(); controller.job?.cancel(); clock.close(); remote.close()
        appLoader?.shutdown(); previousLoader?.let { SingletonImageLoader.setUnsafe(it) }
    }

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
}
