@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.cast.CastTarget
import org.viptv.app.connection.*
import org.viptv.app.features.sources.SourcesScreen
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.*
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import kotlin.math.abs
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class BackToSourceListUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val movie = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "addon:7", title = "Movie", badges = emptyList())
    private val plain = SourceCandidate("plain", "addon:plain", "Plain", quality_height = 720)
    private val best = SourceCandidate("best", "addon:best", "Best", quality_height = 2160)
    private val cast = SourceCandidate("cast", "addon:cast", "Cast 1080p", detail = "Source cast · Movie.2026.1080p.WEB-DL", quality_height = 1080)
    private val kept = (1..18).map { number ->
        val id = "r" + number.toString().padStart(2, '0')
        SourceCandidate(id, "addon:$id", "Source $id", detail = "Source $id · Release $id", quality_height = 720)
    }
    private val x1 = SourceCandidate("x1", "addon:x1", "Source x1", detail = "Source x1 · Release x1", quality_height = 2160)
    private val x2 = SourceCandidate("x2", "addon:x2", "Source x2", detail = "Source x2 · Release x2", quality_height = 2160)

    private class Device(fixture: LocalSetupFixture) : LocalConnection by fixture.local {
        var calls = 0
        @Volatile var onSources: suspend ((SourcesOutcome) -> Unit) -> SourcesOutcome = { publish -> SourcesOutcome(emptyList()).also(publish) }
        override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
            calls++
            return onSources(publish)
        }
        override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources {
            val ranked = sources.sortedByDescending { it.quality_height }
            return RankedSources(ranked, interimSourceGroups(ranked), bestMatchFullyMatches = true)
        }
        override suspend fun openSource(id: String): PlaybackInput = PlaybackInput("open-$id", "https://media.example/$id.mp4", profileId = "owner")
        override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) = Unit
    }

    private inner class Arrival : AutoCloseable {
        private val fixture = LocalSetupFixture()
        private val device = Device(fixture)
        val controller = fixture.controller { device }
        val startGate = CompletableDeferred<Unit>()
        val doneGate = CompletableDeferred<Unit>()
        private val pickerGate = CompletableDeferred<Unit>()

        init {
            controller.local = device
            controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "owner", localMode = true,
                detail = DetailSnapshot(movie, episodes = emptyList()), detailReturnScreen = Screen.Home,
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")))
        }

        suspend fun toArrival() {
            device.onSources = { publish -> SourcesOutcome(listOf(plain, best)).also(publish) }
            controller.chooseSource(movie)
            awaitState(what = "the source list") {
                controller.state.value.run { screen == Screen.Sources && !findingSources && sourceListComplete() && sources.any { it.id == plain.id } }
            }
            controller.playSource(controller.state.value.sources.first { it.id == plain.id })
            awaitState(what = "playback from the picker") {
                controller.state.value.run { screen == Screen.Player && playback != null && playerReturn == Screen.Sources }
            }
            settleJob()
            ApplicationCastHost(controller).playHere(CastTarget(movie, source = cast), positionMillis = 0L)
            awaitState(what = "the cast source playing here") {
                controller.state.value.run { screen == Screen.Player && playback != null && playingSource?.id == cast.id }
            }
            settleJob()
            device.onSources = { publish ->
                publish(SourcesOutcome(kept))
                pickerGate.await()
                SourcesOutcome(kept).also(publish)
            }
            controller.chooseAnotherSource()
            awaitState(what = "the partial picker rows") {
                controller.state.value.run { playerSources && findingSources && sources.any { it.id == kept.last().id } }
            }
            controller.closePlayerSources()
            device.onSources = { publish ->
                startGate.await()
                publish(SourcesOutcome(listOf(x1, x2)))
                doneGate.await()
                SourcesOutcome(listOf(x1, x2) + kept).also(publish)
            }
            controller.closePlayer()
            awaitState(what = "the arrival page") {
                controller.state.value.run { screen == Screen.Sources && findingSources && !sourceListComplete() }
            }
        }

        suspend fun settleJob() {
            while (true) {
                val job = controller.job ?: return
                job.join()
                if (controller.job === job) return
            }
        }

        fun scene(width: Int, height: Int, television: Boolean): Scene {
            val scene = ImageComposeScene(width, height, Density(1f)) {
                ViptvTheme(television = television) {
                    val state by controller.state.collectAsState()
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        SourcesScreen(state.sourceTitle, state.sources, state.busy && !state.findingSources, state.error, {}, {},
                            detail = state.detail, television = television, tablet = false, loadingMore = state.findingSources,
                            selectedSource = state.playingSource?.id, torrentOnlyProviders = state.torrentOnlySources,
                            openingStage = state.openingStage, groups = state.sourceGroups, producers = state.sourceProducers,
                            failed = state.failedSources(), opening = state.openingSource != null, playingSource = state.playingSource?.id)
                    }
                }
            }
            return Scene(scene)
        }

        override fun close() {
            pickerGate.complete(Unit)
            startGate.complete(Unit)
            doneGate.complete(Unit)
            fixture.close(controller)
        }
    }

    private class Scene(val scene: ImageComposeScene) : AutoCloseable {
        private var frame = 0L
        private fun render() { scene.render(frame++ * FRAME_NANOS).close() }
        suspend fun settle(count: Int = 30) {
            repeat(count) { render(); delay(1) }
        }
        suspend fun settleUntil(what: String, timeout: kotlin.time.Duration = 10.seconds, condition: () -> Boolean) {
            val deadline = TimeSource.Monotonic.markNow() + timeout
            while (true) {
                render()
                if (condition()) return
                if (deadline.hasPassedNow()) fail("$what did not happen within $timeout")
                delay(1)
            }
        }
        fun nodes(merged: Boolean = true): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(merged) }
        fun text(node: SemanticsNode): String = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        fun row(id: String): SemanticsNode? = nodes().firstOrNull { it.config.contains(SemanticsActions.OnClick) && text(it).contains("Source $id") }
        fun focusedOrNull(): SemanticsNode? = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
        fun focused(): SemanticsNode = focusedOrNull() ?: fail("a row has focus")
        fun focus(id: String) {
            val row = assertNotNull(row(id), "row $id is composed")
            assertTrue(row.config[SemanticsActions.RequestFocus].action!!.invoke())
        }
        suspend fun scrollDown(until: () -> Boolean) {
            repeat(40) {
                if (until()) return
                scene.sendPointerEvent(PointerEventType.Scroll, Offset(195f, 600f), scrollDelta = Offset(0f, 1f))
                settle(4)
            }
            assertTrue(until(), "the list did not scroll")
        }
        override fun close() = scene.close()
    }

    private fun near(expected: Float, actual: Float, what: String) =
        assertTrue(abs(expected - actual) <= 1.5f, "$what: expected $expected, got $actual")

    private fun followedByArrival(onReady: suspend (Arrival) -> Unit) = runBlocking<Unit> {
        Arrival().use { arrival ->
            arrival.toArrival()
            onReady(arrival)
        }
    }

    @Test fun phoneScrollKeepsItsRowInPlaceWhileTheArrivalRowsFillIn() = followedByArrival { arrival ->
        arrival.scene(390, 844, television = false).use { scene ->
            scene.settle()
            val ids = kept.map { it.id }
            fun shown(id: String) = scene.row(id)
            val top = assertNotNull(shown(ids.first())).boundsInRoot.top
            scene.scrollDown { shown(ids.first()).let { it == null || it.boundsInRoot.top < top - 300 } }
            scene.settle()
            val anchor = ids.first { id -> shown(id)?.let { it.boundsInRoot.top >= top - 1 } == true }
            val before = assertNotNull(shown(anchor)).boundsInRoot.bottom

            arrival.startGate.complete(Unit)
            scene.settleUntil("the first arrival rows") { arrival.controller.state.value.sources.any { it.id == x1.id } }
            scene.settle()
            val during = assertNotNull(shown(anchor)).boundsInRoot.bottom
            near(before, during, "the scrolled row keeps its place while new rows arrive above")

            arrival.doneGate.complete(Unit)
            scene.settleUntil("the finished search") { arrival.controller.state.value.run { !findingSources && sourceListComplete() } }
            scene.settle()
            val after = assertNotNull(shown(anchor)).boundsInRoot.bottom
            near(before, after, "the scrolled row ($anchor) keeps its place when the search finishes (during=$during before=$before after=$after)")
        }
    }

    @Test fun desktopKeyboardFocusStaysOnItsRowWhileTheArrivalRowsFillIn() = followedByArrival { arrival ->
        arrival.scene(1280, 800, television = false).use { scene ->
            scene.settle()
            scene.focus("r05")
            scene.settle(4)
            assertTrue(scene.text(scene.focused()).contains("Source r05"))
            val before = assertNotNull(scene.row("r05")).boundsInRoot.bottom

            arrival.startGate.complete(Unit)
            scene.settleUntil("the first arrival rows") { arrival.controller.state.value.sources.any { it.id == x1.id } }
            scene.settle()
            assertTrue(scene.text(scene.focused()).contains("Source r05"), "keyboard focus stays on the same source")
            near(before, assertNotNull(scene.row("r05")).boundsInRoot.bottom, "the focused row keeps its place while new rows arrive above")

            arrival.doneGate.complete(Unit)
            scene.settleUntil("the finished search") { arrival.controller.state.value.run { !findingSources && sourceListComplete() } }
            scene.settle()
            assertTrue(scene.text(scene.focused()).contains("Source r05"), "keyboard focus stays on the same source after the search")
            near(before, assertNotNull(scene.row("r05")).boundsInRoot.bottom, "the focused row keeps its place after the search")
        }
    }

    @Test fun tvFocusStaysOnTheKeptRowWhileTheArrivalRowsFillIn() = followedByArrival { arrival ->
        arrival.scene(1920, 1080, television = true).use { scene ->
            scene.settleUntil("the kept cast row focused") {
                scene.row("cast") != null && scene.focusedOrNull()?.let { scene.text(it).contains("Source cast") } == true
            }
            val before = assertNotNull(scene.row("cast")).boundsInRoot.bottom

            arrival.startGate.complete(Unit)
            scene.settleUntil("the first arrival rows") { arrival.controller.state.value.sources.any { it.id == x1.id } }
            scene.settle()
            assertTrue(scene.text(scene.focused()).contains("Source cast"), "TV focus stays on the kept row")
            near(before, assertNotNull(scene.row("cast")).boundsInRoot.bottom, "the focused row keeps its place while new rows arrive above")

            arrival.doneGate.complete(Unit)
            scene.settleUntil("the finished search") { arrival.controller.state.value.run { !findingSources && sourceListComplete() } }
            scene.settle()
            assertTrue(scene.text(scene.focused()).contains("Source cast"), "TV focus stays on the kept row after the search")
            near(before, assertNotNull(scene.row("cast")).boundsInRoot.bottom, "the focused row keeps its place after the search")
        }
    }
}
