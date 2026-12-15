package org.viptv.app

import kotlin.time.Duration.Companion.milliseconds
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.viptv.app.components.LocalPendingAction
import org.viptv.app.connection.DeviceCapability
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.RankingContext
import org.viptv.app.connection.SourcesOutcome
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.connection.interimSourceGroups
import org.viptv.app.features.details.DetailsScreen
import org.viptv.app.features.home.MediaCard
import org.viptv.app.features.home.TvCatalogCard
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.SourceMemoryBook
import org.viptv.app.state.SourceMemoryStore
import org.viptv.app.state.chooseSource
import org.viptv.app.state.playTitle
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import java.io.File
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class PendingPlaybackUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val card = ContinueWatchingHost.card(1)
    private val key = cardLookupKey(card)

    private fun labels(scene: ImageComposeScene): List<String> =
        scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
            .flatMap { node -> node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

    private fun frames(scene: ImageComposeScene, count: Int = 8) = repeat(count) { scene.render(it * 16_666_667L).close() }
    private fun save(scene: ImageComposeScene, path: String) {
        scene.render(4_000_000_000L).use { image -> image.encodeToData()!!.use { File(path).writeBytes(it.bytes) } }
    }

    private class MemoryStore(var raw: String? = null) : SourceMemoryStore {
        override fun read(): String? = raw
        override fun write(value: String) { raw = value }
    }

    private fun playButton(scene: ImageComposeScene): SemanticsNode? =
        scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }.firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Resume" || it.text == "Play" }
        }

    private suspend fun until(what: String, condition: () -> Boolean) {
        awaitState(what = what, condition = condition)
    }

    @Test fun repeatPressOnPendingDetailsResumeIsIgnoredAndKeepsTheFirstStart() = runBlocking<Unit> {
        val fixture = LocalSetupFixture()
        val gate = CompletableDeferred<Unit>()
        var requests = 0
        val found = SourceCandidate("only", "addon:1", "Only")
        val device = object : LocalConnection by fixture.local {
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                requests++
                gate.await()
                val outcome = SourcesOutcome(listOf(found))
                publish(outcome)
                return outcome
            }
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources =
                RankedSources(sources, interimSourceGroups(sources), bestMatchFullyMatches = true)
        }
        val controller = ApplicationController(fixture.scope, fixture.store, localFactory = { device })
        controller.local = device
        controller.sourceMemory = SourceMemoryBook(MemoryStore())
        controller.capability = { DeviceCapability(maxHeight = 1080) }
        val movie = Card(
            MediaIdentity("tt1304000", "movie", emptyList()),
            provider_id = "library",
            title = "Example Film",
            badges = emptyList(),
            progress = 0.4,
        )
        controller.mutable.value = ApplicationState(
            screen = Screen.Details,
            selectedProfile = "default",
            localMode = true,
            detail = DetailSnapshot(movie, episodes = emptyList()),
            preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")),
        )
        val scene = ImageComposeScene(390, 844, Density(1f)) {
            val state by controller.state.collectAsState()
            ViptvTheme(pointer = true) {
                CompositionLocalProvider(LocalPendingAction provides state.pendingAction) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        DetailsScreen(state.detail, busy = false, error = null, back = {}, sources = controller::playTitle,
                            chooseSource = controller::chooseSource, continuing = emptyList())
                    }
                }
            }
        }
        try {
            frames(scene)
            val play = assertNotNull(playButton(scene), "the Details hero offers Resume")
            assertTrue(play.config[SemanticsActions.OnClick].action!!.invoke())
            until("the first source request") { requests == 1 && controller.state.value.pendingAction != null }
            frames(scene)
            assertTrue(labels(scene).contains("Starting playback"), labels(scene).toString())

            val repeat = assertNotNull(playButton(scene), "the pending Resume stays on screen")
            assertTrue(repeat.config[SemanticsActions.OnClick].action!!.invoke())
            assertHolds(100.milliseconds, "a single source request") { requests == 1 }
            frames(scene)
            assertEquals(cardLookupKey(movie), controller.state.value.pendingAction, "the repeat press leaves the start pending")
            assertEquals(1, requests, "the repeat press sends no second request")
            assertTrue(labels(scene).contains("Starting playback"), labels(scene).toString())

            gate.complete(Unit)
            until("the discovery to settle") { !controller.state.value.busy && controller.state.value.sources.isNotEmpty() }
            assertEquals(1, requests)
        } finally {
            gate.complete(Unit)
            scene.close()
            fixture.close(controller)
        }
    }

    @Test fun pendingContinueWatchingCardRendersOnPhoneAndTv() {
        val phone = ImageComposeScene(390, 520, Density(1f)) {
            ViptvTheme(pointer = true) {
                CompositionLocalProvider(LocalPendingAction provides key) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        MediaCard(card, width = 171, open = {}, select = {})
                    }
                }
            }
        }
        try {
            frames(phone)
            assertTrue(labels(phone).contains("Starting playback"), labels(phone).toString())
            save(phone, "/tmp/viptv-682-pending-card-390.png")
        } finally { phone.close() }

        val tv = ImageComposeScene(1920, 1080, Density(1f)) {
            ViptvTheme(television = true) {
                CompositionLocalProvider(LocalPendingAction provides key) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        TvCatalogCard(card, scale = 1f, portrait = false, focused = {}, open = {}, artworkWidth = 384.dp)
                    }
                }
            }
        }
        try {
            frames(tv)
            assertTrue(labels(tv).contains("Starting playback"), labels(tv).toString())
            save(tv, "/tmp/viptv-682-pending-card-tv.png")
        } finally { tv.close() }
    }
}