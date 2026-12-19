package org.viptv.app.cast

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*
import org.junit.Rule
import org.viptv.app.App
import org.viptv.app.DeterministicImageLoaderRule
import org.viptv.app.EngineRequests
import org.viptv.app.UiThreadRule
import org.viptv.app.connection.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class CastSourceSwitchUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private val movie = Card(MediaIdentity("tt0111161", "movie", emptyList()), provider_id = "library", title = "A Movie", badges = emptyList())
    private val vod1 = SourceCandidate("vod-1", "addon:7", "1080p Primary")
    private val vod2 = SourceCandidate("vod-2", "addon:7", "720p Backup")
    private val liveCard = Card(MediaIdentity("ch-1", "live", emptyList()), provider_id = "m3u:1", title = "Fixture News", badges = emptyList())
    private val liveChannel = LiveChannel("ch-1", "m3u:1", liveCard)
    private val livePage = LivePage(
        channels = listOf(liveChannel),
        groups = emptyList(),
        complete = true,
        availability = Availability.AVAILABLE,
        connections = listOf(IntegrationConnection("m3u:1", "m3u", "7", name = "IPTV", enabled = true, revision = 1, capabilities = emptyList())),
    )
    private val live1 = SourceCandidate("live-1", "m3u:1", "News 1080p")

    private class FakeSender(initial: CastLink = CastLink.Connected(CastDevice("Living Room TV"))) : CastSender {
        override val link = MutableStateFlow(initial)
        override val events = MutableSharedFlow<CastEvent>(extraBufferCapacity = 32)
        val loads = mutableListOf<CastLoad>()
        val sent = mutableListOf<JsonObject>()
        override fun choose() {}
        override suspend fun load(load: CastLoad) { loads += load }
        override fun send(message: JsonObject) { sent += message }
        override fun play() {}
        override fun pause() {}
        override fun seek(positionMillis: Long) {}
        override fun volume(level: Float) {}
        override fun mute(muted: Boolean) {}
        override fun tracks(active: List<Long>) {}
        override fun unload() {}
        override fun end() {}
        override fun leave() {}
        override fun reconnect() {}
    }

    private inner class CastAppScene(
        width: Int,
        height: Int,
        browser: Boolean,
        state: ApplicationState,
        initialLink: CastLink = CastLink.Connected(CastDevice("Living Room TV")),
    ) : AutoCloseable {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val playbacks = EngineRequests<JsonObject>()
        val deletes = EngineRequests<String>()
        private var castCount = 0
        private var localCount = 0

        private val vodStreamsJson =
            """[{"id":"vod-1","provider_id":"addon:7","label":"1080p Primary","name":"Torrentio 1080p","quality_height":1080,"description":"Primary release"},""" +
                """{"id":"vod-2","provider_id":"addon:7","label":"720p Backup","name":"Torrentio 720p","quality_height":720,"description":"Backup release"}]"""
        private val liveStreamsJson =
            """{"streams":[{"id":"live-1","provider_id":"m3u:1","source_name":"IPTV Primary","label":"News 1080p","name":"News 1080p","quality":"1080p"},""" +
                """{"id":"live-2","provider_id":"m3u:1","source_name":"IPTV Backup","label":"News 720p","name":"News 720p","quality":"720p"}]}"""

        private val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            fun json(text: String) = respond(text, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            when {
                path == "/api/streams" && request.method == HttpMethod.Post -> json("""{"id":"job-1"}""")
                path == "/api/streams/job-1" && request.method == HttpMethod.Get ->
                    json("""{"done":true,"events":[{"source":"addon:7","streams":$vodStreamsJson}]}""")
                path.endsWith("/source-ranking") ->
                    json("""{"streams":$vodStreamsJson,"best_match_id":"vod-1"}""")
                path == "/api/profiles/2/live/ch-1/sources" -> json(liveStreamsJson)
                path == "/api/playback" && request.method == HttpMethod.Post -> {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    playbacks += body
                    if (body["client"]?.jsonObject?.get("kind")?.jsonPrimitive?.content == "cast_receiver") {
                        val id = "cast-${++castCount}"
                        json("""{"id":"$id","status":"ready","renew_after_seconds":20,"cast_token":"tok-$id",""" +
                            """"delivery":{"kind":"gateway","url":"https://gw.example/media/v/$id/index.m3u8","format":"hls"}}""")
                    } else {
                        val id = "local-${++localCount}"
                        json("""{"id":"$id","status":"ready","renew_after_seconds":20,""" +
                            """"delivery":{"kind":"direct","url":"https://media.example/$id.mp4","position":0}}""")
                    }
                }
                request.method == HttpMethod.Delete -> {
                    deletes += path
                    json("{}")
                }
                else -> json("{}")
            }
        }) { configureTransport() }

        private val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(scope, store)
        val sender = FakeSender(initialLink)
        private var frame = 0L
        private val scene: ImageComposeScene

        init {
            controller.connection = remote
            controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
                connection.openPlayback(
                    candidate,
                    profile,
                    buildJsonObject { put("platform", "browser"); put("can_play_direct", true) },
                    forceGateway,
                    position,
                    torrents = null,
                    stage = stage,
                )
            }
            controller.mutable.value = state
            scene = ImageComposeScene(width, height, Density(1f)) {
                App(television = false, browser = browser, providedController = controller, manageControllerLifecycle = false)
            }
            frames(4)
            controller.cast.attach(sender)
            if (initialLink is CastLink.Connected) {
                until("hello") { sender.sent.isNotEmpty() }
                sender.events.tryEmit(CastEvent.Facts(defaultReceiverFacts))
                frames(4)
            }
        }

        val state get() = controller.state.value
        fun frames(count: Int = 10) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        fun text(node: SemanticsNode): String = (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).joinToString(" ")
        fun shows(label: String) = nodes().any { text(it).contains(label) }
        fun pane(name: String) = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.PaneTitle) == name }
        fun click(label: String) {
            fun find() = nodes().lastOrNull { node -> node.config.contains(SemanticsActions.OnClick) && text(node).contains(label) }
            until("a clickable '$label'") { find() != null }
            val target = find() ?: fail("no clickable node matching '$label': ${nodes().map(::text).filter { it.isNotBlank() }.take(40)}")
            assertTrue(target.config[SemanticsActions.OnClick].action!!.invoke())
            frames(4)
        }
        fun key(key: Key) {
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); frames(2)
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp)); frames(6)
        }
        fun until(what: String, condition: () -> Boolean) {
            val deadline = System.nanoTime() + 10_000_000_000L
            while (!condition()) {
                check(System.nanoTime() < deadline) {
                    "timed out waiting for $what: screen=${state.screen} forCast=${state.sourcesForCast} " +
                        "expanded=${controller.cast.state.value.expanded} phase=${controller.cast.state.value.session?.phase} " +
                        "sources=${state.sources.size} texts=${nodes().map(::text).filter { it.isNotBlank() }.take(30)}"
                }
                frames(2)
            }
        }

        override fun close() {
            scene.close()
            controller.job?.cancel()
            controller.releaseRemotePlayback()
            scope.cancel()
            remote.close()
        }
    }

    private fun baseState(screen: Screen = Screen.Home) = ApplicationState(
        screen = screen,
        selectedProfile = "2",
        profiles = PreviewData.profiles,
        home = PreviewData.home,
        accountAccess = AccountAccess("owner", true),
        livePage = livePage,
        preferences = PreferencesSnapshot(preferences = ProfilePreferences()),
    )

    @Test fun browserVodCastStreamsOpensDrawerOverCastDismissesCleanlyAndCastsNewSource() {
        CastAppScene(1440, 900, browser = true, state = baseState(Screen.Home)).use { app ->
            app.controller.cast.cast(CastTarget(movie, vod1))
            app.until("expanded cast controller") { app.shows("Preparing on TV") && app.sender.loads.size == 1 }
            app.sender.events.tryEmit(CastEvent.FirstFrame("cast-1"))
            app.until("playing on tv") { app.shows("Casting to Living Room TV") }

            app.click("Streams")
            app.until("cast source drawer over controller") {
                app.pane("Choose a source") != null && app.shows("Backup release")
            }
            assertTrue(app.controller.cast.state.value.expanded)
            assertTrue(app.shows("Casting to Living Room TV"), "CastExpandedController remains composed behind the drawer")

            app.key(Key.Escape)
            app.until("drawer closed on Escape") { app.pane("Choose a source") == null }
            assertTrue(app.controller.cast.state.value.expanded, "Escape returns to CastExpandedController still expanded")
            assertTrue(app.shows("Casting to Living Room TV"))
            assertNull(app.state.playback)

            app.click("Streams")
            app.until("cast source drawer reopened") {
                app.pane("Choose a source") != null && app.shows("Backup release")
            }
            app.click("Backup release")
            app.until("new source cast and drawer closed") {
                app.sender.loads.size == 2 && app.pane("Choose a source") == null
            }

            assertTrue(app.controller.cast.state.value.expanded)
            assertEquals("vod-2", app.controller.cast.state.value.session?.target?.source?.id)
            assertNull(app.state.playback)
            assertNotEquals(Screen.Player, app.state.screen)
            assertTrue(app.shows("Preparing on TV"))
        }
    }

    @Test fun browserLiveCastStreamsListsAllSourcesAndCastsSelectedChannelSource() {
        CastAppScene(1440, 900, browser = true, state = baseState(Screen.Live)).use { app ->
            app.controller.cast.cast(CastTarget(liveCard, live1, channelId = "ch-1"))
            app.until("live cast expanded") { app.sender.loads.size == 1 && app.shows("Fixture News") }
            app.sender.events.tryEmit(CastEvent.FirstFrame("cast-1"))
            app.until("live cast playing") { app.shows("Casting to Living Room TV") }

            val admissionsBefore = app.playbacks.snapshot().size
            app.click("Streams")
            app.until("all live sources in drawer") {
                app.pane("Choose a source") != null && app.shows("IPTV Primary") && app.shows("IPTV Backup")
            }
            assertEquals(admissionsBefore, app.playbacks.snapshot().size, "opening Streams does not auto-replay source #1")
            assertTrue(app.controller.cast.state.value.expanded)

            app.click("IPTV Backup")
            app.until("chosen live source cast") {
                app.sender.loads.size == 2 && app.pane("Choose a source") == null
            }
            assertTrue(app.controller.cast.state.value.expanded)
            assertEquals("ch-1", app.controller.cast.state.value.session?.target?.channelId)
            assertEquals("live-2", app.controller.cast.state.value.session?.target?.source?.id)
            assertNull(app.state.playback)
            assertEquals(Screen.Live, app.state.screen)
        }
    }

    @Test fun browserUnplayableWithHeldLocalPlaybackChooseAnotherSourceCastsToTv() {
        val held = PlaybackInput("local-1", "https://media.example/local-1.mp4", emptyMap(), 60_000L, "2", 1L, title = movie.title)
        val state = baseState(Screen.Details).copy(
            detailReturnScreen = Screen.Home,
            sourceReturnScreen = Screen.Details,
            detail = PreviewData.detail,
            sourceTitle = movie,
            sources = listOf(vod1, vod2),
            playback = held,
            playingSource = vod1,
        )
        CastAppScene(1440, 900, browser = true, state = state).use { app ->
            app.controller.castFrom = held
            app.controller.cast.cast(CastTarget(movie, vod1), positionMillis = 60_000L)
            app.until("cast loaded") { app.sender.loads.size == 1 }
            app.sender.events.tryEmit(CastEvent.LoadFailed("cast-1"))
            app.until("unplayable action shown") { app.shows("Choose another source") }

            app.click("Choose another source")
            app.until("cast source drawer open") {
                app.pane("Choose a source") != null && app.shows("Backup release")
            }
            app.click("Backup release")
            app.until("replacement cast loaded and drawer closed") {
                app.sender.loads.size == 2 && app.pane("Choose a source") == null
            }

            assertNull(app.state.playback)
            assertNotEquals(Screen.Player, app.state.screen)
            assertTrue(app.controller.cast.state.value.expanded)
            assertEquals("vod-2", app.controller.cast.state.value.session?.target?.source?.id)
            assertTrue(app.shows("Preparing on TV"))
        }
    }

    @Test fun phoneCastStreamsDrawsOverExpandedControllerAndCloseReturnsToCast() {
        CastAppScene(390, 844, browser = false, state = baseState(Screen.Home)).use { app ->
            app.controller.cast.cast(CastTarget(movie, vod1))
            app.until("phone expanded cast") { app.sender.loads.size == 1 && app.shows("Preparing on TV") }
            app.sender.events.tryEmit(CastEvent.FirstFrame("cast-1"))
            app.until("phone playing on tv") { app.shows("Casting to Living Room TV") }

            app.click("Streams")
            app.until("phone cast source sheet") {
                app.pane("Choose a source") != null && app.shows("Backup release")
            }
            assertTrue(app.controller.cast.state.value.expanded)

            val drawer = assertNotNull(app.pane("Choose a source"))
            val close = app.nodes().last { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains("Close") &&
                    node.boundsInRoot.top >= drawer.boundsInRoot.top
            }
            assertTrue(close.config[SemanticsActions.OnClick].action!!.invoke())
            app.until("phone cast source sheet closed") { app.pane("Choose a source") == null }
            assertTrue(app.controller.cast.state.value.expanded)
            assertTrue(app.shows("Casting to Living Room TV"))
            assertNull(app.state.playback)

            app.click("Streams")
            app.until("phone cast source sheet reopened") {
                app.pane("Choose a source") != null && app.shows("Backup release")
            }
            app.click("Backup release")
            app.until("phone new source cast") {
                app.sender.loads.size == 2 && app.pane("Choose a source") == null
            }
            assertTrue(app.controller.cast.state.value.expanded)
            assertEquals("vod-2", app.controller.cast.state.value.session?.target?.source?.id)
            assertNull(app.state.playback)
        }
    }
}
