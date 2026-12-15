package org.viptv.app

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.viptv.app.connection.*
import org.viptv.app.features.player.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerCommand
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class, ExperimentalCoroutinesApi::class)
class PlaybackEndAndFailoverTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val movie = Card(MediaIdentity("tt-movie-1", "movie", emptyList()), provider_id = "addon:1", title = "Solaris", subtitle = "2026 · 2h 04m", badges = emptyList())
    private val otherMovie = Card(MediaIdentity("tt-movie-2", "movie", emptyList()), provider_id = "addon:1", title = "Stalker", badges = emptyList())
    private val series = Card(MediaIdentity("tt-series-1", "series", emptyList()), provider_id = "addon:1", title = "Andor", badges = emptyList())
    private val finale = Card(MediaIdentity("tt-series-1:2:12", "series", emptyList(), EpisodeCoordinates("aired", 2, 12)),
        provider_id = "addon:1", title = "Jedha", subtitle = "S2 E12 · Jedha", parent_identity = series.identity, badges = emptyList())
    private val nextEpisode = Card(MediaIdentity("tt-series-1:2:13", "series", emptyList(), EpisodeCoordinates("aired", 2, 13)),
        provider_id = "addon:1", title = "Epilogue", parent_identity = series.identity, badges = emptyList())
    private val related = listOf(otherMovie)
    private val sources = listOf(
        SourceCandidate("src-1", "addon:1", "Torrentio 4K", quality_height = 2160, delivery = "direct"),
        SourceCandidate("src-2", "addon:2", "MediaFusion 1080p", quality_height = 1080, delivery = "direct"),
        SourceCandidate("src-3", "addon:3", "Comet 720p", quality_height = 720, delivery = "direct"),
    )
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    @Test fun movieEndPanelRendersReplayBackAndMoreLikeThisAcrossPhoneDesktopAndTv() {
        for (surface in listOf(Surfaces.phone, Surfaces.desktop1280, Surfaces.tv)) {
            var replayed = 0
            var details = 0
            var more = 0
            var focusManager: FocusManager? = null
            val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 8)
            val scene = surface.scene(deterministicImages) {
                surface.Themed {
                    focusManager = LocalFocusManager.current
                    PlayerScreen(
                        input = null, paused = true, toggle = {}, observe = {}, close = {},
                        title = movie, phone = surface == Surfaces.phone, television = surface.television,
                        externalFacts = facts, playbackKey = "movie-end",
                        replay = { replayed++ }, backToDetails = { details++ }, moreLikeThis = { more++ },
                    )
                }
            }
            try {
                frames(scene)
                assertTrue(facts.tryEmit(PlayerFact.Status("Playing")))
                frames(scene)
                assertFalse(hasText(scene, PlaybackEndReplayLabel), "$surface: end panel stays hidden while playing")
                assertTrue(facts.tryEmit(PlayerFact.Status("Ended")))
                scene.renderUntil(what = "$surface movie end panel") {
                    hasText(scene, PlaybackEndReplayLabel) && nodes(scene).none { label(it) in listOf("Play", "Pause") }
                }
                assertTrue(hasText(scene, PlaybackEndDetailsLabel), "$surface shows Back to details")
                assertTrue(hasText(scene, PlaybackEndMoreLikeThisLabel), "$surface shows More like this when related exist")
                assertFalse(nodes(scene).any { label(it) in listOf("Play", "Pause") }, "$surface replaces transport controls")
                if (surface.television) {
                    val focused = nodes(scene).filter { it.config.getOrNull(SemanticsProperties.Focused) == true }
                    assertTrue(focused.any { PlaybackEndReplayLabel in subtree(it) }, "TV focuses Replay first: ${focused.map(::subtree)}")
                    val fm = requireNotNull(focusManager)
                    dpad(scene, fm, Key.DirectionRight)
                    val afterRight = nodes(scene).filter { it.config.getOrNull(SemanticsProperties.Focused) == true }
                    assertTrue(afterRight.any { PlaybackEndDetailsLabel in subtree(it) }, "TV D-pad Right moves to Back to details: ${afterRight.map(::subtree)}")
                    dpad(scene, fm, Key.DirectionRight)
                    val afterSecondRight = nodes(scene).filter { it.config.getOrNull(SemanticsProperties.Focused) == true }
                    assertTrue(afterSecondRight.any { PlaybackEndMoreLikeThisLabel in subtree(it) }, "TV D-pad Right moves to More like this: ${afterSecondRight.map(::subtree)}")
                }
                click(scene, PlaybackEndDetailsLabel); frames(scene)
                click(scene, PlaybackEndMoreLikeThisLabel); frames(scene)
                click(scene, PlaybackEndReplayLabel); frames(scene)
                assertEquals(1, details, "$surface Back to details invoked")
                assertEquals(1, more, "$surface More like this invoked")
                assertEquals(1, replayed, "$surface Replay invoked")
                assertFalse(hasText(scene, PlaybackEndReplayLabel), "$surface Replay dismisses the end panel")
            } finally { scene.close() }
        }
    }

    @Test fun seriesFinaleWithoutRelatedOmitsMoreLikeThisAndTvBackLeavesCleanly() {
        for (surface in listOf(Surfaces.phone, Surfaces.tv)) {
            var details = 0
            var backHandler: (() -> Unit)? = null
            val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 8)
            val scene = surface.scene(deterministicImages) {
                surface.Themed {
                    PlayerScreen(
                        input = null, paused = true, toggle = {}, observe = {}, close = {},
                        title = finale, phone = surface == Surfaces.phone, television = surface.television,
                        tvExtras = TvPlaybackExtras(episodes = listOf(finale), nextEpisode = null),
                        playEpisode = {}, externalFacts = facts, playbackKey = "finale-end",
                        backChanged = { backHandler = it },
                        backToDetails = { details++ }, moreLikeThis = null,
                    )
                }
            }
            try {
                frames(scene)
                assertTrue(facts.tryEmit(PlayerFact.Status("Playing")))
                assertTrue(facts.tryEmit(PlayerFact.Status("Ended")))
                scene.renderUntil(what = "$surface finale end panel") { hasText(scene, PlaybackEndReplayLabel) }
                assertTrue(hasText(scene, PlaybackEndDetailsLabel))
                assertFalse(hasText(scene, PlaybackEndMoreLikeThisLabel), "$surface hides More like this when unavailable")
                backHandler!!.invoke(); frames(scene)
                assertEquals(1, details, "$surface Back navigates to details instead of dismissing to a frozen frame")
            } finally { scene.close() }
        }
    }

    @Test fun tvReplaySeeksToZeroWhenNoCustomReplayCallbackIsSupplied() {
        val seeks = mutableListOf<Long>()
        var toggled = 0
        val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 8)
        val scene = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                TvPlayerScreen(
                    input = null, paused = true, toggle = { toggled++ }, observe = {}, close = {},
                    title = movie, extras = TvPlaybackExtras(), chooseSources = null, playEpisode = null, retry = null,
                    backChanged = {}, externalFacts = facts, previewCommand = { if (it is PlayerCommand.Seek) seeks += it.positionMillis },
                    playbackKey = "tv-replay",
                )
            }
        }
        try {
            frames(scene)
            assertTrue(facts.tryEmit(PlayerFact.Status("Playing")))
            assertTrue(facts.tryEmit(PlayerFact.Status("Ended")))
            scene.renderUntil(what = "TV end panel") { hasText(scene, PlaybackEndReplayLabel) }
            click(scene, PlaybackEndReplayLabel); frames(scene)
            assertEquals(listOf(0L), seeks, "Replay seeks back to 0")
            assertEquals(1, toggled, "Replay unpauses playback")
            assertFalse(hasText(scene, PlaybackEndReplayLabel))
        } finally { scene.close() }
    }

    @Test fun endedPlaybackDoesNotFireThirtyMinutesPausedNoticeAndNavigatesToDetailsOrRelated() = runTest {
        val controller = ApplicationController(backgroundScope, store)
        val input = PlaybackInput("attempt-1", "https://media.example/movie.mp4", profileId = "profile")
        controller.mutable.value = ApplicationState(
            screen = Screen.Player,
            selectedProfile = "profile",
            sourceTitle = movie,
            detail = DetailSnapshot(movie, recommendations = related, episodes = emptyList()),
            playback = input,
            presentation = PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted),
        )
        controller.observePlaybackFor(input, PlayerFact.Status("Ended"))
        assertTrue(controller.state.value.playbackEnded)
        assertTrue(controller.state.value.paused)

        controller.closeIdlePlayer()
        assertEquals(Screen.Home, controller.state.value.screen)
        assertNull(controller.state.value.notice, "Ended playback must not fire 'Closed after 30 minutes paused'")

        controller.mutable.value = ApplicationState(
            screen = Screen.Player,
            selectedProfile = "profile",
            sourceTitle = movie,
            detail = DetailSnapshot(movie, recommendations = related, episodes = emptyList()),
            playback = input,
            playbackEnded = true,
            paused = true,
        )
        controller.openDetailsFromPlayer(focusRelated = true)
        assertEquals(Screen.Details, controller.state.value.screen)
        assertEquals(DetailFocus(related = true), controller.state.value.detailFocus)
        assertFalse(controller.state.value.playbackEnded)

        controller.mutable.value = ApplicationState(
            screen = Screen.Player,
            selectedProfile = "profile",
            sourceTitle = finale,
            detail = DetailSnapshot(series, episodes = listOf(finale), recommendations = related),
            playback = input,
            playbackEnded = true,
            paused = true,
        )
        controller.openDetailsFromPlayer(focusRelated = false)
        assertEquals(Screen.Details, controller.state.value.screen)
        assertNull(controller.state.value.detailFocus)
    }

    @Test fun trySourceOfferWalksUntriedRankedSourcesWithoutPingPongingAndResetsOnTitleChange() = runTest {
        val controller = controllerWithSources()
        controller.mutable.value = ApplicationState(
            screen = Screen.Player,
            selectedProfile = "profile",
            sourceTitle = movie,
            sources = sources,
            playingSource = sources[0],
            playback = PlaybackInput("play-1", "https://media.example/1.mp4", profileId = "profile"),
            preferences = PreferencesSnapshot(),
        )

        controller.observePlayback(PlayerFact.Failed); runCurrent()
        assertEquals(sources[1], controller.state.value.nextFallbackSource(), "First failure offers source #2")

        controller.retrySource(sources[1]); runCurrent()
        assertEquals(sources[1].id, controller.state.value.playingSource?.id)
        controller.observePlayback(PlayerFact.Failed); runCurrent()
        assertEquals(sources[2], controller.state.value.nextFallbackSource(), "Second failure offers source #3, never #1 again")

        controller.retrySource(sources[2]); runCurrent()
        assertEquals(sources[2].id, controller.state.value.playingSource?.id)
        controller.observePlayback(PlayerFact.Failed); runCurrent()
        assertNull(controller.state.value.nextFallbackSource(), "Once all ranked sources fail, no already-failed source is offered")

        controller.updateState { it.copy(sourceTitle = otherMovie, playingSource = sources[0]) }
        assertTrue(controller.state.value.failedOpens.isEmpty(), "Switching title clears failed source IDs")
        assertEquals(sources[1], controller.state.value.nextFallbackSource())

        controller.closePlayer()
    }

    @Test fun playerRouteFailurePageNeverPingPongsBackToAlreadyFailedSources() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = ApplicationController(scope, store)
        controller.mutable.value = ApplicationState(
            screen = Screen.Player,
            selectedProfile = "profile",
            sourceTitle = movie,
            sources = sources,
            playingSource = sources[0],
            failedOpens = listOf(sources[0].id),
            playbackFailure = PlaybackFailure.Failed,
            preferences = PreferencesSnapshot(),
        )
        val scene = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                val state by controller.state.collectAsState()
                PlayerRoute(state, controller, television = true, phone = false, browser = false, backChanged = {})
            }
        }
        try {
            scene.renderUntil(what = "source 2 offer") { hasText(scene, "Try ${sources[1].label}") }
            controller.mutable.value = controller.state.value.copy(
                playingSource = sources[1],
                failedOpens = listOf(sources[0].id, sources[1].id),
            )
            scene.renderUntil(what = "source 3 offer") { hasText(scene, "Try ${sources[2].label}") }
            assertFalse(hasText(scene, "Try ${sources[0].label}"), "Never ping-pongs back to source 1")

            controller.mutable.value = controller.state.value.copy(
                playingSource = sources[2],
                failedOpens = listOf(sources[0].id, sources[1].id, sources[2].id),
            )
            scene.renderUntil(what = "exhausted offers") {
                !hasText(scene, "Try ${sources[2].label}") && hasText(scene, ChooseAnotherSource)
            }
            assertFalse(hasText(scene, "Try ${sources[0].label}"))
            assertFalse(hasText(scene, "Try ${sources[1].label}"))
            assertFalse(hasText(scene, "Try ${sources[2].label}"))
        } finally {
            scene.close()
            scope.cancel()
        }
    }

    @Test fun tvUndecodableUsesSharedFailureDescriptionWithoutDolbyVisionBlameAndPreservesLiveCopy() {
        val vodScene = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                TvPlayerScreen(
                    input = null, paused = false, toggle = {}, observe = {}, close = {},
                    title = movie, extras = TvPlaybackExtras(), chooseSources = {}, playEpisode = null, retry = null,
                    backChanged = {}, initialFacts = listOf(PlayerFact.Progress(842_000, 3_132_000)),
                    failure = PlaybackFailure.Undecodable, failedSource = "Torrentio 1080p",
                )
            }
        }
        try {
            vodScene.renderUntil(what = "TV VOD undecodable failure") { hasText(vodScene, "This source stopped working") }
            val shown = texts(vodScene)
            assertTrue("This device can’t decode this stream. Choose another source to continue from 14:02." in shown, "saw $shown")
            assertFalse(shown.any { it.contains("Dolby Vision") }, "must not blame non-DV stream on Dolby Vision: $shown")
        } finally { vodScene.close() }

        val liveChannel = Card(MediaIdentity("bbc-news", "channel", emptyList()), provider_id = "xtream:1", title = "BBC News", badges = emptyList())
        val liveScene = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                TvPlayerScreen(
                    input = null, paused = false, toggle = {}, observe = {}, close = {},
                    title = liveChannel, extras = TvPlaybackExtras(), chooseSources = {}, playEpisode = null, retry = {},
                    backChanged = {}, failure = PlaybackFailure.Undecodable, failedSource = "IPTV HD",
                )
            }
        }
        try {
            liveScene.renderUntil(what = "TV live undecodable failure") { hasText(liveScene, "Can’t play this channel") }
            val shown = texts(liveScene)
            assertTrue("This device can’t decode this stream. Try again or choose another source." in shown, "saw $shown")
            assertFalse(shown.any { it.contains("Dolby Vision") }, "saw $shown")
        } finally { liveScene.close() }
    }

    @Test fun tvUpNextHidesKeepWatchingCreditsOncePlaybackHasEnded() {
        var details = 0
        val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 8)
        val credits = listOf(TvSkipRange(1_700_000, 1_790_000, TvSkipKind.Credits))
        val scene = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                TvPlayerScreen(
                    input = null, paused = false, toggle = {}, observe = {}, close = {},
                    title = finale, extras = TvPlaybackExtras(episodes = listOf(finale, nextEpisode), nextEpisode = nextEpisode, skips = credits),
                    chooseSources = null, playEpisode = {}, retry = null, backChanged = {},
                    externalFacts = facts, playbackKey = "tv-credits-ended", autoplayNext = false,
                    backToDetails = { details++ },
                )
            }
        }
        try {
            frames(scene)
            assertTrue(facts.tryEmit(PlayerFact.Status("Playing")))
            assertTrue(facts.tryEmit(PlayerFact.Progress(1_705_000, 1_800_000)))
            scene.renderUntil(what = "TV credits panel") { hasText(scene, "Keep watching credits") }
            assertTrue(hasText(scene, "Play next episode"))

            assertTrue(facts.tryEmit(PlayerFact.Status("Ended")))
            scene.renderUntil(what = "TV credits ended") { !hasText(scene, "Keep watching credits") }
            assertTrue(hasText(scene, "Play next episode"))
            assertTrue(hasText(scene, PlaybackEndDetailsLabel))
            click(scene, PlaybackEndDetailsLabel); frames(scene)
            assertEquals(1, details)
        } finally { scene.close() }
    }

    private fun TestScope.controllerWithSources(): ApplicationController {
        var opened = 0
        val client = HttpClient(MockEngine) {
            engine {
                dispatcher = StandardTestDispatcher(testScheduler)
                addHandler { request ->
                    if (request.url.encodedPath == "/api/playback" && request.method == HttpMethod.Post) {
                        opened++
                        respond(
                            """{"playback_id":"open-$opened","stream_url":"https://media.example/$opened.mp4","direct_play":true}""",
                            HttpStatusCode.OK,
                            headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    } else respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                }
            }
            configureTransport()
        }
        val controller = ApplicationController(backgroundScope, store, bestMatchNoticeMillis = 20)
        controller.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        controller.leaseOpener = PlaybackLeaseOpener { remote, candidate, profile, _, _, _ ->
            RemotePlaybackLease(
                input = PlaybackInput("lease-${candidate.id}", "https://media.example/${candidate.id}.mp4", profileId = profile),
                renewSeconds = 60L,
                remote = remote,
                gateway = false,
            )
        }
        return controller
    }

    private fun frames(scene: ImageComposeScene, count: Int = 20) {
        var time = 0L
        repeat(count) { scene.render(time).close(); time += 16_666_667L }
    }

    private fun dpad(scene: ImageComposeScene, focusManager: FocusManager, key: Key) {
        val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        assertFalse(consumed, "TV end panel must not swallow $key")
        focusManager.moveFocus(when (key) {
            Key.DirectionLeft -> FocusDirection.Left
            Key.DirectionRight -> FocusDirection.Right
            Key.DirectionUp -> FocusDirection.Up
            else -> FocusDirection.Down
        })
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        frames(scene, 6)
    }

    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    private fun label(node: SemanticsNode) = text(node).ifEmpty { node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty() }
    private fun texts(scene: ImageComposeScene) = nodes(scene).map(::text).filter { it.isNotEmpty() }
    private fun subtree(node: SemanticsNode): List<String> = flatten(node).map(::text).filter { it.isNotEmpty() }
    private fun hasText(scene: ImageComposeScene, value: String) = nodes(scene).any { text(it) == value }
    private fun click(scene: ImageComposeScene, value: String) {
        val action = nodes(scene).single { label(it) == value && it.config.contains(SemanticsActions.OnClick) }
        assertTrue(action.config[SemanticsActions.OnClick].action!!.invoke())
    }
}
