package org.viptv.app

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.compose.LocalPlatformContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.viptv.app.components.TITLE_LOGO_TAG
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.features.home.HeroCarousel
import org.viptv.app.features.home.rememberHeroCarousel
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, DelicateCoilApi::class)
class HomeHeroBackTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val featured = listOf("Northern Signal", "Hollow Tide", "Amber Crossing", "Distant Lights").mapIndexed { at, title ->
        Card(MediaIdentity("featured$at", "movie", emptyList()), provider_id = "fixture", title = title, badges = emptyList())
    }
    private fun home(featured: List<Card> = this.featured) = PreviewData.home.copy(hero = featured.first(), featured = featured)
    private val onHome = ApplicationState(screen = Screen.Home, selectedProfile = PreviewData.profile.id, profiles = PreviewData.profiles,
        home = home(), detail = PreviewData.detail, localMode = true)
    private val onDetails = onHome.copy(screen = Screen.Details, titleVisit = 1)
    private val inPlayer = onHome.copy(screen = Screen.Player, sourceTitle = PreviewData.hero)
    private val overHome = onHome.copy(screen = Screen.Sources, sourceTitle = PreviewData.hero, sources = PreviewData.sources, sourceReturnScreen = Screen.Home)

    @Test fun phone() = backKeepsTheTitle("phone")
    @Test fun tablet() = backKeepsTheTitle("tablet")
    @Test fun desktop() = backKeepsTheTitle("desktop")
    @Test fun web() = backKeepsTheTitle("browser")
    @Test fun television() = backKeepsTheTitle("tv")

    private fun backKeepsTheTitle(name: String) {
        val failures = Shell(titlePageLayouts.single { it.name == name }).use { app ->
            app.showUntil(featured[1])
            app.leaveFor(onDetails)
            app.returnTo(onHome, "Back from Details")
            app.showUntil(featured[1])
            app.leaveFor(inPlayer)
            app.returnTo(onHome, "Back from the player")
            app.leaveFor(overHome)
            app.returnTo(onHome, "Back from the sources")
            app.showUntil(featured[2])
            val without = home(featured - featured[2])
            app.leaveFor(onDetails.copy(home = without))
            app.returnTo(onHome.copy(home = without), "Back after a refresh without the title", featured[0].title)
            app.showUntil(featured[1])
            val other = PreviewData.profiles.first { it.id != PreviewData.profile.id }
            app.returnTo(onHome.copy(selectedProfile = other.id, home = home().let { it.copy(scope = it.scope.copy(profile_id = other.id)) }),
                "another profile", featured[0].title)
            app.returnTo(onHome, "the first profile again", featured[0].title)
            app.failures
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n", "$name\n"))
    }

    @Test fun comingUpFromTheRowsAfterBackStartsAFreshPass() {
        var visiting by mutableStateOf(true)
        var onHero by mutableStateOf(true)
        var shown: HeroCarousel? = null
        var time = 0L
        val scene = uiScene(200, 200) {
            val routes = rememberSaveableStateHolder()
            if (visiting) routes.SaveableStateProvider("home") {
                val carousel = rememberHeroCarousel(featured, onHero, scopeKey = "owner", parkAfterPass = true)
                SideEffect { shown = carousel }
            }
        }
        fun frames(count: Int = 6) = repeat(count) { scene.renderFrame(time); time += FRAME_NANOS }
        try {
            val deadline = System.nanoTime() + WAIT_TIMEOUT.inWholeNanoseconds
            while (shown?.card != featured[1] && System.nanoTime() < deadline) { scene.renderFrame(time); time += STEP_NANOS }
            assertEquals(featured[1], shown?.card, "the pass reaches the second title")
            onHero = false; frames()
            visiting = false; frames()
            visiting = true; frames()
            assertEquals(featured[1], shown?.card, "Back into the rows keeps the title above them")
            onHero = true; frames()
            assertEquals(featured[0], shown?.card, "the remote coming up from the rows starts at the first title")
        } finally { scene.close() }
    }

    private inner class Shell(private val layout: TitlePageLayout) : AutoCloseable {
        val failures = mutableListOf<String>()
        private val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        private val jobs = CoroutineScope(SupervisorJob() + UiSceneDispatcher)
        private val controller = ApplicationController(jobs, store).also { it.mutable.value = onHome }
        private var previousLoader: ImageLoader? = null
        private var appLoader: ImageLoader? = null
        private var time = 0L
        private var left = ""
        private val scene = uiScene(layout.width / 2, layout.height / 2, Density(.5f)) {
            val context = LocalPlatformContext.current
            remember { previousLoader = SingletonImageLoader.get(context); SingletonImageLoader.reset() }
            App(television = layout.television, browser = layout.browser, desktopChrome = layout.desktop,
                providedController = controller, manageControllerLifecycle = false)
            appLoader = SingletonImageLoader.get(context)
        }

        private fun shown(): List<String> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }
            .filter { node -> node.layoutInfo.isPlaced && generateSequence(node) { it.parent }
                .any { it.config.getOrNull(SemanticsProperties.TestTag) == TITLE_LOGO_TAG } }
            .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
            .filter { text -> featured.any { it.title == text } }.distinct()

        private inline fun play(done: (Long) -> Boolean) {
            val from = time
            val started = System.nanoTime()
            while (!done(time - from)) {
                time = from + (System.nanoTime() - started) * SPEED
                pumpSceneEvents()
                scene.renderSettlingFrame(time, 1, 3)
            }
        }

        private fun expect(title: String, what: String) {
            if (shown() != listOf(title)) failures += "$what shows ${shown()}, not $title"
        }

        fun showUntil(card: Card) {
            play { shown() == listOf(card.title) || it > WAIT_TIMEOUT.inWholeNanoseconds * SPEED }
            expect(card.title, "the pass")
        }

        fun leaveFor(state: ApplicationState) {
            left = shown().single()
            controller.mutable.value = state
            play { it > AWAY_NANOS }
        }

        fun returnTo(state: ApplicationState, what: String, title: String = left) {
            controller.mutable.value = state
            scene.renderFrame(time)
            expect(title, "the first frame, $what,")
            repeat(8) { time += FRAME_NANOS * 3; scene.renderSettlingFrame(time, it, 8) }
            expect(title, what)
        }

        override fun close() {
            scene.close(); jobs.cancel()
            appLoader?.shutdown(); previousLoader?.let { SingletonImageLoader.setUnsafe(it) }
        }
    }

    private companion object {
        const val STEP_NANOS = 1_000_000_000L
        const val AWAY_NANOS = 24_000_000_000L
        const val SPEED = 20
    }
}
