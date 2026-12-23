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
import org.viptv.app.features.player.PlayerSourcePicker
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
    private val plain = SourceCandidate("plain", "addon:plain", "Plain", detail = "Plain release", quality_height = 720, source_fingerprint = "fp-plain")
    private val best = SourceCandidate("best", "addon:best", "Best", detail = "Best release", quality_height = 2160)
    private val cast = SourceCandidate("cast", "addon:cast", "Source cast", detail = "Source cast · Cast release", quality_height = 1080, source_fingerprint = "fp-cast")
    private val castAgain = cast.copy(detail = "Source cast · Cast release refreshed")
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
            val call = ++calls
            fun fresh(outcome: SourcesOutcome): SourcesOutcome =
                outcome.copy(candidates = outcome.candidates.map { it.copy(id = "${it.label.replace(' ', '_')}#$call") })
            return fresh(onSources { outcome -> publish(fresh(outcome)) })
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
                controller.state.value.run { screen == Screen.Sources && !findingSources && sourceListComplete() && sources.any { it.label == plain.label } }
            }
            controller.playSource(controller.state.value.sources.first { it.label == plain.label })
            awaitState(what = "playback from the picker") {
                controller.state.value.run { screen == Screen.Player && playback != null && playerReturn == Screen.Sources }
            }
            settleJob()
            ApplicationCastHost(controller).playHere(CastTarget(movie, source = cast), positionMillis = 0L)
            awaitState(what = "the cast source playing here") {
                controller.state.value.run { screen == Screen.Player && playback != null && playingSource?.label == cast.label }
            }
            settleJob()
            device.onSources = { publish ->
                publish(SourcesOutcome(kept))
                pickerGate.await()
                SourcesOutcome(kept).also(publish)
            }
            controller.chooseAnotherSource()
            awaitState(what = "the partial picker rows") {
                controller.state.value.run { playerSources && findingSources && sources.any { it.label == kept.last().label } }
            }
            val picker = controller.playerSourcesJob
            controller.closePlayerSources()
            picker?.join()
            device.onSources = { publish ->
                startGate.await()
                publish(SourcesOutcome(listOf(x1, x2, castAgain) + kept))
                doneGate.await()
                SourcesOutcome(listOf(x1, x2, castAgain) + kept).also(publish)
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
            val scene = ImageComposeScene(width, height, Density(1f), coroutineContext = UiSceneDispatcher) {
                ViptvTheme(television = television) {
                    val state by controller.state.collectAsState()
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        SourcesScreen(state.sourceTitle, state.sources, state.busy && !state.findingSources, state.error, {}, {},
                            detail = state.detail, television = television, tablet = false, loadingMore = state.findingSources,
                            selectedSource = state.playingSource?.sourceListKey(), torrentOnlyProviders = state.torrentOnlySources,
                            openingStage = state.openingStage, groups = state.sourceGroups, producers = state.sourceProducers,
                            failed = state.failedSources(), opening = state.openingSource != null)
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
        fun rows(label: String): List<SemanticsNode> = nodes().filter { it.config.contains(SemanticsActions.OnClick) && text(it).contains(label) }
        fun row(id: String): SemanticsNode? = rows("Source $id").firstOrNull()
        fun focusedOrNull(): SemanticsNode? = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
        fun focused(): SemanticsNode = focusedOrNull() ?: fail("a row has focus")
        fun focus(id: String) {
            val row = assertNotNull(row(id), "row $id is composed")
            assertTrue(row.config[SemanticsActions.RequestFocus].action!!.invoke())
        }
        fun pressDown() {
            scene.sendKeyEvent(androidx.compose.ui.input.key.KeyEvent(androidx.compose.ui.input.key.Key.DirectionDown,
                androidx.compose.ui.input.key.KeyEventType.KeyDown))
            scene.sendKeyEvent(androidx.compose.ui.input.key.KeyEvent(androidx.compose.ui.input.key.Key.DirectionDown,
                androidx.compose.ui.input.key.KeyEventType.KeyUp))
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

    private fun uniqueLabels(arrival: Arrival, why: String) {
        val labels = arrival.controller.state.value.sources.map { it.label }
        assertEquals(labels.size, labels.toSet().size, "$why: $labels")
    }

    @Test fun phoneScrollKeepsItsRowInPlaceWhileTheArrivalRowsChangeItsGrant() = followedByArrival { arrival ->
        arrival.scene(390, 844, television = false).use { scene ->
            scene.settle()
            val labels = kept.map { it.label }
            fun shown(label: String) = scene.rows(label).firstOrNull()
            val top = assertNotNull(shown(labels.first())).boundsInRoot.top
            scene.scrollDown { shown(labels.first()).let { it == null || it.boundsInRoot.top < top - 300 } }
            scene.settle()
            val anchor = labels.first { label -> shown(label)?.let { it.boundsInRoot.top >= top - 1 } == true }
            val oldId = arrival.controller.state.value.sources.first { it.label == anchor }.id
            val before = assertNotNull(shown(anchor)).boundsInRoot.bottom

            arrival.startGate.complete(Unit)
            scene.settleUntil("the first arrival rows") {
                arrival.controller.state.value.sources.firstOrNull { it.label == anchor }?.id != oldId
            }
            scene.settle()
            uniqueLabels(arrival, "during the arrival search")
            val during = assertNotNull(shown(anchor)).boundsInRoot.bottom
            near(before, during, "the scrolled row keeps its place when its grant changes")

            arrival.doneGate.complete(Unit)
            scene.settleUntil("the finished search") { arrival.controller.state.value.run { !findingSources && sourceListComplete() } }
            scene.settle()
            uniqueLabels(arrival, "after the search")
            val after = assertNotNull(shown(anchor)).boundsInRoot.bottom
            near(before, after, "the scrolled row ($anchor) keeps its place when the search finishes (during=$during before=$before after=$after)")
            assertEquals(1, scene.rows(anchor).size, "the scrolled row is listed once")
        }
    }

    @Test fun desktopKeyboardFocusStaysOnItsRowWhenItsGrantChanges() = followedByArrival { arrival ->
        arrival.scene(1280, 800, television = false).use { scene ->
            scene.settle()
            scene.focus("r05")
            scene.settle(4)
            assertTrue(scene.text(scene.focused()).contains("Source r05"))
            val oldId = arrival.controller.state.value.sources.first { it.label == "Source r05" }.id
            val before = assertNotNull(scene.row("r05")).boundsInRoot.bottom

            arrival.startGate.complete(Unit)
            scene.settleUntil("the first arrival rows") {
                arrival.controller.state.value.sources.firstOrNull { it.label == "Source r05" }?.id != oldId
            }
            scene.settle()
            uniqueLabels(arrival, "during the arrival search")
            assertTrue(scene.text(scene.focused()).contains("Source r05"), "keyboard focus stays on the same source")
            near(before, assertNotNull(scene.row("r05")).boundsInRoot.bottom, "the focused row keeps its place when its grant changes")

            arrival.doneGate.complete(Unit)
            scene.settleUntil("the finished search") { arrival.controller.state.value.run { !findingSources && sourceListComplete() } }
            scene.settle()
            uniqueLabels(arrival, "after the search")
            assertTrue(scene.text(scene.focused()).contains("Source r05"), "keyboard focus stays on the same source after the search")
            near(before, assertNotNull(scene.row("r05")).boundsInRoot.bottom, "the focused row keeps its place after the search")
            assertEquals(1, scene.rows("Source r05").size, "the focused row is listed once")
        }
    }

    @Test fun tvFocusStaysOnTheKeptRowWhenItsGrantChanges() = followedByArrival { arrival ->
        arrival.scene(1920, 1080, television = true).use { scene ->
            scene.settle(40)
            scene.settleUntil("the kept list focused") { scene.row("r06") != null && scene.focusedOrNull() != null }
            scene.pressDown()
            scene.focus("r06")
            scene.settle(40)
            assertTrue(scene.text(scene.focused()).contains("Source r06"))
            val oldId = arrival.controller.state.value.sources.first { it.label == "Source r06" }.id
            val before = assertNotNull(scene.row("r06")).boundsInRoot.bottom

            arrival.startGate.complete(Unit)
            scene.settleUntil("the first arrival rows") {
                arrival.controller.state.value.sources.firstOrNull { it.label == "Source r06" }?.id != oldId
            }
            scene.settle()
            uniqueLabels(arrival, "during the arrival search")
            assertTrue(scene.text(scene.focused()).contains("Source r06"), "TV focus stays on the kept row")
            near(before, assertNotNull(scene.row("r06")).boundsInRoot.bottom, "the focused row keeps its place when its grant changes")

            arrival.doneGate.complete(Unit)
            scene.settleUntil("the finished search") { arrival.controller.state.value.run { !findingSources && sourceListComplete() } }
            scene.settle()
            uniqueLabels(arrival, "after the search")
            assertTrue(scene.text(scene.focused()).contains("Source r06"), "TV focus stays on the kept row after the search")
            near(before, assertNotNull(scene.row("r06")).boundsInRoot.bottom, "the focused row keeps its place after the search")
            assertEquals(1, scene.rows("Source r06").size, "the focused row is listed once")
        }
    }

    @Test fun theInPlayerPickerMarksTheFreshGrantOfThePlayingRow() = runBlocking<Unit> {
        val fixture = LocalSetupFixture()
        val device = Device(fixture)
        val controller = fixture.controller { device }
        controller.local = device
        controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "owner", localMode = true,
            detail = DetailSnapshot(movie, episodes = emptyList()), detailReturnScreen = Screen.Home,
            preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")))
        try {
            ApplicationCastHost(controller).playHere(CastTarget(movie, source = cast), positionMillis = 0L)
            awaitState(what = "the cast source playing here") {
                controller.state.value.run { screen == Screen.Player && playback != null && playingSource?.id == cast.id }
            }
            while (true) {
                val job = controller.job ?: break
                job.join()
                if (controller.job === job) break
            }
            device.onSources = { publish -> SourcesOutcome(listOf(plain, best, castAgain)).also(publish) }
            controller.chooseAnotherSource()
            awaitState(what = "the in-player search") {
                controller.state.value.run { playerSources && !findingSources && sourceListComplete() && sources.any { it.label == plain.label } }
            }
            val scene = ImageComposeScene(390, 844, Density(1f), coroutineContext = UiSceneDispatcher) {
                ViptvTheme(television = false) {
                    val state by controller.state.collectAsState()
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        PlayerSourcePicker(state, television = false, tablet = false, browser = false, choose = {}, close = {}, retry = {})
                    }
                }
            }
            try {
                repeat(40) { scene.render(it * FRAME_NANOS).close(); delay(1) }
                val nodes = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
                val playingRows = nodes.filter { it.config.contains(SemanticsActions.OnClick) && it.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { text -> text.text }.contains("Source cast") }
                assertEquals(1, playingRows.size, "the playing release is listed once in the picker")
                assertTrue(playingRows.single().config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }.contains("Playing"),
                    "the fresh row carries the Playing mark")
            } finally { scene.close() }
        } finally { fixture.close(controller) }
    }
}
