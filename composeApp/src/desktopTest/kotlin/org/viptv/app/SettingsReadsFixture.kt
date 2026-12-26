package org.viptv.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.encodedPath
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.PendingMutationUi
import org.viptv.app.connection.FeatureAvailability
import org.viptv.app.connection.ParentAccess
import org.viptv.app.connection.Profile
import org.viptv.app.connection.ProfileCapabilities
import org.viptv.app.connection.ProfileManagement
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.ServerProfile
import org.viptv.app.features.settings.SettingsRoute
import org.viptv.app.features.settings.SettingsRow
import org.viptv.app.features.settings.TvSettingsSection
import org.viptv.app.features.settings.passkeysSection
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.SettingsPage
import org.viptv.app.state.openSettingsSection
import org.viptv.app.state.retryMutation
import org.viptv.app.state.showSettingsPage
import org.viptv.app.theme.LocalTvTextScale
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertTrue

internal const val GATEWAYS = "/api/gateways"
internal const val XTREAM = "/api/iptv/connections"
internal const val SOURCES = "/api/profiles/1/source-integrations"
internal const val ADDONS = "/api/addons"
internal const val ADDON_PREVIEW = "/api/addons/preview"
internal const val ACCOUNT = "/api/auth/me"
internal const val PREFERENCES = "/api/profiles/1/preferences"
internal const val VOD_MATCHES = "/api/iptv/matches"
internal const val DEVICES = "/api/account/devices"
internal const val LIVE_HEALTH = "/api/iptv/live/health-check"

internal val organizerAnswers = mapOf(
    "/api/iptv/live/settings" to """{"mode":"raw","active_lineup_id":null,"combine_sources":true,"auto_epg_heal":false}""",
    "/api/iptv/live/categories" to """{"items":[{"source_id":"xtream:1","source_name":"Harbor TV","category_id":"c1","name":"News","custom_name":null,"channel_count":12,"is_adult":false,"hidden":false,"sort_order":1}]}""",
    "/api/iptv/live/lineups" to """{"presets":[],"custom_categories":[]}""",
    LIVE_HEALTH to """{"state":"completed","checked":100,"total":100,"alive":92,"dead":5,"skipped":3}""",
)

internal enum class SettingsViewer(role: String, capabilities: String) {
    Owner("owner", ""","capabilities":{"manage_account":true,"manage_integrations":true,"manage_own_account":true}"""),
    Member("member", ""),
    Locked("owner", ""","capabilities":{"manage_account":true,"manage_integrations":false}""");

    val account = """{"account":{"id":"1","username":"sam","name":"Sam","role":"$role"},"role":"$role"$capabilities}"""
}

internal class SettingsReadsServer {
    val asked = EngineRequests<String>()
    val failing = mutableSetOf<String>()
    var down = false
    var refuseActions = false
    var unreachableActions = false
    var defaultCatalog = 1L
    val held = mutableMapOf<String, CompletableDeferred<Unit>>()
    private var everything: CompletableDeferred<Unit>? = null
    var gateways = listOf("Harbor transcoder", "Lighthouse edge")
    var connections = listOf("Harbor TV", "Meadow TV")
    var addons = listOf("Quiet Orbit", "Paper Lantern")
    var addonCapabilities = emptyList<String>()
    private var installed = 0
    var sources = listOf("VIPTV Sources")
    val answers = mutableMapOf<String, String>()

    fun signedInAs(viewer: SettingsViewer) = apply { answers[ACCOUNT] = viewer.account }

    fun count(path: String) = asked.snapshot().count { it == "GET $path" }

    fun hold(path: String) { held[path] = CompletableDeferred() }
    fun release(path: String) { held.remove(path)?.complete(Unit) }
    fun holdEverything() { everything = CompletableDeferred() }
    fun releaseEverything() { everything?.complete(Unit); everything = null; held.keys.toList().forEach(::release) }

