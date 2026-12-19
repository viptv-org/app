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
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Rule
import org.viptv.app.components.LocalPendingAction
import org.viptv.app.components.PENDING_PLAYBACK_LABEL
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.RankingContext
import org.viptv.app.connection.SourceGroups
import org.viptv.app.connection.SourcesOutcome
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.connection.interimSourceGroups
import org.viptv.app.features.details.DetailsScreen
import org.viptv.app.features.details.RESTART_LABEL
import org.viptv.app.features.details.TvSeasonSelector
import org.viptv.app.features.details.detailHeroActionModel
import org.viptv.app.features.details.seasonLabel
import org.viptv.app.features.home.CHOOSE_SOURCE_LABEL
import org.viptv.app.features.sources.BEST_MATCH_MARKER
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.DetailSourcePreview
import org.viptv.app.state.Screen
import org.viptv.app.state.detailsBusy
import org.viptv.app.state.open
import org.viptv.app.state.playTitle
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

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DetailsHeroUnifiedTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val showId = "tt1335001"
    private val series = Card(
        MediaIdentity(showId, "series", listOf(ExternalId("imdb", showId))),
        provider_id = "addon:21",
        title = "Frieren: Beyond Journey's End",
        description = "An elf mage reflects on mortality and companionship after the hero's party disbands.",
        landscape = "https://images.example/frieren.jpg",
        poster = "https://images.example/frieren.jpg",
        badges = listOf("4K", "HDR"),
        metadata = CardMetadata(year = 2023, runtime_minutes = 24, genres = listOf("Anime", "Fantasy"), rating = 8.9),
    )

    private fun episode(number: Long, progress: Double? = null) = series.copy(
        identity = MediaIdentity("$showId:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        parent_identity = series.identity,
        title = "Episode $number",
        progress = progress,
        metadata = CardMetadata(runtime_minutes = 44),
    )

    private val resumedEpisode = episode(3, progress = 0.4)
    private val resumingDetail = DetailSnapshot(
        series,
        episodes = (1L..5L).map { episode(it, if (it == 3L) 0.4 else null) },
        seasons = listOf(EpisodeSeason(1, 5, 0)),
    )
    private val unwatchedDetail = DetailSnapshot(
        series,
        episodes = (1L..5L).map { episode(it) },
        seasons = listOf(EpisodeSeason(1, 5, 0)),
    )
    private val movie = Card(
        MediaIdentity("tt1335002", "movie", emptyList()),
        provider_id = "addon:21",
        title = "Spirited Away",
        badges = listOf("4K"),
        progress = 0.4,
        metadata = CardMetadata(year = 2001, runtime_minutes = 125, genres = listOf("Anime", "Fantasy"), rating = 8.6),
    )

    private fun bestMatchPreview() = DetailSourcePreview(
        rows = listOf(
            SourceCandidate("s1", "addon:ls", "Source 1", quality_height = 1080, presentation = SourcePresentation(provider_name = "LordStreams")),
            SourceCandidate("s2", "addon:ls", "Source 2", quality_height = 720, presentation = SourcePresentation(provider_name = "LordStreams")),
        ),
        groups = SourceGroups.of(listOf("s1", "s2"), "s1"),
        settled = true,
    )

    private data class Layout(
        val name: String,
        val width: Int,
        val height: Int,
        val tablet: Boolean = false,
        val browser: Boolean = false,
        val television: Boolean = false,
    )

    private val layouts = listOf(
        Layout("phone", 390, 844),
        Layout("tablet", 1280, 800, tablet = true),
        Layout("desktop", 1280, 800),
        Layout("browser", 1280, 900, browser = true),
        Layout("tv", 1920, 1080, television = true),
    )

    private fun onEdt(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)

    private inner class Page(
        val layout: Layout,
        val detail: DetailSnapshot,
        val pendingAction: String? = null,
        val sourcePreview: DetailSourcePreview? = null,
        val saved: Boolean = false,
    ) : AutoCloseable {
        val played = mutableListOf<Card>()
        val chosen = mutableListOf<Card>()
        val restarted = mutableListOf<Card>()
        private var focusManager: FocusManager? = null
        private var frame = 0L

        val scene = ImageComposeScene(layout.width, layout.height, Density(1f)) {
            focusManager = LocalFocusManager.current
            ViptvTheme(television = layout.television, pointer = !layout.television) {
                CompositionLocalProvider(LocalPendingAction provides pendingAction) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        DetailsScreen(
                            detail = detail,
                            busy = false,
                            error = null,
                            back = {},
                            sources = { played += it },
                            television = layout.television,
                            tablet = layout.tablet,
                            browser = layout.browser,
                            saved = saved,
                            playFromStart = { restarted += it },
                            chooseSource = { chosen += it },
                            sourcePreview = sourcePreview,
                        )
                    }
                }
            }
        }

        suspend fun settle(what: String = "an idle details page", condition: () -> Boolean = { !scene.hasInvalidations() }) {
            repeat(12) { scene.render(frame++ * 16_666_667L).close(); yield() }
            frame = scene.awaitRender(from = frame, what = what, condition = condition)
        }

        fun press(key: Key) {
            val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            val direction = when (key) {
                Key.DirectionUp -> FocusDirection.Up
                Key.DirectionDown -> FocusDirection.Down
                Key.DirectionLeft -> FocusDirection.Left
                Key.DirectionRight -> FocusDirection.Right
                else -> null
            }
            if (!consumed && direction != null) requireNotNull(focusManager).moveFocus(direction)
        }

        fun merged(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
        fun unmerged(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
        fun texts(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        fun described(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        fun allTexts() = merged().flatMap(::texts)
        fun allDescriptions() = unmerged().flatMap(::described)
        fun playButton() = merged().firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) && texts(node).any { it == "Play" || it.startsWith("Resume") }
        }
        fun sourceControl() = merged().firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) && CHOOSE_SOURCE_LABEL in described(node)
        }
        fun resumeBar() = unmerged().firstOrNull { node ->
            val info = node.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
            info != null && info.range.endInclusive > 0f
        }
        override fun close() = scene.close()
    }

    @Test fun actionModelDerivesSharedStateForResumingAndUnwatchedTitles() {
        val resuming = detailHeroActionModel(
            card = series,
            resumeEpisode = resumedEpisode,
            saved = true,
            playPending = true,
            savePending = true,
            canRestart = true,
            sourcePreview = bestMatchPreview(),
        )
        assertEquals(resumedEpisode, resuming.playTarget)
        assertEquals("Resume S1 E3", resuming.playLabel)
        assertEquals("26m left", resuming.remainingLabel)
        assertEquals(0.4f, resuming.resumeProgress)
        assertTrue(resuming.playPending)
        assertEquals(resumedEpisode, resuming.restartTarget)
        assertEquals("Remove from My List", resuming.saveLabel)
        assertTrue(resuming.savePending)
        assertNotNull(resuming.sourcePreview)

        val movieModel = detailHeroActionModel(card = movie, canRestart = true)
        assertEquals(movie, movieModel.playTarget)
        assertEquals("Resume", movieModel.playLabel)
        assertEquals("75m left", movieModel.remainingLabel)
        assertEquals(0.4f, movieModel.resumeProgress)
        assertEquals(movie, movieModel.restartTarget)

        val unwatched = detailHeroActionModel(card = series, canRestart = true)
        assertEquals(series, unwatched.playTarget)
        assertEquals("Play", unwatched.playLabel)
        assertNull(unwatched.remainingLabel)
        assertNull(unwatched.resumeProgress)
        assertNull(unwatched.restartTarget)

        assertEquals("Specials", seasonLabel(0L))
        assertEquals("Other episodes", seasonLabel(null))
        assertEquals("Season 1", seasonLabel(1L))
    }

    @Test fun everyLayoutRendersResumeProgressBarAndHidesItWhenUnwatched() = onEdt {
        for (layout in layouts) {
            Page(layout, resumingDetail).use { page ->
                page.settle()
                val play = assertNotNull(page.playButton(), "${layout.name}: Resume button present")
                val bar = assertNotNull(page.resumeBar(), "${layout.name}: resume progress bar present")
                assertEquals(0.4f, bar.config[SemanticsProperties.ProgressBarRangeInfo].current, 0.01f,
                    "${layout.name}: progress bar carries exact fraction")
                assertTrue(bar.boundsInRoot.top >= play.boundsInRoot.top - 1f && bar.boundsInRoot.bottom <= play.boundsInRoot.bottom + 1f,
                    "${layout.name}: progress bar sits inside Play button (${bar.boundsInRoot} in ${play.boundsInRoot})")
            }
            Page(layout, unwatchedDetail).use { page ->
                page.settle()
                assertNull(page.resumeBar(), "${layout.name}: unwatched title has no resume bar")
            }
        }
    }

    @Test fun everyLayoutShowsPlayPendingIndicatorWhenPlayIsInFlight() = onEdt {
        val pendingKey = cardLookupKey(resumedEpisode)
        for (layout in layouts) {
            Page(layout, resumingDetail, pendingAction = pendingKey).use { page ->
                page.settle("${layout.name}: the pending indicator") { PENDING_PLAYBACK_LABEL in page.allDescriptions() }
                assertTrue(PENDING_PLAYBACK_LABEL in page.allDescriptions(),
                    "${layout.name}: pending play shows $PENDING_PLAYBACK_LABEL: ${page.allDescriptions()}")
            }
        }
    }

    @Test fun everyLayoutProvidesASourceControlThatOpensPickerWithoutPlaying() = onEdt {
        for (layout in layouts) {
            Page(layout, resumingDetail, sourcePreview = bestMatchPreview()).use { page ->
                page.settle()
                val control = assertNotNull(page.sourceControl(),
                    "${layout.name}: source control present (${page.allTexts()} / ${page.allDescriptions()})")
                if (layout.television) {
                    assertTrue(BEST_MATCH_MARKER in page.texts(control),
                        "tv: source button displays \"$BEST_MATCH_MARKER\": ${page.texts(control)}")
                } else if (layout.tablet || layout.browser) {
                    assertTrue("1080p" in page.allTexts(), "${layout.name}: preview quality badge renders")
                    assertTrue("LordStreams · $BEST_MATCH_MARKER" in page.allTexts(),
                        "${layout.name}: preview provider and Best match render: ${page.allTexts()}")
                }
                assertTrue(control.config[SemanticsActions.OnClick].action!!.invoke(), "${layout.name}: source control activates")
                assertEquals(listOf(resumedEpisode), page.chosen, "${layout.name}: source control opens picker for resumed episode")
                assertTrue(page.played.isEmpty(), "${layout.name}: source control never starts playback directly")
            }
        }
    }

    @Test fun tvIconButtonsShowLabelsWhenFocusedAndStayCompactWhenUnfocused() = onEdt {
        Page(layouts.first { it.television }, resumingDetail, saved = false).use { page ->
            page.settle()
            assertFalse("Add to My List" in page.allTexts(), "unfocused My List icon hides its visible label")
            assertFalse(RESTART_LABEL in page.allTexts(), "unfocused Restart icon hides its visible label")

            // Initial focus is on Play -> Right moves to Best match -> Right moves to My List.
            page.press(Key.DirectionRight)
            page.settle()
            page.press(Key.DirectionRight)
            page.settle()
            assertTrue("Add to My List" in page.allTexts(),
                "focused TV My List button shows visible label: ${page.allTexts()}")
            assertFalse(RESTART_LABEL in page.allTexts(), "unfocused Restart stays compact")

            // Right moves to Restart.
            page.press(Key.DirectionRight)
            page.settle()
            assertTrue(RESTART_LABEL in page.allTexts(),
                "focused TV Restart button shows visible label: ${page.allTexts()}")
            assertFalse("Add to My List" in page.allTexts(), "blurred My List collapses back to icon")
        }
    }

    @Test fun desktopIconButtonsShowTooltipLabelsWhenFocused() = onEdt {
        Page(layouts.first { it.name == "desktop" }, resumingDetail, saved = false).use { page ->
            page.settle()
            assertFalse("Add to My List" in page.allTexts(), "desktop My List tooltip hidden at rest")
            assertFalse(RESTART_LABEL in page.allTexts(), "desktop Restart tooltip hidden at rest")

            val myList = assertNotNull(page.merged().firstOrNull { "Add to My List" in page.described(it) })
            assertTrue(myList.config[SemanticsActions.RequestFocus].action!!.invoke(), "focus My List")
            page.settle()
            assertTrue("Add to My List" in page.allTexts(), "focused desktop My List shows tooltip: ${page.allTexts()}")

            val restart = assertNotNull(page.merged().firstOrNull { RESTART_LABEL in page.described(it) })
            assertTrue(restart.config[SemanticsActions.RequestFocus].action!!.invoke(), "focus Restart")
            page.settle()
            assertTrue(RESTART_LABEL in page.allTexts(), "focused desktop Restart shows tooltip: ${page.allTexts()}")
        }
    }

    @Test fun tvSeasonSelectorLabelsSpecialsAndOtherEpisodes() = onEdt {
        val scene = ImageComposeScene(1920, 1080, Density(1f)) {
            ViptvTheme(television = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    TvSeasonSelector(
                        seasons = listOf(0L, 1L, 2L, null),
                        active = 1L,
                        scale = 1f,
                        seasonFocus = FocusRequester(),
                        restoreEpisodes = { false },
                        select = {},
                        returnHero = {},
                        entered = {},
                    )
                }
            }
        }
        try {
            repeat(12) { scene.render(it * 16_666_667L).close(); yield() }
            val texts = scene.semanticsOwners
                .flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
            assertTrue("Specials" in texts, "season 0 reads Specials: $texts")
            assertTrue("Other episodes" in texts, "null season reads Other episodes: $texts")
            assertTrue("Season 1" in texts && "Season 2" in texts, "numbered seasons stay labelled: $texts")
            assertFalse("Season 0" in texts, "season 0 never reads Season 0: $texts")
            assertFalse("Episodes" in texts, "null season never reads Episodes: $texts")
        } finally {
            scene.close()
        }
    }

    @Test fun pressingPlayWhileDetailsIsStillLoadingPreservesTheStagedHero() = onEdt {
        for (mode in listOf("best", "ask")) {
            val fixture = LocalSetupFixture()
            val detailGate = CompletableDeferred<Unit>()
            val sourceGate = CompletableDeferred<Unit>()
            val candidate = SourceCandidate("s1", "addon:1", "Source 1")
            val device = object : LocalConnection by fixture.local {
                override suspend fun detail(profile: String, card: Card, offset: Int): DetailSnapshot {
                    detailGate.await()
                    return unwatchedDetail
                }
                override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                    sourceGate.await()
                    val outcome = SourcesOutcome(listOf(candidate))
                    publish(outcome)
                    return outcome
                }
                override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources =
                    RankedSources(sources, interimSourceGroups(sources))
            }
            val controller = fixture.controller { device }
            controller.local = device
            controller.mutable.value = ApplicationState(
                screen = Screen.Home,
                selectedProfile = "default",
                localMode = true,
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = mode)),
            )
            var frame = 0L
            val scene = ImageComposeScene(390, 844, Density(1f)) {
                val state by controller.state.collectAsState()
                ViptvTheme(pointer = true) {
                    CompositionLocalProvider(LocalPendingAction provides state.pendingAction) {
                        Box(Modifier.fillMaxSize().background(Palette.background)) {
                            DetailsScreen(
                                detail = state.detail,
                                busy = state.detailsBusy(),
                                error = state.error.takeIf { state.detail == null || state.detailShell },
                                back = {},
                                sources = controller::playTitle,
                            )
                        }
                    }
                }
            }
            try {
                controller.open(series)
                repeat(8) { scene.render(frame++ * 16_666_667L).close(); yield() }
                assertTrue(controller.state.value.detailShell, "$mode: open stages the card shell")
                assertEquals(series, controller.state.value.detail?.item)

                controller.playTitle(series)
                frame = scene.renderFor(100.milliseconds, from = frame)
                repeat(8) { scene.render(frame++ * 16_666_667L).close(); yield() }

                val duringLoad = controller.state.value
                assertNotNull(duringLoad.detail, "$mode: pressing Play during loading keeps the staged hero")
                assertTrue(duringLoad.detailShell, "$mode: detailShell stays true until the full read lands")
                assertTrue(duringLoad.detailsBusy(), "$mode: below-hero stays busy while resolving detail")
                val texts = scene.semanticsOwners
                    .flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                    .flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
                val descriptions = scene.semanticsOwners
                    .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                    .flatMap { n -> n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
                assertTrue(series.title in texts, "$mode: staged hero title remains visible instead of a full-page skeleton: $texts")
                assertTrue(PENDING_PLAYBACK_LABEL in descriptions, "$mode: Play button shows pending spinner: $descriptions")

                detailGate.complete(Unit)
                withTimeout(WAIT_TIMEOUT) { controller.state.first { !it.detailShell && it.detail?.episodes?.isNotEmpty() == true } }
                assertFalse(controller.state.value.detailShell, "$mode: full detail replaces the shell once loaded")
                sourceGate.complete(Unit)
            } finally {
                detailGate.complete(Unit)
                sourceGate.complete(Unit)
                scene.close()
                fixture.close(controller)
            }
        }
    }
}
