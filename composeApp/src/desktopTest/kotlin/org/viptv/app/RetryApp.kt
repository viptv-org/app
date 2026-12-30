package org.viptv.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.scene.ComposeScene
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
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.PendingMutationUi
import org.viptv.app.connection.CALENDAR_REQUEST_MARGIN_DAYS
import org.viptv.app.connection.CALENDAR_VISIBLE_DAYS_PER_SIDE
import org.viptv.app.connection.CalendarPage
import org.viptv.app.connection.CalendarRelease
import org.viptv.app.connection.DiscoveryCatalog
import org.viptv.app.connection.DiscoveryControls
import org.viptv.app.connection.FeatureAvailability
import org.viptv.app.connection.KidsPolicy
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SearchResultRow
import org.viptv.app.connection.SearchSnapshot
import org.viptv.app.connection.SearchStreamPlan
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.ServerProfile
import org.viptv.app.connection.appDateClock
import org.viptv.app.connection.defaultLibraryQuery
import org.viptv.app.connection.deviceCapability
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.features.player.PlayerRoute
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlaybackTrack
import org.viptv.app.player.PlaybackTrackKind
import org.viptv.app.player.PlaybackTracks
import org.viptv.app.player.PlayerCommand
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.Screen
import org.viptv.app.state.accept
import org.viptv.app.state.navigateBack
import org.viptv.app.state.navigateSystemBack
import org.viptv.app.state.retryMutation
import org.viptv.app.theme.LocalTvTextScale
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.Capability
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CatalogPage
import org.viptv.engine.wire.Choice
import org.viptv.engine.wire.ContinuationEntry
import org.viptv.engine.wire.ContinuationPage
import org.viptv.engine.wire.ContinuationStatus
import org.viptv.engine.wire.ControlKind
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.HomeBrowseAction
import org.viptv.engine.wire.HomeBrowseTarget
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.IntegrationConnection
import org.viptv.engine.wire.LibrarySnapshot
import org.viptv.engine.wire.LiveChannel
import org.viptv.engine.wire.LiveGroup
import org.viptv.engine.wire.LiveGuide
import org.viptv.engine.wire.LivePage
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.PlaybackRecord
import org.viptv.engine.wire.QueryControl
import org.viptv.engine.wire.QueryValue
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZonedDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal class RetryServer(private val addons: List<Long> = listOf(7L)) {
    val asked = EngineRequests<String>()
    var failing: (asked: String) -> Boolean = { false }
    var refusing: (asked: String) -> Boolean = { false }
    var unreachable: (asked: String) -> Boolean = { false }
    var changedElsewhere: (asked: String) -> Boolean = { false }
    val answers = mutableMapOf<String, String>()
    var hold: CompletableDeferred<Unit>? = null
    var discovery = "Available"
    var household = parentFixture()
    var limits: (ServerProfile) -> KidsPolicy = { parentKids(it.kids, it.max_age ?: 12) }
    var size = 24
    var selected = "1"

    private val names = mapOf("movie" to "Harbor Lights", "series" to "Quiet Orbit", "anime" to "Paper Lantern")
    var search = listOf(found("addon:7", "movie"))
    var streams = false
    var continueRow = false
    var gone = emptySet<String>()
    var slow = emptySet<String>()
    var libraryControls = emptyList<QueryControl>()
    var groups = emptyList<LiveGroup>()
    var says: (asked: String) -> String? = { null }

    fun card(type: String, index: Int) = Card(MediaIdentity("$type-$index", type, emptyList()), provider_id = "addon:7",
        title = "${names.getValue(type)} ${index + 1}", subtitle = if (type == "movie") "Movie" else "Series", badges = emptyList())

    fun title(type: String) = "${names.getValue(type)} 1"

    fun found(provider: String, type: String) = SearchResultRow(provider, "Add-on ${provider.substringAfter(':')}", provider, cards = List(6) { card(type, it) })

    private val scope = Scope("viptv:remote", "account", "1", 1)

    private fun episode(number: Long) = Card(MediaIdentity("series-0:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        provider_id = "addon:7", title = "Episode $number", badges = emptyList(), parent_identity = MediaIdentity("series-0", "series", emptyList()))

    private fun detail(type: String, index: Int, offset: Int) = DetailSnapshot(card(type, index),
        recommendations = if (type == "movie") List(6) { card("movie", it + 6) } else emptyList(),
        episodes = if (type == "series") List(EPISODES) { episode(offset + it + 1L) } else emptyList(),
        next_cursor = "${offset + EPISODES}".takeIf { type == "series" && offset == 0 })

    private fun history() = buildJsonArray {
        repeat(6) { index -> add(buildJsonObject {
            put("card", Json.encodeToJsonElement(card("movie", index)))
            put("updated_at_millis", 1_780_000_000_000L - index * 86_400_000L)
            put("position", 600.0); put("duration", 6000.0)
        }) }
    }

    private fun library(show: String) = LibrarySnapshot(scope, 1, defaultLibraryQuery().copy(show = show), List(12) { card("movie", it) }.filterNot { it.identity.id in gone }, complete = true, availability = Availability.AVAILABLE,
        controls = libraryControls)

    private fun continued() = List(8) { card("movie", it) }.filterNot { it.identity.id in gone }

    private fun continuing() = ContinuationPage(scope, 1, continued().map { card ->
        ContinuationEntry(card, PlaybackRecord(identity = card.identity, provider_id = card.provider_id, title = card.title,
            position_millis = 600_000, duration_millis = 6_000_000, updated_at_millis = 1_780_000_000_000L), ContinuationStatus.RESUME)
    }, complete = true)

    private fun calendar(month: String?, start: String?): CalendarPage {
        val now = ZonedDateTime.now(appDateClock ?: Clock.systemDefaultZone())
        val today = now.toLocalDate()
        val firstShown = start?.let { LocalDate.parse(it).plusDays(CALENDAR_REQUEST_MARGIN_DAYS.toLong()) }
        val day = when {
            month != null -> YearMonth.parse(month).takeIf { it != YearMonth.from(today) }?.atDay(10)
            firstShown != null -> firstShown.takeIf { today !in it..it.plusDays(CALENDAR_VISIBLE_DAYS_PER_SIDE * 2L) }
            else -> null
        } ?: today
        return CalendarPage(List(3) { CalendarRelease("release-$it", card("series", it), now.with(day).toInstant().toString()) }, complete = true)
    }

    private fun live() = LivePage(List(8) { LiveChannel("channel-$it", "iptv:1", card("movie", it).copy(title = "Harbor News ${it + 1}")) }, groups,
        listOf(IntegrationConnection("iptv:1", "xtream", "1", null, "Harbor TV", true, 1, listOf(Capability.LIVETV))), complete = true, availability = Availability.AVAILABLE)

    fun home() = HomeSnapshot(scope, 1, rows = continueShelf() + addons.map { addon ->
        HomeRow(id = "addon:$addon:movie:popular", title = "Popular", provider_id = "addon:$addon", state = RowState.READY, next_cursor = "12",
            browse = HomeBrowseAction(HomeBrowseTarget.DISCOVER, mapOf("type" to "movie", "catalog" to "popular", "addon_id" to "$addon").map { (id, value) -> QueryValue(id, listOf(value)) }),
            cards = List(12) { card(if (continueRow) "series" else "movie", it) })
    }, complete = true, featured = emptyList())

    private fun continueShelf() = if (!continueRow) emptyList() else listOf(HomeRow(id = CONTINUE_ROW, title = "Continue Watching", provider_id = "library",
        state = RowState.READY, browse = HomeBrowseAction(HomeBrowseTarget.CONTINUE), cards = continued()))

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
            put("account_id", "1"); put("profile_id", selected)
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
        fun json(text: String, status: HttpStatusCode = HttpStatusCode.OK) =
            respond(titled(ask, text), status, headersOf(HttpHeaders.ContentType, "application/json"))
        asked += ask
        hold?.await()
        val prepared = answers["${request.method.value} $path"]
        when {
            unreachable(ask) -> throw IOException("unreachable")
            refusing(ask) -> json("""{"error":"No."}""", HttpStatusCode.Forbidden)
            changedElsewhere(ask) -> json("""{"error":"This was changed.","code":"conflict"}""", HttpStatusCode.Conflict)
            failing(ask) -> json("""{"error":"The server did not answer."}""", HttpStatusCode.BadGateway)
            prepared != null -> json(prepared)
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
            path == "/api/search" -> json(Json.encodeToString(SearchSnapshot(search)))
            path == "/api/profiles/1/history" -> json(history().toString())
            path == "/api/profiles/1/library" -> json(Json.encodeToString(library(query["show"] ?: "all")))
            path == "/api/profiles/1/continue" -> json(Json.encodeToString(continuing()))
            path == "/api/calendar" -> json(Json.encodeToString(calendar(query["month"], query["start"])))
            path == "/api/profiles/1/live/channels" -> json(Json.encodeToString(live()))
            path == "/api/profiles/1/live/favorites" -> json("""{"channel_ids":[]}""")
            path == "/api/profiles/1/live/guides" -> json("""{"guides":[]}""")
            path.startsWith("/api/profiles/1/live/") && path.endsWith("/guide") ->
                json(Json.encodeToString(LiveGuide(path.removeSuffix("/guide").substringAfterLast('/'), emptyList(), Availability.AVAILABLE)))
            path.startsWith("/api/meta/") -> path.removePrefix("/api/meta/").split('/').let { (type, id) -> json(Json.encodeToString(detail(type, id.substringAfter('-').toInt(), query["offset"]?.toInt() ?: 0))) }
            path == "/api/profiles/1/preferences" -> json("""{"revision":1,"preferences":{}}""")
            path == "/api/profiles" -> json(Json.encodeToString(household))
            path.endsWith("/approvals") || path.endsWith("/blocked") -> json("""{"items":[]}""")
            path.endsWith("/kids") -> json(Json.encodeToString(household.profiles.first { path == "/api/profiles/${it.id}/kids" }.let(limits)))
            path.endsWith("/pin") -> json("""{"availability":"Available","configured":false}""")
            path == "/api/auth/admin/settings" -> json("""{"registration_enabled":true}""")
            path == "/api/account/devices" -> json(accountFixture)
            path == "/api/iptv/connections" -> json("""{"items":[{"id":1,"name":"Harbor TV"}]}""")
            path == "/api/iptv/matches" -> json("""{"items":[{"vod_id":"vod:1:1","provider_id":1,"type":"movie","name":"Quiet Orbit"},{"vod_id":"vod:1:2","provider_id":1,"type":"movie","name":"Paper Lantern"}]}""")
            path == "/api/streams" -> json("""{"done":true,"streams":[{"id":"1","source_addon_id":"addon:7","name":"Harbor release","presentation":{"provider_name":"Harbor release"}},{"id":"2","source_addon_id":"addon:7","name":"Orbit release","presentation":{"provider_name":"Orbit release"}}]}""")
            path == "/api/auth/profile" -> json("{}")
            path == "/api/auth/totp" -> json("""{"enabled":false}""")
            path == "/api/auth/me" -> json("""{"account":{"id":"1","username":"viewer","name":"Viewer","role":"owner"},"role":"owner","capabilities":{"manage_account":true,"manage_integrations":true,"manage_own_account":true}}""")
            else -> json("""{"error":"The server did not answer."}""", HttpStatusCode.NotFound)
        }
    }

    suspend fun stream(path: String, emit: suspend (String?, String?) -> Unit) {
        val ask = "GET $path"
        asked += ask
        if (slow.isEmpty()) hold?.await()
        emit("plan", Json.encodeToString(SearchStreamPlan(search.map { it.copy(cards = emptyList(), state = "Loading", message = null) })))
        search.forEach { row ->
            if (row.id in slow) hold?.await()
            if (failing(ask)) return emit("error", """{"status":502,"error":"The server did not answer."}""")
            emit("row", titled(ask, Json.encodeToString(row)))
        }
        emit("done", """{"complete":true}""")
    }

    private fun browse(type: String) = Json.encodeToString(buildJsonObject {
        put("controls", Json.encodeToJsonElement(controls(type)))
        put("cards", Json.encodeToJsonElement(List(24) { card(type, it) }))
        put("complete", true)
    })

    private fun titled(asked: String, answer: String) = says(asked)?.let { answer.replace("\"title\":\"", "\"title\":\"$it ") } ?: answer

    companion object { const val EPISODES = 8 }
}

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
internal class RetryApp(val surface: TestSurface, @Suppress("UNUSED_PARAMETER") images: DeterministicImageLoaderRule,
    val server: RetryServer = RetryServer(), v4: Boolean = false, density: Float = surface.density, player: Boolean = false) : AutoCloseable {
    val clock = ControllerClock()
    private val remote = object : RemoteConnection("https://watch.example", NoSession, clock.server { server.answer(this, it) }, browserMode = false) {
        override suspend fun searchEventStream(path: String, onEvent: suspend (String?, String?) -> Unit) =
            if (this@RetryApp.server.streams) this@RetryApp.server.stream(path, onEvent) else super.searchEventStream(path, onEvent)
    }
    val controller = ApplicationController(clock.scope, NoSession)
    val state get() = controller.state.value
    private var frame = 0L
    private var pageBack: (() -> Unit)? = null
    private val composeScene = ImageComposeScene::class.java.getDeclaredField("scene").apply { isAccessible = true }
    val scene: ImageComposeScene

    init {
        requireUiThread()
        controller.capability = { clock.away { deviceCapability() } }
        val boot = clock.act { remote.bootstrap() }
        remote.v4Supported = v4
        controller.connection = remote
        controller.accept(boot)
        clock.settle()
        if (player) play(0)
        scene = uiScene((surface.widthDp * density).toInt(), (surface.heightDp * density).toInt(), Density(density, surface.fontScale)) {
            if (player) Player() else CompositionLocalProvider(LocalTvTextScale provides surface.tvTextScale) {
                App(television = surface.television, browser = surface.browser, desktopChrome = surface.desktop,
                    providedController = controller, manageControllerLifecycle = false, entryBackChanged = { pageBack = it })
            }
        }
    }

    fun play(film: Int) {
        controller.mutable.value = state.copy(screen = Screen.Player, sourceTitle = server.card("movie", film), paused = true,
            playback = PlaybackInput("film-$film", "https://media.example/film-$film", profileId = "1", durationMillis = 5_400_000, positionMillis = 840_000))
    }

    @Composable
    private fun Player() {
        val state by controller.state.collectAsState()
        surface.Themed {
            CompositionLocalProvider(LocalPendingMutation provides PendingMutationUi(state.mutations, controller::retryMutation)) {
                PlayerRoute(state, controller, surface.television, phone = !surface.television && !surface.pointer, browser = surface.browser,
                    backChanged = { pageBack = it }, surface = { input, _, _, _, observe, commands -> Film(input, observe, commands) })
            }
        }
    }

    @Composable
    private fun Film(input: PlaybackInput, observe: (PlayerFact) -> Unit, commands: Flow<PlayerCommand>) {
        val tell by rememberUpdatedState(observe)
        LaunchedEffect(input) {
            var chosen = mapOf<PlaybackTrackKind, Int?>(PlaybackTrackKind.Audio to 1, PlaybackTrackKind.Subtitle to 3)
            fun track(kind: PlaybackTrackKind, id: Int, name: String, language: String) = PlaybackTrack(id, name, chosen[kind] == id, language)
            fun tracks() = PlayerFact.Tracks(PlaybackTracks(
                audio = listOf(track(PlaybackTrackKind.Audio, 1, "English", "en"), track(PlaybackTrackKind.Audio, 2, "Spanish", "es")),
                subtitles = listOf(track(PlaybackTrackKind.Subtitle, 3, "French", "fr"), track(PlaybackTrackKind.Subtitle, 4, "German", "de"))))
            tell(PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted)); tell(PlayerFact.Status("Playing")); tell(PlayerFact.Progress(842_000, 5_400_000)); tell(tracks())
            commands.collect { if (it is PlayerCommand.SelectTrack) { chosen = chosen + (it.kind to it.id); tell(tracks()) } }
        }
    }

    fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
    fun label(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).distinct().joinToString(" ")
    fun labels() = nodes().map(::label).filter(String::isNotBlank)
    // Each window keeps a focus of its own.
    fun focused() = scene.semanticsOwners.map { it.getAllSemanticsNodes(true) }.last { window -> window.any { it.config.contains(SemanticsActions.RequestFocus) } }
        .filter { it.config.getOrNull(SemanticsProperties.Focused) == true && !it.config.contains(SemanticsProperties.Disabled) }.map(::label)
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

    fun loading() = nodes().any { it.config.contains(SemanticsProperties.ProgressBarRangeInfo) || label(it).startsWith("Loading") || label(it).startsWith("Searching") }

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

    fun systemBack() = pageBack?.invoke() ?: controller.navigateSystemBack()

    fun key(key: Key) {
        val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        val direction = when (key) {
            Key.DirectionUp -> FocusDirection.Up; Key.DirectionDown -> FocusDirection.Down
            Key.DirectionLeft -> FocusDirection.Left; Key.DirectionRight -> FocusDirection.Right
            else -> null
        }
        if (!consumed && direction != null) (composeScene.get(scene) as ComposeScene).focusManager.takeFocus(direction)
    }

    fun scrollToEnd() = scroll(100_000f)

    fun scroll(by: Float) {
        val list = nodes().filter { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) && it.config.contains(SemanticsActions.ScrollBy) }
            .maxBy { it.boundsInRoot.width * it.boundsInRoot.height }
        list.config[SemanticsActions.ScrollBy].action!!.invoke(0f, by)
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
        val RETRIES = setOf("Try again", "Retry", "Retry settings", "Retry account", "Retry the household PIN", "Retry parental controls", "Refresh controls")
    }
}