    suspend fun answer(scope: MockRequestHandleScope, request: HttpRequestData) = with(scope) {
        val path = request.url.encodedPath
        asked += "${request.method.value} $path"
        everything?.await()
        held[path]?.await()
        val action = request.method != HttpMethod.Get &&
            (path.startsWith("/api/iptv/connections/") || path == "/api/iptv/live-default")
        if (action && unreachableActions) throw IOException("unreachable")
        if (action && refuseActions) return@with json("""{"error":"The server refused this change."}""", HttpStatusCode.Forbidden)
        if (down || path in failing) json("""{"error":"The server did not answer."}""", HttpStatusCode.BadGateway)
        else answers[path]?.let { json(it) } ?: when (path) {
            ACCOUNT -> json("""{"account":{"id":"1","username":"sam","name":"Sam","role":"owner"},"role":"owner","capabilities":{"manage_account":true,"manage_integrations":true,"manage_own_account":true}}""")
            GATEWAYS -> json(gateways.withIndex().joinToString(",", """{"items":[""", """],"secret_storage_configured":true}""") { (index, name) ->
                """{"id":"g$index","name":"$name","endpoint":"https://gateway.example/","namespace":"home","priority":${100 + index},"enabled":true,"revision":1,"can_manage":true}""" })
            XTREAM -> if (request.method == HttpMethod.Post) {
                connections = connections + "Willow TV"
                json(connection(connections.lastIndex, "Willow TV"))
            } else json(connections.withIndex().joinToString(",", """{"items":[""", "]}") { (index, name) -> connection(index, name) })
            "/api/iptv/live-default" -> if (request.method == HttpMethod.Put) {
                val wanted = (request.body as? TextContent)?.text?.takeIf { it.isNotBlank() }
                    ?.let { runCatching { Json.parseToJsonElement(it).jsonObject["catalog_id"]?.jsonPrimitive?.intOrNull }.getOrNull() }
                if (wanted != null) defaultCatalog = wanted.toLong()
                json("""{"catalog_id":$defaultCatalog}""")
            } else json("""{"catalog_id":${if (connections.isEmpty()) "null" else defaultCatalog}}""")
            "/api/iptv/connections/1/refresh", "/api/iptv/connections/2/refresh" -> json("""{"state":"queued","error":null}""")
            "/api/iptv/connections/1/check" -> json(connection(0, "Harbor TV"))
            "/api/iptv/connections/2/check" -> json(connection(1, "Meadow TV"))
            "/api/iptv/connections/1", "/api/iptv/connections/2" -> {
                val index = path.substringAfterLast('/').toInt() - 1
                val name = listOf("Harbor TV", "Meadow TV")[index]
                when (request.method) {
                    HttpMethod.Delete -> { connections = connections.filterNot { it == name }; json("""{"ok":true}""") }
                    else -> json(connection(index, name))
                }
            }
            SOURCES -> json(sources.withIndex().joinToString(",", """{"revision":1,"connections":[],"schemas":[""", "]}") { (index, name) ->
                """{"plugin_id":"source$index","name":"$name","state":"Ready","runtime_enabled":true,"connection_id":"source$index"}""" })
            "/api/profiles/1/integrations" -> json("""{"configuration":{"scope":{"connection_id":"server","account_id":"1","profile_id":"1","revision":1},"mode":"Server","name":"Sam","browsing_plugin":"stremio","assignments":[]},"connections":[${connectedAddons()}]}""")
            ADDONS -> if (request.method == HttpMethod.Post) {
                addons = addons + "Willow Lane"
                installed = addons.size
                json("""{"id":$installed}""")
            } else json(addons.withIndex().joinToString(",", """{"items":[""", """],"next_cursor":null}""") { (index, name) -> """{"id":${index + 1},"name":"$name","enabled":true${if (addonCapabilities.isEmpty()) "" else ""","priority":${index + 1}"""}}""" })
            PREFERENCES -> json("""{"revision":1,"preferences":{}}""")
            VOD_MATCHES -> json("""{"items":[{"vod_id":"vod:1","provider_id":1,"type":"movie","name":"The Glass Harbour","year":2016},{"vod_id":"vod:2","provider_id":1,"type":"series","name":"Paper Tides","year":2021}],"next_cursor":null}""")
            DEVICES -> json("""{"account":{"id":"1","username":"sam","name":"Sam","role":"owner"},"devices":[{"id":"d1","name":"Kitchen tablet","kind":"device","created_at":1791982800,"current":true,"can_sign_out":true},{"id":"d2","name":"Hallway phone","kind":"device","created_at":1791982800,"current":false,"can_sign_out":true}],"can_sign_out_all":true}""")
            else -> json("""{"error":"The server did not answer."}""", HttpStatusCode.NotFound)
        }
    }

