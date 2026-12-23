package org.viptv.app

import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.compose.LocalPlatformContext
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule
import org.viptv.app.connection.DetailFocus
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.deviceCapability
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadSink
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.backendOutcome
import org.viptv.app.state.chooseSource
import org.viptv.app.state.detailsBusy
import org.viptv.app.state.open
import org.viptv.app.state.retryDetails
import org.viptv.app.state.updateState
import org.viptv.app.state.withReflectedProgress
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.EpisodeSeason
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalComposeUiApi::class, DelicateCoilApi::class)
class FinishedEpisodePreviewOrderTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private object NoFiles : DownloadFiles {
        override fun size(name: String) = 0L
        override fun open(name: String, append: Boolean) = object : DownloadSink {
            override fun write(bytes: ByteArray, count: Int) = Unit
            override fun close() = Unit
        }
        override fun write(name: String, bytes: ByteArray) = Unit
        override fun read(name: String): ByteArray? = null
        override fun delete(name: String) = Unit
        override fun path(name: String) = "/memory/$name"
        override fun freeBytes() = 100L * FakeDownloads.GIB
        override fun readBook(): String? = null
        override fun writeBook(text: String) = Unit
    }

    private class Page(val layout: TitlePageLayout, private var listed: Card) : AutoCloseable {
        private val clock = ControllerClock()
        private val network = MutableStateFlow(DownloadNetwork.Unmetered)
        private var reachable = true
        private var held: CompletableDeferred<Unit>? = null
        private val titleReads = EngineRequests<String>()
        val searched = EngineRequests<String>()
        private val client = clock.server { request ->
            if (!reachable) throw IOException("unreachable")
            when (val path = request.url.encodedPath) {
                "/api/meta/series/${series.identity.id}" -> {
                    titleReads += path
                    held?.await()
                    json(Json.encodeToString(DetailSnapshot(series, episodes = listOf(listed.copy(title = "Chapter 1"), second),
                        seasons = listOf(EpisodeSeason(1, 2, 0)))))
                }
                "/api/streams" -> {
                    searched += Json.parseToJsonElement((request.body as TextContent).text).jsonObject["id"]?.jsonPrimitive?.content.orEmpty()
                    json("""{"id":"job-1"}""")
                }
                "/api/streams/job-1" -> json("""{"done":true,"events":[]}""")
                else -> if (path.endsWith("/source-ranking")) json("""{"streams":[]}""")
                    else json("""{"error":"not in this fixture"}""", HttpStatusCode.NotFound)
            }
        }
        private val remote = RemoteConnection("https://watch.example", NoSession, client, browserMode = false)
        private val controller = ApplicationController(clock.scope, NoSession, downloads = DownloadEngine(NoFiles, client, network, clock.scope)).also {
            it.capability = { clock.away { deviceCapability() } }
            it.connection = remote
            it.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "1", home = HomeSnapshot(Scope("viptv:remote", "account", "1", 1), 1,
                rows = listOf(HomeRow(id = CONTINUE_ROW, title = "Continue Watching", provider_id = "library", state = RowState.READY, cards = listOf(listed))),
                complete = true))
        }
        private var previousLoader: ImageLoader? = null
        private var appLoader: ImageLoader? = null
        private var frame = 0L
        private val scene = ImageComposeScene(layout.width, layout.height, Density(1f), coroutineContext = UiSceneDispatcher) {
            val context = LocalPlatformContext.current
            remember { previousLoader = SingletonImageLoader.get(context); SingletonImageLoader.reset() }
            App(television = layout.television, browser = layout.browser, desktopChrome = layout.desktop,
                providedController = controller, manageControllerLifecycle = false)
            appLoader = SingletonImageLoader.get(context)
        }
        val state get() = controller.state.value

        private fun MockRequestHandleScope.json(text: String, status: HttpStatusCode = HttpStatusCode.OK) =
            respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))

        private fun drawUntil(what: String, condition: () -> Boolean) {
            repeat(600) {
                draw()
                if (condition()) return
                clock.pass(5.milliseconds)
            }
            fail("${layout.name}: $what did not happen: ${state.screen} searched ${searched.snapshot()} preview ${state.detailSourcePreview}")
        }

        fun draw() { scene.render(frame++ * FRAME_NANOS).close() }

        fun openOffline() {
            draw()
            clock.act {
                reachable = false
                network.value = DownloadNetwork.None
                controller.backendOutcome(false)
            }
            assertTrue(state.offline, "${layout.name}: the app is offline")
            clock.act { controller.open(listed, DetailFocus(1, 1)) }
            drawUntil("Details without its episodes") {
                state.screen == Screen.Details && !state.detailsBusy() && state.detailShell && state.detailSourcePreview != null
            }
            assertEquals(emptyList(), searched.snapshot(), "${layout.name}: nothing is searched offline")
        }

        fun comeBack() {
            clock.act {
                reachable = true
                network.value = DownloadNetwork.Unmetered
                controller.backendOutcome(true)
            }
            assertTrue(!state.offline, "${layout.name}: the app is back online")
        }

        fun retry() {
            held = CompletableDeferred()
            clock.act { controller.retryDetails() }
            assertEquals(1, titleReads.size, "${layout.name}: the episodes are being read")
        }

        fun listEpisodes() {
            clock.act { assertNotNull(held).complete(Unit) }
            assertEquals(2, state.detail?.episodes?.size, "${layout.name}: the episodes arrived")
        }

        fun finish(next: Card?) {
            listed = watched
            clock.act { controller.updateState { it.copy(nextEpisode = next).withReflectedProgress(first, null, finished = true) } }
        }

        fun choose(card: Card) { clock.act { controller.chooseSource(card) } }

        fun searches(expected: List<String>, during: Duration, drawing: Boolean, why: String) {
            if (drawing) repeat(FRAMES_DRAWN) { draw(); clock.pass(during / FRAMES_DRAWN) } else clock.pass(during)
            assertEquals(expected, searched.snapshot(), "${layout.name}, $why${if (drawing) "" else ", before the next frame"}")
        }

        fun searchesOnlyTheNextEpisode(why: String) {
            drawUntil("the search for the next episode") { searched.isNotEmpty() }
            searches(listOf(second.identity.id), during = 1.seconds, drawing = true, why = why)
        }

        override fun close() {
            scene.close()
            clock.close()
            remote.close()
            client.close()
            appLoader?.shutdown()
            previousLoader?.let { SingletonImageLoader.setUnsafe(it) }
        }
    }

    private fun onEveryPage(opened: Card, check: Page.() -> Unit) = titlePageLayouts.forEach { layout -> Page(layout, opened).use(check) }

    @Test fun comingBackOnlineDoesNotSearchTheFinishedEpisodeOfAFailedPage() {
        for (drawing in listOf(true, false)) onEveryPage(watched) {
            openOffline()
            comeBack()
            searches(emptyList(), during = 1.seconds, drawing, "back online with the episodes still unread")
            retry()
            listEpisodes()
            searchesOnlyTheNextEpisode("after the retry")
        }
    }

    @Test fun retryingTheEpisodesDoesNotSearchTheFinishedOne() {
        for (drawing in listOf(true, false)) onEveryPage(watched) {
            openOffline()
            comeBack()
            retry()
            searches(emptyList(), during = 1.seconds, drawing, "back online while the episodes load")
            listEpisodes()
            searchesOnlyTheNextEpisode("after the episodes arrived")
        }
    }

    @Test fun anEpisodeFinishedBeforeTheListArrivesIsNotSearched() {
        for (next in listOf(null, second)) onEveryPage(resuming) {
            openOffline()
            comeBack()
            retry()
            finish(next)
            searches(emptyList(), during = 1.seconds, drawing = false, why = "finished while the episodes load, next episode ${next?.title}")
            listEpisodes()
            searchesOnlyTheNextEpisode("after the episodes arrived, next episode ${next?.title}")
        }
    }

    @Test fun anEpisodeFinishedAfterTheListArrivedIsNotSearched() {
        onEveryPage(resuming) {
            openOffline()
            comeBack()
            retry()
            listEpisodes()
            draw()
            finish(next = null)
            searches(emptyList(), during = 1.seconds, drawing = false, why = "finished once the episodes were listed")
            searchesOnlyTheNextEpisode("after the finish")
        }
    }

    @Test fun anUnfinishedEpisodeIsSearchedWhileTheListLoads() {
        onEveryPage(resuming) {
            openOffline()
            comeBack()
            retry()
            searches(listOf(first.identity.id), during = 1.seconds, drawing = true, why = "the episode being resumed is known")
        }
    }

    @Test fun choosingASourceForTheFinishedEpisodeStillSearchesIt() {
        onEveryPage(resuming) {
            openOffline()
            comeBack()
            retry()
            finish(next = null)
            choose(first)
            searches(listOf(first.identity.id), during = 1.seconds, drawing = true, why = "the viewer asked for this episode")
        }
    }

    private companion object {
        const val FRAMES_DRAWN = 10
        val series = Card(MediaIdentity("tt10000001", "series", emptyList()), provider_id = "addon:4", title = "Harbour Lights", badges = emptyList())
        fun episode(number: Long) = series.copy(identity = MediaIdentity("tt10000001:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
            parent_identity = series.identity, title = "Chapter $number", released_at_millis = 1_000_000_000_000L + number)
        val first = episode(1)
        val second = episode(2)
        val watched = first.copy(title = series.title, subtitle = "S1 E1 · Chapter 1", badges = listOf("Watched"))
        val resuming = first.copy(title = series.title, subtitle = "S1 E1 · 12m left", progress = 0.4)
    }
}
