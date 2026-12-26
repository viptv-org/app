package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.connection.*
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.*
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.IntegrationConnection
import org.viptv.engine.wire.LivePage
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@TestTimeout(300)
@RunWith(CaseRunner::class)
class NavigationSkeletonUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private val liveChannels = listOf("WNBC Fixture", "WABC Fixture", "WPIX Fixture").mapIndexed { index, name ->
        org.viptv.engine.wire.LiveChannel("ch$index", "m3u:1", org.viptv.engine.wire.Card(org.viptv.engine.wire.MediaIdentity("ch$index", "live", emptyList()),
            provider_id = "m3u:1", title = name, badges = emptyList()))
    }

    private val livePage = LivePage(liveChannels, emptyList(),
        listOf(IntegrationConnection("m3u:1", "m3u", "7", name = "Feed", enabled = true, revision = 1, capabilities = emptyList())),
        complete = true, availability = Availability.AVAILABLE)

    private class Step(val name: String, val from: Screen, val stale: List<String>, val go: (ApplicationController) -> Unit,
        val prepare: (ApplicationState) -> ApplicationState = { it })

    private val posters = PreviewData.posters.map { it.title }
    private val channels = liveChannels.map { it.card.title }

    private val steps = listOf(
        Step("profile-to-home", Screen.Profiles, listOf(PreviewData.hero.title), { it.selectProfile(PreviewData.profiles[1].id) }),
        Step("movies-to-series", Screen.Movies, posters, { it.navigate(Screen.Series) }),
        Step("movies-to-discover", Screen.Movies, posters, { it.navigate(Screen.Discover) }),
        Step("browse-filter", Screen.Movies, posters, { it.browseFilter("genre", "Action") }),
        Step("live-category", Screen.Live, channels, { it.filterLive("news") }),
        Step("live-open", Screen.Home, channels, { it.navigate(Screen.Live) }, prepare = { it.copy(livePage = null) }),
        Step("mylist-sort", Screen.Library, posters, { it.libraryQuery(PreviewData.longLibrary.query.copy(sort = "title")) }),
        Step("mylist-open", Screen.Home, emptyList(), { it.navigate(Screen.Library) }, prepare = { it.copy(libraryPage = null) }),
        Step("history-open", Screen.Home, emptyList(), { it.navigate(Screen.History) }),
        Step("calendar-open", Screen.Home, emptyList(), { it.navigate(Screen.Calendar) }),
    )

    private val surfaces = listOf(Surfaces.phone, Surfaces.desktop1280, Surfaces.web, Surfaces.tv)

    private fun stateFrom(step: Step) = step.prepare(ApplicationState(screen = step.from, selectedProfile = PreviewData.profile.id,
        profiles = PreviewData.profiles, home = PreviewData.home, preferences = PreferencesSnapshot(),
        browseQuery = BrowseQuery("movie"), browseCards = PreviewData.posters,
        livePage = livePage, libraryPage = PreviewData.longLibrary, libraryQuery = PreviewData.longLibrary.query)
        .answering(Screen.Movies).answering(Screen.Live).answering(Screen.Library))

    private fun ImageComposeScene.labels() = semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }.flatMap { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
    }

    private val names = steps.map { it.name }

    @Test @Each("names") fun everyNavigationDrawsItsSkeletonOnTheFirstFramesAndNoStaleAnswer(name: String) {
        val step = steps.single { it.name == name }
        val failures = mutableListOf<String>()
        for (surface in surfaces) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val controller = ApplicationController(scope, store)
            controller.connection = RemoteConnection("https://watch.example", store,
                HttpClient(MockEngine { awaitCancellation() }) { configureTransport() }, browserMode = true)
            controller.mutable.value = stateFrom(step)
            val scene = surface.scene(deterministicImages) {
                App(television = surface.television, browser = surface.browser, desktopChrome = surface.desktop,
                    providedController = controller, manageControllerLifecycle = false)
            }
            try {
                var frame = 0L
                repeat(4) { scene.render(frame++ * 16_666_667L).close() }
                scene.capture("VIPTV_NAVIGATION_RENDERS", surface, "${step.name}-before", frame * 16_666_667L)
                step.go(controller)
                repeat(2) { scene.render(frame++ * 16_666_667L).close() }
                val labels = scene.labels()
                val loading = labels.any { it.startsWith("Loading") }
                val stale = step.stale.filter { title -> labels.any { it.contains(title) } }
                scene.capture("VIPTV_NAVIGATION_RENDERS", surface, "${step.name}-after", frame * 16_666_667L)
                if (System.getenv("VIPTV_NAVIGATION_RENDERS") != null) {
                    repeat(40) { scene.render(frame++ * 16_666_667L).close() }
                    scene.capture("VIPTV_NAVIGATION_RENDERS", surface, "${step.name}-settled", frame * 16_666_667L)
                }
                if (!loading) failures += "$surface ${step.name}: no skeleton (${controller.state.value.screen}, busy=${controller.state.value.busy})"
                if (stale.isNotEmpty()) failures += "$surface ${step.name}: still shows $stale"
            } finally { scene.close(); scope.cancel() }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }
}