    private fun connectedAddons() = when {
        addonCapabilities.isNotEmpty() -> addons.withIndex().joinToString(",") { (index, name) -> capable(index, name) }
        installed == 0 -> ""
        else -> installedAddon()
    }

    private fun capable(index: Int, name: String) =
        """{"id":"addon:${index + 1}","plugin_id":"stremio","account_id":"1","name":"$name","enabled":true,"revision":1,"capabilities":[${addonCapabilities.joinToString(",") { "\"$it\"" }}]}"""

    private fun installedAddon() =
        """{"id":"addon:$installed","plugin_id":"stremio","account_id":"1","name":"${addons.last()}","enabled":true,"revision":1,"capabilities":["Discovery"]}"""

    private fun connection(index: Int, name: String) =
        """{"id":${index + 1},"name":"$name","enabled":true,"enable_live":true,"enable_movies":true,"enable_series":true,"credentials_encrypted":true,"refresh":{"state":"succeeded","error":null}}"""

    private fun MockRequestHandleScope.json(text: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))
}

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
internal class SettingsReadsPage(val surface: TestSurface, @Suppress("UNUSED_PARAMETER") images: DeterministicImageLoaderRule,
    private val section: String, val server: SettingsReadsServer = SettingsReadsServer()) : AutoCloseable {
    val clock = ControllerClock()
    private val remote = RemoteConnection("https://watch.example", NoSession, clock.server { server.answer(this, it) }, browserMode = surface.browser)
    val controller = ApplicationController(clock.scope, NoSession)
    val state get() = controller.state.value
    private var frame = 0L
    private val scene: ImageComposeScene
    private var focusManager: FocusManager? = null
    val slug = section.lowercase().replace(" & ", "-").replace(' ', '-')

    init {
        requireUiThread()
        controller.connection = remote
        controller.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "1", profiles = listOf(Profile("1", "Sam", null)),
            accountRole = "owner", manageAccount = true, manageIntegrations = true)
        scene = uiScene(surface.width, surface.height, Density(surface.density, surface.fontScale)) {
            focusManager = LocalFocusManager.current
            CompositionLocalProvider(LocalTvTextScale provides surface.tvTextScale) {
                surface.Themed {
                    val shown by controller.state.collectAsState()
                    val pending = remember(shown.mutations) { PendingMutationUi(shown.mutations, controller::retryMutation) }
                    CompositionLocalProvider(LocalPendingMutation provides pending) {
                        if (shown.screen == Screen.Settings) SettingsRoute(shown, controller, browser = surface.browser,
                            television = surface.television, compact = surface.compact, desktop = surface.desktop)
                    }
                }
            }
        }
        controller.openSettingsSection(section)
    }

    fun open(section: String) {
        if (surface.television) { frames(10); toSidebar(section); key(Key.Enter) }
        else controller.showSettingsPage(SettingsPage(section))
    }

    fun toSidebar(section: String) =
        focus(checkNotNull(nodes().firstOrNull { label(it) == section && it.config.contains(SemanticsActions.OnClick) }) { "no $section in ${labels()}" })

    fun settled() {
        frames(4)
        until("the end of the reads") { !state.busy }
        frames(20)
    }

    fun type(field: String, text: String) {
        val node = nodes().first { it.config.contains(SemanticsActions.SetText) && field in label(it) }
        check(node.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text))) { "cannot type into $field on $surface" }
    }

    fun knowsTheViewer() {
        controller.mutable.value = state.copy(accountRole = "member", manageAccount = false, manageIntegrations = null)
        settled()
        until("what this session may change") { state.accountAccess != null }
    }

    fun frames(count: Int) {
        var left = count
        until("$count more frames") { left-- == 0 }
    }

    fun assertTheRemoteStaysOnAnotherRow(path: String, answer: String, waiting: String = "Loading") {
        until(waiting) { waiting in labels() }
        frames(10)
        toSidebar("About")
        server.release(path)
        until("the answer") { shows(answer) }
        frames(10)
        capture("moved-away-$slug")
        assertEquals(listOf("About"), focused(), "$surface: the answer took the remote from the row it was moved to")
    }

    fun assertTheRemoteWaitsOnTheSectionRow(path: String, first: String) {
        until("a loading list") { loading() }
        frames(10)
        assertEquals(listOf(section), focused(), "$surface: nothing in the page can take the remote yet")
        move(Key.DirectionRight, FocusDirection.Right)
        assertEquals(listOf(section), focused(), "$surface: Right finds nothing to go to yet")
        server.release(path)
        until("the remote on $first") { focused().any { it.contains(first) } }
    }

    fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
    fun everyNode(): List<SemanticsNode> = scene.everyNode()
    fun label(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).distinct().joinToString(" ")
    fun labels() = nodes().map(::label).filter(String::isNotBlank)
    fun shows(text: String) = labels().any { it.contains(text) }
    fun focused() = nodes().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.map(::label)
    fun loading() = labels().any { it == "Loading" }

    fun until(what: String, condition: () -> Boolean) {
        frame = scene.renderUntil(clock, from = frame, what = {
            "$what on $surface (busy ${state.busy}, error ${state.error}, focus ${focused()}, asked ${server.asked.snapshot().takeLast(8)}, shown ${labels().take(60)})"
        }, condition = condition)
    }

    fun button(text: String): SemanticsNode? = button { it == text }
    fun button(matches: (String) -> Boolean): SemanticsNode? = nodes().firstOrNull { node ->
        node.config.contains(SemanticsActions.OnClick) && !node.config.contains(SemanticsProperties.Disabled) && matches(label(node))
    }

    fun press(text: String) {
        until("a $text to press") { button(text) != null }
        if (surface.television) {
            focus(button(text)!!)
            check(focused() == listOf(text)) { "the remote cannot reach $text on $surface, it is on ${focused()}" }
            key(Key.Enter)
        } else button(text)!!.config[SemanticsActions.OnClick].action!!.invoke()
    }

    fun activate(text: String) {
        until("$text to press") { button { text in it } != null }
        if (surface.television) { activateFocus(text); key(Key.Enter) }
        else button { text in it }!!.config[SemanticsActions.OnClick].action!!.invoke()
        frames(4)
    }

    fun activateFocus(text: String) {
        button { text in it }!!.config[SemanticsActions.RequestFocus].action!!.invoke()
        until("the remote on $text") { focused().any { text in it } }
    }

    fun reveal(text: String) {
        val node = nodes().last { text in label(it) }
        val below = node.positionInRoot.y + node.size.height - surface.height * 0.8f
        if (below <= 0f) return
        nodes().filter { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) && it.config.contains(SemanticsActions.ScrollBy) }
            .maxBy { it.size.width * it.size.height }.config[SemanticsActions.ScrollBy].action!!.invoke(0f, below)
        frames(40)
    }

    fun openOrganizer(tab: String) {
        settled()
        activate(if (surface.television) "Manage Live TV categories & lineups" else "Organize live channels")
        until("the organizer") { state.liveOrganize.loaded && !state.busy && button(tab) != null }
        activate(tab)
    }

    private fun focus(node: SemanticsNode) {
        node.config.getOrNull(SemanticsActions.RequestFocus)?.action?.invoke()
        until("focus on ${label(node)}") { label(node) in focused() }
    }

    fun key(key: Key): Boolean {
        val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        return consumed
    }

    fun move(key: Key, direction: FocusDirection) {
        if (!key(key)) checkNotNull(focusManager).moveFocus(direction)
        frames(3)
    }

    fun capture(name: String) {
        if (System.getenv("VIPTV_SETTINGS_RENDERS") != null) frames(40)
        scene.capture("VIPTV_SETTINGS_RENDERS", surface, name, frame * FRAME_NANOS)
    }

    override fun close() {
        server.releaseEverything()
        scene.close(); controller.job?.cancel(); clock.close(); remote.close()
    }

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
}

