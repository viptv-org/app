package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.viptv.app.connection.DeviceCapability
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.RankingContext
import org.viptv.app.connection.SourceGroups
import org.viptv.app.connection.SourcesOutcome
import org.viptv.app.connection.interimSourceGroups
import org.viptv.app.features.details.DetailsScreen
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.DetailSourcePreview
import org.viptv.app.state.Screen
import org.viptv.app.state.backDetails
import org.viptv.app.state.backSources
import org.viptv.app.state.chooseSource
import org.viptv.app.state.closePlayer
import org.viptv.app.state.detailsBusy
import org.viptv.app.state.navigate
import org.viptv.app.state.open
import org.viptv.app.state.playSource
import org.viptv.app.state.playTitle
import org.viptv.app.state.previewDetailSources
import org.viptv.app.state.releaseDetailSourcePreview
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.EpisodeSeason
import org.viptv.engine.wire.ExternalId
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DetailsNoRedundantRefreshTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val richIdentity = MediaIdentity("tt1290", "series",
        listOf(ExternalId("imdb", "tt1290"), ExternalId("tmdb", "1290")))
    private val sparseIdentity = MediaIdentity("tt1290", "series", emptyList())
    private val series = Card(richIdentity, provider_id = "addon:1", title = "Fixture show", badges = emptyList(),
        metadata = CardMetadata(year = 2025, genres = listOf("Drama")))
    private val otherSeries = Card(MediaIdentity("tt9999", "series", emptyList()), provider_id = "addon:1",
        title = "Other show", badges = emptyList())

    private fun episode(season: Long, number: Long, progress: Double? = null, parent: MediaIdentity = richIdentity) =
        series.copy(
            identity = MediaIdentity("tt1290:$season:$number", "series", emptyList(), EpisodeCoordinates("aired", season, number)),
            parent_identity = parent,
            title = "Episode $number",
            subtitle = "S$season E$number",
            progress = progress,
            metadata = CardMetadata(runtime_minutes = 45),
        )

    private fun candidate(id: String, provider: String = "LordStreams", quality: Long = 1080) = SourceCandidate(
        id, "addon:$id", "Source $id",
        quality_height = quality,
        presentation = SourcePresentation(provider_name = provider),
    )

    private inner class Harness(
        val episodes: List<Card> = listOf(episode(1, 1), episode(1, 2)),
        var rows: (Card) -> List<SourceCandidate> = { card ->
            val tag = card.identity.episode?.episode?.toString() ?: "0"
            listOf(candidate("ep$tag-a", "LordStreams", 1080), candidate("ep$tag-b", "Comet", 720))
        },
    ) {
        val fixture = LocalSetupFixture()
        val discovered = mutableListOf<Card>()
        val detailReads = mutableListOf<Card>()
        @Volatile var sourcesGate: CompletableDeferred<Unit>? = null
        @Volatile var openGate: CompletableDeferred<Unit>? = null

        val loadedDetail = DetailSnapshot(series, episodes = episodes, seasons = listOf(EpisodeSeason(1, episodes.size.toLong(), 0)))

        val device = object : LocalConnection by fixture.local {
            override suspend fun detail(profile: String, card: Card, offset: Int): DetailSnapshot {
                detailReads += card
                return if (card.identity.id == otherSeries.identity.id) DetailSnapshot(otherSeries, episodes = emptyList())
                else loadedDetail
            }

            override suspend fun detailPage(profile: String, card: Card, offset: Int, limit: Int): DetailSnapshot {
                detailReads += card
                return loadedDetail
            }

            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                discovered += card
                sourcesGate?.await()
                val found = rows(card)
                publish(SourcesOutcome(found))
                return SourcesOutcome(found)
            }

            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources =
                RankedSources(sources, SourceGroups.of(sources.map { it.id }, sources.firstOrNull()?.id))

            override suspend fun openSource(id: String): PlaybackInput {
                openGate?.await()
                return PlaybackInput(id, "https://media.example/$id", profileId = "default")
            }

            override suspend fun profilePreferences(profile: String): PreferencesSnapshot =
                PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask"))
        }

        val controller = ApplicationController(fixture.scope, fixture.store, localFactory = { device }).also { controller ->
            controller.local = device
            controller.capability = { DeviceCapability() }
            controller.mutable.value = ApplicationState(
                screen = Screen.Details,
                selectedProfile = "default",
                localMode = true,
                detail = loadedDetail,
                detailShell = false,
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")),
            )
        }

        fun close() = fixture.close(controller)
    }

    private fun ImageComposeScene.nodes(): List<SemanticsNode> =
        semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }

    private fun ImageComposeScene.allTexts(): List<String> =
        nodes().flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    private fun ImageComposeScene.hasLoadingSkeleton(): Boolean =
        nodes().any { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it == "Loading title details" }
        }

    @Test fun quietSourceSelectionOnLoadedDetailsKeepsEpisodesVisibleAndNeverRefetchesDetails() = runBlocking<Unit> {
        val harness = Harness()
        val controller = harness.controller
        val gate = CompletableDeferred<Unit>()
        harness.sourcesGate = gate
        controller.sourceMemory.remember("default", episode(1, 1), candidate("ep1-a"))
        try {
            // Simulate a sparse continue-watching episode card whose parent_identity omits extra external IDs.
            val sparseEpisode = episode(1, 1, progress = 0.2, parent = sparseIdentity)
            controller.playTitle(sparseEpisode)
            awaitState { harness.discovered.isNotEmpty() }

            val during = controller.state.value
            assertEquals(Screen.Player, during.screen, "remembered source enters Screen.Player immediately")
            assertTrue(during.busy, "source discovery is running in the controller")
            assertFalse(during.detailsBusy(), "loaded details must not become busy/skeleton while selecting a source")
            assertNotNull(during.detail, "loaded details must remain intact")
            assertEquals(2, during.detail?.episodes?.size, "loaded episodes must remain intact")
            assertNull(during.playTapTitle, "same-title playback keeps loaded detail without playTapTitle")
            assertTrue(harness.detailReads.isEmpty(), "must not redundantly refetch title details: ${harness.detailReads}")

            // Verify DetailsScreen keeps rendering episodes and never swaps in Loading title details.
            val scene = ImageComposeScene(1280, 800, Density(1f)) {
                ViptvTheme(television = false, pointer = true) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        val state by controller.state.collectAsState()
                        DetailsScreen(
                            state.detail,
                            busy = state.detailsBusy(),
                            error = null,
                            back = {},
                            sources = {},
                            sourcePreview = state.detailSourcePreview,
                        )
                    }
                }
            }
            try {
                repeat(8) { scene.render(it * 16_666_667L).close() }
                assertFalse(scene.hasLoadingSkeleton(), "episodes must not be replaced by detail skeleton while selecting a source")
                assertTrue(scene.allTexts().any { it.contains("Episode 1") }, "episodes stay visible: ${scene.allTexts()}")
            } finally {
                scene.close()
            }
        } finally {
            gate.complete(Unit)
            harness.close()
        }
    }

    @Test fun detailsBusyStaysTrueOnlyWhileDetailsAreActuallyLoading() {
        val shell = DetailSnapshot(series, episodes = emptyList())
        val loaded = DetailSnapshot(series, episodes = listOf(episode(1, 1)))
        assertTrue(ApplicationState(screen = Screen.Details, busy = true, detail = null).detailsBusy())
        assertTrue(ApplicationState(screen = Screen.Details, busy = true, detail = shell, detailShell = true).detailsBusy())
        assertTrue(ApplicationState(screen = Screen.Sources, busy = false, detail = null, playTapTitle = series).detailsBusy())
        assertFalse(ApplicationState(screen = Screen.Details, busy = true, detail = loaded, detailShell = false).detailsBusy())
    }

    @Test fun returningFromPlaybackPreservesSourceSummaryPillWithoutResetOrRefetch() = runBlocking<Unit> {
        val harness = Harness()
        val controller = harness.controller
        try {
            controller.previewDetailSources(series)
            val initial = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.detailSourcePreview?.settled == true } }.detailSourcePreview!!
            assertEquals(listOf("ep1-a", "ep1-b"), initial.rows.map { it.id })
            assertEquals(1, harness.discovered.size)

            // Open Sources (adopts preview) and play a source into Screen.Player.
            controller.chooseSource(series)
            assertEquals(Screen.Sources, controller.state.value.screen)
            assertEquals(1, harness.discovered.size)
            controller.playSource(initial.rows.first())
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.screen == Screen.Player && it.playback != null } }

            // DetailsScreen unmounts when Screen.Player mounts and calls releaseDetailSourcePreview().
            controller.releaseDetailSourcePreview()
            assertEquals(initial, controller.state.value.detailSourcePreview,
                "entering playback must not clear detailSourcePreview")

            // Return from playback -> Sources -> back to Details.
            controller.closePlayer()
            assertEquals(Screen.Sources, controller.state.value.screen)
            controller.backSources()
            assertEquals(Screen.Details, controller.state.value.screen)

            // Remounted DetailsScreen calls previewDetailSources(series), then after progress arrives
            // previewCard switches from series to episode(1, 1). Neither must reset or refetch.
            controller.previewDetailSources(series)
            controller.previewDetailSources(episode(1, 1, progress = 0.25))
            awaitState(what = "the source preview going idle") { controller.sourcePreviewSession?.job?.isActive != true }
            assertHolds(600.milliseconds, "a single source discovery") { harness.discovered.size == 1 }

            val after = controller.state.value.detailSourcePreview
            assertNotNull(after)
            assertTrue(after.settled, "source summary pill must stay settled on return from playback")
            assertEquals(listOf("ep1-a", "ep1-b"), after.rows.map { it.id })
            assertEquals(1, harness.discovered.size, "returning from playback to the same title must not refetch sources")
        } finally {
            harness.close()
        }
    }

    @Test fun returningFromPlaybackOfAnotherEpisodeSeedsPreviewFromCompletedDiscoveryWithoutRefetch() = runBlocking<Unit> {
        val harness = Harness()
        val controller = harness.controller
        try {
            controller.previewDetailSources(series)
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.detailSourcePreview?.settled == true } }
            assertEquals(1, harness.discovered.size)

            // Choose Episode 2, wait for discovery to finish, play it, then return to Details.
            controller.chooseSource(episode(1, 2))
            withTimeout(WAIT_TIMEOUT) { controller.state.first { !it.findingSources && it.sources.isNotEmpty() } }
            assertEquals(2, harness.discovered.size)
            controller.playSource(controller.state.value.sources.first())
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.screen == Screen.Player && it.playback != null } }
            controller.releaseDetailSourcePreview()

            controller.closePlayer()
            controller.backSources()
            assertEquals(Screen.Details, controller.state.value.screen)

            // Progress now makes Episode 2 the hero resume episode.
            controller.previewDetailSources(episode(1, 2, progress = 0.35))
            awaitState(what = "the Episode 2 preview settling") {
                controller.sourcePreviewSession?.job?.isActive != true && controller.state.value.detailSourcePreview?.settled == true }
            assertHolds(600.milliseconds, "two source discoveries") { harness.discovered.size == 2 }

            val preview = controller.state.value.detailSourcePreview
            assertNotNull(preview)
            assertTrue(preview.settled)
            assertEquals(listOf("ep2-a", "ep2-b"), preview.rows.map { it.id })
            assertEquals(2, harness.discovered.size, "completed Episode 2 discovery seeds the pill without a 3rd fetch")
        } finally {
            harness.close()
        }
    }

    @Test fun detailsUiPreservesSourceSummaryPillAcrossPlayerRoundTripAndResumeCardResolution() = runBlocking<Unit> {
        val harness = Harness()
        val controller = harness.controller
        var showDetails by mutableStateOf(true)
        var frame = 0L
        val scene = ImageComposeScene(1280, 800, Density(1f)) {
            ViptvTheme(television = false, pointer = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    val state by controller.state.collectAsState()
                    if (showDetails) {
                        DetailsScreen(
                            state.detail,
                            busy = state.detailsBusy(),
                            error = null,
                            back = {},
                            sources = controller::playTitle,
                            chooseSource = controller::chooseSource,
                            sourcePreview = state.detailSourcePreview,
                            previewSources = controller::previewDetailSources,
                            cancelSourcesPreview = controller::releaseDetailSourcePreview,
                        )
                    }
                }
            }
        }
        try {
            repeat(6) { scene.render(frame++ * 16_666_667L).close() }
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.detailSourcePreview?.settled == true } }
            repeat(6) { scene.render(frame++ * 16_666_667L).close() }
            assertTrue("LordStreams · Best match" in scene.allTexts(), "pill initially populated: ${scene.allTexts()}")
            assertEquals(1, harness.discovered.size)

            // Select a source and enter Screen.Player (unmounting DetailsScreen just like App.kt does).
            controller.chooseSource(series)
            controller.playSource(controller.state.value.sources.first())
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.screen == Screen.Player && it.playback != null } }
            Snapshot.withMutableSnapshot { showDetails = false }
            repeat(4) { scene.render(frame++ * 16_666_667L).close() }

            // Return from playback and update episode 1 progress so previewCard switches from series to episode(1, 1).
            controller.closePlayer()
            controller.backSources()
            controller.mutable.value = controller.mutable.value.copy(
                detail = harness.loadedDetail.copy(episodes = listOf(episode(1, 1, progress = 0.25), episode(1, 2))),
            )
            Snapshot.withMutableSnapshot { showDetails = true }
            repeat(8) { scene.render(frame++ * 16_666_667L).close() }
            frame = scene.renderFor(600.milliseconds, from = frame)

            assertTrue("LordStreams · Best match" in scene.allTexts(),
                "pill stays populated on return from playback without reset: ${scene.allTexts()}")
            assertEquals(1, harness.discovered.size, "no redundant source refetch after returning from playback")
        } finally {
            scene.close()
            harness.close()
        }
    }

    @Test fun leavingDetailsToAnotherTitleOrHomeStillCancelsPreview() = runBlocking<Unit> {
        val harness = Harness()
        val controller = harness.controller
        try {
            controller.previewDetailSources(series)
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.detailSourcePreview?.settled == true } }
            assertNotNull(controller.state.value.detailSourcePreview)

            // Opening a different title cancels the previous title's preview.
            controller.open(otherSeries)
            assertNull(controller.state.value.detailSourcePreview, "opening another title clears the old source preview")

            // Wait for otherSeries detail, set a preview, then pop detailHistory back to series.
            withTimeout(WAIT_TIMEOUT) { controller.state.first { !it.busy } }
            controller.previewDetailSources(otherSeries)
            controller.backDetails()
            assertNull(controller.state.value.detailSourcePreview, "popping detailHistory clears the leaving title's preview")

            // Leaving Details to Home cancels the preview.
            controller.previewDetailSources(series)
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.detailSourcePreview?.settled == true } }
            controller.navigate(Screen.Home)
            controller.releaseDetailSourcePreview()
            assertNull(controller.state.value.detailSourcePreview, "navigating away from Details cancels the preview")
        } finally {
            harness.close()
        }
    }
}
