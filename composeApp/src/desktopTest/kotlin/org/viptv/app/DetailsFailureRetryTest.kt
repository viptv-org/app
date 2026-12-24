package org.viptv.app

import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.compose.LocalPlatformContext
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.viptv.app.connection.LocalConnection
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.open
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.EpisodeSeason
import org.viptv.engine.wire.MediaIdentity
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalComposeUiApi::class, DelicateCoilApi::class)
class DetailsFailureRetryTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val series = Card(MediaIdentity("tt10000002", "series", emptyList()), provider_id = "addon:4",
        title = "Harbour Lights", badges = emptyList())
    private fun episode(number: Long) = series.copy(
        identity = MediaIdentity("tt10000002:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        parent_identity = series.identity, title = "Chapter $number")
    private val loaded = DetailSnapshot(series, episodes = listOf(episode(1)), seasons = listOf(EpisodeSeason(1, 1, 0)))

    private inner class Page(private val layout: TitlePageLayout) : AutoCloseable {
        init { requireUiThread() }

        private val fixture = LocalSetupFixture()
        private val clock = fixture.clock
        private val reads = EngineRequests<String>()
        private var reachable = false
        private var held: CompletableDeferred<Unit>? = null
        private val controller = fixture.controller().also { controller ->
            controller.local = object : LocalConnection by fixture.local {
                override suspend fun detail(profile: String, card: Card, offset: Int): DetailSnapshot {
                    reads += card.identity.id
                    if (!reachable) throw IOException("unreachable")
                    held?.await()
                    return loaded
                }
            }
            controller.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = PreviewData.profile.id,
                profiles = PreviewData.profiles, home = PreviewData.home, localMode = true)
        }
        private val state get() = controller.state.value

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

        private fun nodes(): List<SemanticsNode> {
            fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
            return scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        }
        private fun texts(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        private fun shownTexts() = nodes().flatMap(::texts)
        private fun control(label: String) = nodes().lastOrNull { it.config.contains(SemanticsActions.OnClick) && label in texts(it) }
        private fun pageRoot(node: SemanticsNode): SemanticsNode {
            fun subtree(root: SemanticsNode): List<SemanticsNode> = nodes().filter { candidate ->
                generateSequence(candidate) { it.parent }.any { it.id == root.id }
            }
            var current = node
            while (true) {
                val parent = current.parent ?: return current
                val actions = subtree(parent).filter { it.config.contains(SemanticsActions.OnClick) }
                if (actions.any { texts(it).any { label -> label == "Play" || label == "Resume" } }) return parent
                current = parent
            }
        }
        private fun draw() { scene.render(frame++ * FRAME_NANOS).close() }
        private fun drawUntil(what: String, condition: () -> Boolean) {
            repeat(FRAMES_DRAWN) {
                draw()
                if (condition()) return
                clock.pass(5.milliseconds)
            }
            fail("${layout.name}: $what did not happen: ${shownTexts()}")
        }

        fun failed() {
            draw()
            clock.act { controller.open(series) }
            drawUntil("the title page with a failed load") {
                state.screen == Screen.Details && !state.busy && state.error != null && control(TRY_AGAIN) != null
            }
            assertEquals(listOf(series.identity.id), reads.snapshot(), "${layout.name}: the title is read once")
        }

        fun failureSitsBelowTheActions() {
            val message = assertNotNull(state.error, "${layout.name}: the failed load has a message")
            val messageNode = assertNotNull(nodes().lastOrNull { message in texts(it) },
                "${layout.name}: the failure message is drawn: ${shownTexts()}")
            val again = assertNotNull(control(TRY_AGAIN), "${layout.name}: the failed load offers Try again")
            val page = pageRoot(again)
            val inPage = nodes().filter { candidate -> generateSequence(candidate) { it.parent }.any { it.id == page.id } }
            val actions = inPage.filter { it.config.contains(SemanticsActions.OnClick) }
                .mapNotNull { node -> node.takeIf { texts(node).any { it in HERO_ACTIONS } }?.boundsInRoot }
            assertTrue(actions.isNotEmpty(), "${layout.name}: the title's actions are drawn on its page")
            assertTrue(inPage.any { it.id == messageNode.id }, "${layout.name}: the message is on the title page")
            val actionsBottom = actions.maxOf { it.bottom }
            assertTrue(messageNode.boundsInRoot.top >= actionsBottom,
                "${layout.name}: the message lies below the actions: ${messageNode.boundsInRoot} against $actionsBottom")
            assertTrue(again.boundsInRoot.top >= actionsBottom,
                "${layout.name}: Try again lies below the actions: ${again.boundsInRoot} against $actionsBottom")
            assertTrue(again.boundsInRoot.top >= messageNode.boundsInRoot.bottom,
                "${layout.name}: Try again follows the message: ${again.boundsInRoot} against ${messageNode.boundsInRoot}")
            for ((what, node) in listOf("the message" to messageNode, TRY_AGAIN to again)) {
                val bounds = node.boundsInRoot
                assertTrue(bounds.left >= 0f && bounds.top >= 0f && bounds.right <= layout.width && bounds.bottom <= layout.height,
                    "${layout.name}: $what is drawn on the page: $bounds in ${layout.width}x${layout.height}")
            }
        }

        fun retry() {
            reachable = true
            held = CompletableDeferred()
            frame = scene.clickWhenReady(what = "${layout.name}: $TRY_AGAIN (${shownTexts()})", from = frame) { control(TRY_AGAIN) }
            clock.settle()
            draw()
            assertEquals(listOf(series.identity.id, series.identity.id), reads.snapshot(),
                "${layout.name}: Try again asks the server once more, never twice")
            assertNull(control(TRY_AGAIN), "${layout.name}: the failed load leaves while the read is open")
            clock.holds(1.seconds, "${layout.name}: one read in flight") { reads.size == 2 }
            clock.act { assertNotNull(held).complete(Unit) }
            drawUntil("the title to load") {
                !state.busy && state.error == null && state.detail?.episodes?.isNotEmpty() == true
            }
            assertNull(control(TRY_AGAIN), "${layout.name}: Try again is gone once the load works")
        }

        override fun close() {
            scene.close()
            fixture.close(controller)
            appLoader?.shutdown()
            previousLoader?.let { SingletonImageLoader.setUnsafe(it) }
        }
    }

    @Test fun aFailedEpisodeLoadOffersTryAgainBelowTheActionsOnEveryTitlePage() = titlePageLayouts.forEach { layout ->
        Page(layout).use { page ->
            page.failed()
            page.failureSitsBelowTheActions()
            page.retry()
        }
    }

    private companion object {
        const val FRAMES_DRAWN = 600
        const val TRY_AGAIN = "Try again"
        val HERO_ACTIONS = setOf("Play", "Resume", "Play from the beginning", "Add to My List", "My List")
    }
}