internal fun onEverySettingsLayout(check: (TestSurface) -> Unit) {
    val failures = settingsLayouts.mapNotNull { surface -> runCatching { check(surface) }.exceptionOrNull()?.let { "$surface: ${it.message}" } }
    assertTrue(failures.isEmpty(), failures.joinToString("\n", "${failures.size} of ${settingsLayouts.size} layouts fail:\n"))
}

internal enum class SettingsPageKind { Reads, ReadsNothing, NoPage }

private fun kind(row: SettingsRow) = when (row) {
    SettingsRow.Profile, SettingsRow.ParentalControls, SettingsRow.Playback, SettingsRow.SubtitlesAudio, SettingsRow.Account,
    SettingsRow.HouseholdPin, SettingsRow.Devices, SettingsRow.Addons, SettingsRow.SourceIntegrations, SettingsRow.VodMatches,
    SettingsRow.Gateways, SettingsRow.DeleteAccount -> SettingsPageKind.Reads
    SettingsRow.ImportFromStremio, SettingsRow.AddDevice, SettingsRow.Display, SettingsRow.Downloads, SettingsRow.WatchOnTv,
    SettingsRow.About, SettingsRow.Help -> SettingsPageKind.ReadsNothing
    SettingsRow.ChangeServer, SettingsRow.SignOut -> SettingsPageKind.NoPage
}

