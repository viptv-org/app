package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.viptv.app.connection.DeviceCapability
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.RankingContext
import org.viptv.app.connection.SourcesOutcome
import org.viptv.app.connection.interimSourceGroups
import org.viptv.app.features.player.CancelHint
import org.viptv.app.features.player.StartupArtTag
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.playLive
import org.viptv.app.state.playTitle
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.LiveChannel
import org.viptv.engine.wire.LivePage
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class InstantPlayerStartupUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val movie = Card(
        MediaIdentity("tt0111161", "movie", emptyList()),
        provider_id = "library",
        title = "The Shawshank Redemption",
        logo = "https://art.example/shawshank-logo.png",
        badges = emptyList(),
    )
    private val liveCard = Card(
        MediaIdentity("ch-1", "live", emptyList()),
        provider_id = "m3u:1",
        title = "Fixture News HD",
        logo = "https://art.example/news-logo.png",
        badges = emptyList(),
    )
    private val liveChannel = LiveChannel("ch-1", "m3u:1", liveCard)
    private val rowA = SourceCandidate("s-1", "addon:1", "Torrentio 1080p", quality_height = 1080)
    private val rowB = SourceCandidate("s-2", "addon:2", "MediaFusion 720p", quality_height = 720)

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }

    private fun texts(scene: ImageComposeScene): List<String> =
        nodes(scene).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }

    private fun tags(scene: ImageComposeScene): List<String> =
        nodes(scene).mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }

    private fun backButton(scene: ImageComposeScene): SemanticsNode? =
        scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }.firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.contains("Back", ignoreCase = true) }
        }

    private fun renderUntil(scene: ImageComposeScene, what: String, condition: () -> Boolean) {
        var frame = 0L
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) {
                "timed out waiting for $what; texts=${texts(scene)}"
            }
            scene.render(frame++ * 16_666_667L).close()
        }
    }

    @Test fun phoneDesktopAndTvRenderStartupOverlayImmediatelyAndCancelCleanlyOnBack() {
        val layouts = listOf(
            Triple(390, 844, false),
            Triple(1280, 800, false),
            Triple(1920, 1080, true),
        )
        for ((width, height, tv) in layouts) {
            val fixture = LocalSetupFixture()
            val detailGate = CompletableDeferred<Unit>()
            val sourcesGate = CompletableDeferred<Unit>()
            val finishGate = CompletableDeferred<Unit>()
            val device = object : LocalConnection by fixture.local {
                override suspend fun detail(profile: String, card: Card, offset: Int): DetailSnapshot {
                    detailGate.await()
                    return DetailSnapshot(movie, episodes = emptyList())
                }
                override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                    sourcesGate.await()
                    publish(SourcesOutcome(listOf(rowA, rowB)))
                    finishGate.await()
                    return SourcesOutcome(listOf(rowA, rowB))
                }
                override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources =
                    RankedSources(sources, interimSourceGroups(sources), bestMatchFullyMatches = false)
                override suspend fun openSource(id: String): PlaybackInput =
                    PlaybackInput(id, "https://media.example/$id.mp4", profileId = "owner")
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val controller = ApplicationController(scope, fixture.store, localFactory = { device })
            controller.local = device
            controller.capability = { DeviceCapability(maxHeight = 1080) }
            controller.bestMatchGraceMillis = 60_000
            controller.bestMatchCapMillis = 60_000
            controller.mutable.value = ApplicationState(
                screen = Screen.Home,
                selectedProfile = "owner",
                localMode = true,
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")),
            )
            var backHandler: (() -> Unit)? = null
            val scene = ImageComposeScene(width, height, Density(1f)) {
                App(
                    television = tv,
                    desktopChrome = !tv && width >= 1000,
                    providedController = controller,
                    manageControllerLifecycle = false,
                    entryBackChanged = { backHandler = it },
                )
            }
            try {
                controller.playTitle(movie)
                renderUntil(scene, "${width}px details status") {
                    "Loading title details…" in texts(scene) && StartupArtTag in tags(scene)
                }
                assertEquals(Screen.Player, controller.state.value.screen)
                assertNull(controller.state.value.playback)
                if (tv) assertTrue(CancelHint in texts(scene), "TV shows cancel hint: ${texts(scene)}")
                else assertNotNull(backButton(scene), "${width}px shows Back control on startup overlay")

                detailGate.complete(Unit)
                renderUntil(scene, "${width}px finding sources status") { "Finding sources" in texts(scene) }

                sourcesGate.complete(Unit)
                renderUntil(scene, "${width}px checking sources count") { "Checking sources (2 found)…" in texts(scene) }

                if (tv) {
                    assertNotNull(backHandler, "TV registers Back handler during startup").invoke()
                } else {
                    assertTrue(backButton(scene)!!.config[SemanticsActions.OnClick].action!!.invoke())
                }
                renderUntil(scene, "${width}px return to Home") { controller.state.value.screen == Screen.Home }
                assertNull(controller.state.value.startup)
            } finally {
                detailGate.complete(Unit)
                sourcesGate.complete(Unit)
                finishGate.complete(Unit)
                scene.close()
                fixture.close(controller)
                scope.cancel()
            }
        }
    }

    @Test fun tvLiveStartupBackCancelsInsteadOfOpeningLiveGuide() {
        val fixture = LocalSetupFixture()
        val liveGate = CompletableDeferred<Unit>()
        val device = object : LocalConnection by fixture.local {
            override suspend fun liveSources(profile: String, channel: String): List<SourceCandidate> {
                liveGate.await()
                return listOf(SourceCandidate("live-1", "m3u:1", "News 1080p"))
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = ApplicationController(scope, fixture.store, localFactory = { device })
        controller.local = device
        controller.mutable.value = ApplicationState(
            screen = Screen.Live,
            selectedProfile = "owner",
            localMode = true,
            livePage = LivePage(listOf(liveChannel), emptyList(), emptyList(), complete = true, availability = Availability.AVAILABLE),
            preferences = PreferencesSnapshot(),
        )
        var backHandler: (() -> Unit)? = null
        val scene = ImageComposeScene(1920, 1080, Density(1f)) {
            App(
                television = true,
                providedController = controller,
                manageControllerLifecycle = false,
                entryBackChanged = { backHandler = it },
            )
        }
        try {
            controller.playLive(liveChannel.id)
            renderUntil(scene, "TV live tuning overlay") {
                "Tuning channel…" in texts(scene) && CancelHint in texts(scene) && StartupArtTag in tags(scene)
            }
            assertEquals(Screen.Player, controller.state.value.screen)
            assertNotNull(backHandler, "TV Back handler registered during live startup").invoke()
            renderUntil(scene, "return to Live on Back") { controller.state.value.screen == Screen.Live }
            assertNull(controller.state.value.startup)
        } finally {
            liveGate.complete(Unit)
            scene.close()
            fixture.close(controller)
            scope.cancel()
        }
    }
}
