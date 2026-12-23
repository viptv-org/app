package org.viptv.app

import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.compose.LocalPlatformContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Rule
import org.viptv.app.connection.DetailFocus
import org.viptv.app.connection.LocalConnection
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*
import kotlin.time.TimeSource

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class, DelicateCoilApi::class)
class SeasonAfterBackTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val show = series("tt1", "Harbour")
    private val related = series("tt2", "Lantern")
    private val third = series("tt3", "Meadow")

    private fun series(id: String, title: String) = Card(MediaIdentity(id, "series", emptyList()), provider_id = "addon:1", title = title, badges = emptyList())
    private fun loaded(title: Card) = DetailSnapshot(title, episodes = (1L..3L).flatMap { season -> (1L..2L).map { number ->
        title.copy(identity = MediaIdentity("${title.identity.id}:$season:$number", "series", emptyList(), EpisodeCoordinates("aired", season, number)),
            parent_identity = title.identity, title = "${title.title} $season-$number")
    } })

    private class Layout(val name: String, val width: Int, val height: Int, val television: Boolean = false, val browser: Boolean = false, val desktop: Boolean = false)
    private val layouts = listOf(
        Layout("phone", 390, 1600),
        Layout("tablet", 1280, 800),
        Layout("desktop", 1280, 1200, desktop = true),
        Layout("browser", 1280, 1200, browser = true),
        Layout("tv", 1920, 1080, television = true),
    )

    private inner class Viewer(private val layout: Layout) : AutoCloseable {
        private val clock = StandardTestDispatcher()
        private val scope = CoroutineScope(SupervisorJob() + clock)
        private val fixture = LocalSetupFixture()
        val controller = ApplicationController(scope, fixture.store).also {
            it.local = object : LocalConnection by fixture.local {
                override suspend fun detail(profile: String, card: Card, offset: Int) = loaded(card)
                override suspend fun detailPage(profile: String, card: Card, offset: Int, limit: Int) = loaded(card)
            }
            it.mutable.value = ApplicationState(screen = Screen.Library, selectedProfile = PreviewData.profile.id, profiles = PreviewData.profiles,
                home = PreviewData.home, localMode = true)
        }
        private var previousLoader: ImageLoader? = null
        private var appLoader: ImageLoader? = null
        private var frame = 0L
        private val scene = ImageComposeScene(layout.width, layout.height, Density(1f)) {
            val context = LocalPlatformContext.current
            remember { previousLoader = SingletonImageLoader.get(context); SingletonImageLoader.reset() }
            App(television = layout.television, browser = layout.browser, desktopChrome = layout.desktop,
                providedController = controller, manageControllerLifecycle = false)
            appLoader = SingletonImageLoader.get(context)
        }

        private fun nodes(): List<SemanticsNode> {
            fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
            return scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        }
        private fun texts(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        private fun control(label: String) = nodes().firstOrNull { it.config.contains(SemanticsActions.OnClick) && label in texts(it) }
        private fun seasons(title: Card) = nodes().flatMap(::texts)
            .mapNotNull { Regex("""${title.title} (\d)-\d""").find(it)?.groupValues?.get(1)?.toLong() }.toSet()

        private fun until(what: String, condition: () -> Boolean) {
            val deadline = TimeSource.Monotonic.markNow() + WAIT_TIMEOUT
            while (true) {
                clock.scheduler.runCurrent()
                scene.render(frame++ * FRAME_NANOS).close()
                if (condition()) return
                if (deadline.hasPassedNow()) fail("${layout.name}: timed out waiting for $what: ${nodes().flatMap(::texts)}")
            }
        }
        private fun click(label: String) {
            until("'$label'") { control(label) != null }
            assertTrue(control(label)!!.config[SemanticsActions.OnClick].action!!.invoke(), "${layout.name}: '$label' took the click")
        }

        fun act(action: ApplicationController.() -> Unit) { controller.action(); clock.scheduler.runCurrent() }
        fun shownSeason(title: Card): Long {
            var steady = 0
            var last = emptySet<Long>()
            until("the episodes of ${title.title}") {
                val now = seasons(title)
                steady = if (now.size == 1 && now == last) steady + 1 else 0
                last = now
                steady == STEADY_FRAMES
            }
            return last.single()
        }
        fun pick(title: Card, season: Long) {
            val from = shownSeason(title)
            if (control("Season $season") == null) click("Season $from")
            click("Season $season")
            until("season $season of ${title.title}") { seasons(title) == setOf(season) }
        }
        override fun close() {
            scene.close(); scope.cancel(); fixture.close(controller)
            appLoader?.shutdown(); previousLoader?.let { SingletonImageLoader.setUnsafe(it) }
        }
    }

    private fun seasonOnEveryLayout(visit: Viewer.() -> Long): Map<String, Long> =
        layouts.associate { layout -> layout.name to Viewer(layout).use(visit) }

    private fun everyLayout(season: Long) = layouts.associate { it.name to season }

    @Test fun backFromARelatedTitleShowsTheSeasonThatWasPicked() {
        assertEquals(everyLayout(2), seasonOnEveryLayout {
            act { open(show) }
            pick(show, 2)
            act { open(related) }
            assertEquals(1, shownSeason(related), "the related title opens on its own first season")
            act { navigateBack() }
            shownSeason(show)
        })
    }

    @Test fun everyTitleInTheChainKeepsItsOwnSeason() = Viewer(layouts.first()).use { viewer ->
        viewer.act { open(show) }; viewer.pick(show, 2)
        viewer.act { open(related) }; viewer.pick(related, 3)
        viewer.act { open(third) }; assertEquals(1, viewer.shownSeason(third))
        viewer.act { navigateBack() }; assertEquals(3, viewer.shownSeason(related))
        viewer.act { navigateBack() }; assertEquals(2, viewer.shownSeason(show))
        assertEquals(2, viewer.controller.state.value.updateReopenRecord()?.season, "an app update reopens on it too")
        viewer.act { navigateForward() }; assertEquals(3, viewer.shownSeason(related))
        viewer.act { navigateBack() }; assertEquals(2, viewer.shownSeason(show))
    }

    @Test fun aSeasonPickedAfterLandingOnAnEpisodeWins() = Viewer(layouts.first()).use { viewer ->
        viewer.act { open(show, DetailFocus(3, 2)) }; viewer.pick(show, 2)
        viewer.act { open(related) }; viewer.shownSeason(related)
        viewer.act { navigateBack() }; assertEquals(2, viewer.shownSeason(show))
    }

    @Test fun aTitleOpenedAgainInTheChainHasNoPickYet() = Viewer(layouts.first()).use { viewer ->
        viewer.act { open(show) }; viewer.pick(show, 2)
        viewer.act { open(related) }; viewer.shownSeason(related)
        viewer.act { open(show) }; assertEquals(1, viewer.shownSeason(show))
        viewer.act { open(third) }; viewer.shownSeason(third)
        viewer.act { navigateBack() }; assertEquals(1, viewer.shownSeason(show))
    }

    private companion object { const val STEADY_FRAMES = 20 }
}