private fun kind(section: TvSettingsSection) = when (section) {
    TvSettingsSection.Profile, TvSettingsSection.Parental, TvSettingsSection.Playback, TvSettingsSection.Subtitles,
    TvSettingsSection.Account, TvSettingsSection.Addons, TvSettingsSection.Sources, TvSettingsSection.VodMatches,
    TvSettingsSection.Gateways -> SettingsPageKind.Reads
    TvSettingsSection.Display, TvSettingsSection.About -> SettingsPageKind.ReadsNothing
    TvSettingsSection.SwitchProfile, TvSettingsSection.ChangeServer, TvSettingsSection.SignOut -> SettingsPageKind.NoPage
}

internal fun settingsPages(surface: TestSurface, kind: SettingsPageKind) =
    if (surface.television) TvSettingsSection.entries.filter { kind(it) == kind }.map { it.label }
    else SettingsRow.entries.filter { kind(it) == kind }.map { it.key } + listOfNotNull(passkeysSection.takeIf { kind == SettingsPageKind.Reads })

internal fun reportSettingsProblems(problems: List<String>) = assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))

internal val kidsHousehold = FeatureAvailability("Available").let { yes ->
    ProfileManagement(listOf(ServerProfile("1", "Sam", kids = true)), ProfileCapabilities(yes, yes, yes, yes, yes, yes),
        ParentAccess(pin_configured = true, unlocked = true, restricted = false))
}

internal val settingsLayouts = listOf(Surfaces.phone, Surfaces.tablet, Surfaces.desktop1280, Surfaces.tv, Surfaces.web, Surfaces.webPhone)
