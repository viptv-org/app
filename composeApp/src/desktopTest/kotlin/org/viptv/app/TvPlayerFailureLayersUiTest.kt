package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.viptv.app.connection.DeviceCapability
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemotePlaybackLease
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.downloadId
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.features.player.PlayerNoticeTag
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.features.player.failureName
import org.viptv.app.features.player.TvPlayerScene
import org.viptv.app.features.player.TvPlayerScreen
import org.viptv.app.features.player.TvSkipKind
import org.viptv.app.features.player.TvSkipRange
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlaybackSurface
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.PlaybackLeaseOpener
import org.viptv.app.state.Screen
import org.viptv.app.state.chooseAnotherSource
import org.viptv.app.state.closePlayer
import org.viptv.app.state.nextFallbackSource
import org.viptv.app.state.observePlaybackFor
import org.viptv.app.state.pausePlayback
import org.viptv.app.state.playDownload
import org.viptv.app.state.playEpisode
import org.viptv.app.state.playSource
import org.viptv.app.state.playbackKey
import org.viptv.app.state.playerScreenKey
import org.viptv.app.state.retrySource
import org.viptv.app.state.tryPlaybackAgain
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import java.io.File
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalComposeUiApi::class)
@TestTimeout(180)
class TvPlayerFailureLayersUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val title = Card(MediaIdentity("fixture-film", "movie", emptyList()), provider_id = "addon:7", title = "Fixture Film", badges = emptyList())
    private val source = SourceCandidate("source-main", "addon:7", "Harbor 1080p", quality_height = 1080, delivery = "direct")
    private val backup = SourceCandidate("source-backup", "addon:7", "Harbor 720p", quality_height = 720, delivery = "direct")
    private val captureDir = System.getenv("VIPTV_TV_FAILURE_CAPTURE_DIR")?.let(::File)

    private class Store : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private enum class Wait(val failure: PlaybackFailure, val headline: String, val action: String, val download: Boolean = false) {
        Device(PlaybackFailure.DeviceStalled, "This device couldn’t show the video", "Try again"),
        Source(PlaybackFailure.Failed, "This source stopped working", "Try Harbor 720p"),
        Download(PlaybackFailure.DownloadFailed, "This download stopped working", "Try again", download = true),
    }

    @Test fun theFailurePageAfterAWaitThatRanOutHidesTheRingForDeviceSourceAndDownloadFailures() {
        val wrong = mutableListOf<String>()
        for (kind in Wait.entries) Waiting(kind).use { player ->
            player.waiting()
            player.waitOut()
            if (kind.headline !in player.labels()) wrong += "${kind.name}: the page explains the failure: ${player.labels()}"
            if (player.ring()) wrong += "${kind.name}: the failure page draws a buffering ring"
            if (player.hasTestTag(PlayerNoticeTag)) wrong += "${kind.name}: the waiting notice pill stays with the failure page"
            if (kind.failure != player.controller.state.value.playbackFailure) wrong += "${kind.name}: the failure is ${player.controller.state.value.playbackFailure}"
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
    }

    @Test fun tryingAgainBringsTheRingBackWhileItLoads() {
        for (kind in Wait.entries) Waiting(kind).use { player ->
            player.waiting()
            player.waitOut()
            assertFalse(player.ring(), "${kind.name}: no ring behind the failure page")
            player.retry()
            assertNull(player.controller.state.value.playbackFailure, "${kind.name}: the retry clears the failure")
            assertTrue(player.ring(), "${kind.name}: the ring comes back while it loads")
        }
    }

    @Test fun theFailurePageReplacesAnOpenTrackPicker() {
        val failure = mutableStateOf<PlaybackFailure?>(null)
        val scene = playerScene(input = PlaybackInput("film", "https://media.example/film", durationMillis = LENGTH),
            extras = TvPlaybackExtras(), scene = TvPlayerScene.Tracks, failure = failure)
        try {
            frames(scene, 20)
            assertTrue(nodes(scene).any { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Audio and subtitles" }, "the picker is open")
            assertTrue(ringOf(scene), "the ring shows while the stream waits")
            failure.value = PlaybackFailure.DeviceStalled
            frames(scene, 20)
            assertFalse(nodes(scene).any { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Audio and subtitles" },
                "the failure page replaces the track picker")
            assertFalse(ringOf(scene), "the failure page draws no ring over the controls")
        } finally { scene.close() }
    }

    @Test fun theFailurePageReplacesThePhoneTabletAndDesktopEpisodePicker() {
        val show = Card(MediaIdentity("fixture-show", "series", emptyList()), provider_id = "addon:7", title = "Fixture Show", badges = emptyList())
        val episode = Card(MediaIdentity("fixture-show:1:1", "series", emptyList(), EpisodeCoordinates("aired", 1, 1)),
            provider_id = "addon:7", title = "Episode 91", badges = emptyList(), parent_identity = show.identity)
        val current = episode.copy(title = "Episode 90", identity = MediaIdentity("fixture-show:1:0", "series", emptyList(),
            EpisodeCoordinates("aired", 1, 0)), parent_identity = show.identity)
        for ((name, width, height, phone) in listOf(Layout("phone", 844, 390, true), Layout("tablet", 1280, 800, true),
            Layout("desktop", 1440, 900, false))) {
            val failure = mutableStateOf<PlaybackFailure?>(null)
            val input = PlaybackInput("film", "https://media.example/film", durationMillis = LENGTH)
            val scene = uiScene(width, height) {
                ViptvTheme(television = false) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        PlayerScreen(input = input, paused = false, toggle = {}, observe = {}, close = {}, title = current,
                            phone = phone, tvExtras = TvPlaybackExtras(episodes = listOf(current, episode)), playEpisode = {},
                            retry = {}, failure = failure.value, surface = { _, _, _, _, _, _ -> })
                    }
                }
            }
            try {
                var frame = frames(scene, 20)
                frame = click(scene, "Episodes", frame)
                frame = frames(scene, 40, frame)
                assertTrue(nodes(scene).any { label(it) == "Close episodes" }, "$name: the picker is open: ${labels(scene)}")
                failure.value = PlaybackFailure.DownloadFailed
                frame = frames(scene, 20, frame)
                assertFalse(nodes(scene).any { label(it) == "Close episodes" }, "$name: the failure page replaces the episode picker")
            } finally { scene.close() }
        }
    }

    @Test fun theFailurePageDrawsNoneOfThePlayingLayersThatWereShowing() {
        val failure = mutableStateOf<PlaybackFailure?>(null)
        var surfaceActive = false
        val surface: PlaybackSurface = { _, _, _, _, _, _ ->
            DisposableEffect(Unit) { surfaceActive = true; onDispose { surfaceActive = false } }
        }
        val input = PlaybackInput("film", "https://media.example/film", durationMillis = LENGTH)
        val scene = uiScene(1920, 1080) {
            ViptvTheme(television = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    TvPlayerScreen(input = input, paused = false, toggle = {}, observe = {}, close = {}, title = title,
                        extras = TvPlaybackExtras(skips = listOf(TvSkipRange(0, 60_000, TvSkipKind.Intro))),
                        chooseSources = {}, playEpisode = null, retry = {}, backChanged = {},
                        scene = TvPlayerScene.Skip, initialFacts = waitingFacts, failure = failure.value,
                        waitNotice = "Still loading, slower than usual.", surface = surface)
                }
            }
        }
        try {
            frames(scene, 20)
            assertTrue("Skip intro" in labels(scene), "the skip prompt shows while playing: ${labels(scene)}")
            assertTrue(hasTestTag(scene, PlayerNoticeTag), "the waiting notice pill shows during the wait")
            assertTrue(surfaceActive, "the surface draws the subtitles while playing")
            assertTrue(ringOf(scene), "the ring shows while the stream waits")
            failure.value = PlaybackFailure.DownloadFailed
            frames(scene, 20)
            assertFalse("Skip intro" in labels(scene), "the failure page hides the skip prompt")
            assertFalse(hasTestTag(scene, PlayerNoticeTag), "the failure page hides the notice pill")
            assertFalse(surfaceActive, "the failure page replaces the surface that draws subtitles")
            assertFalse(ringOf(scene), "the failure page draws no ring")
        } finally { scene.close() }
    }

    private inner class Waiting(private val kind: Wait) : AutoCloseable {
        val clock = ControllerClock()
        private val network = MutableStateFlow(DownloadNetwork.None)
        private val files = MemoryDownloadFiles()
        private val store = Store()
        private val client = clock.server { request -> answer(request) }
        private val engine: DownloadEngine
        val controller: ApplicationController
        private var time = 0L
        private var observe: ((PlayerFact) -> Unit)? = null
        private val surface: PlaybackSurface = { _, _, _, _, emit, _ -> observe = emit }
        private val scene: ImageComposeScene

        init {
            val record = DownloadRecord(downloadId(PROFILE, title), PROFILE, title, "Fixture Film", DownloadState.Completed,
                bytesDone = 10, bytesTotal = 10, url = "https://cdn.test/1", addedAtMillis = FakeDownloads.NOW)
            files.write(record.fileName, ByteArray(10))
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(record))))
            val now = { FakeDownloads.NOW + clock.now.inWholeMilliseconds }
            engine = DownloadEngine(files, client, network, clock.scope, clock = now, retryDelays = listOf(10), saveDelayMillis = 10)
            controller = ApplicationController(clock.scope, store, downloads = engine).also {
                it.clockMillis = now
                it.capability = { DeviceCapability() }
                it.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
                it.leaseOpener = PlaybackLeaseOpener { remote, candidate, profile, _, position, _ ->
                    RemotePlaybackLease(PlaybackInput("stream-${candidate.id}", "https://media.example/${candidate.id}.mp4",
                        positionMillis = position ?: 0, profileId = profile, durationMillis = LENGTH), 3_600, remote, gateway = false)
                }
            }
            controller.mutable.value = if (kind.download) ApplicationState(screen = Screen.Home, selectedProfile = PROFILE,
                profiles = listOf(Profile(PROFILE, "Me", null)), sourceTitle = title, sources = listOf(source, backup),
                preferences = PreferencesSnapshot()) else ApplicationState(screen = Screen.Sources, selectedProfile = PROFILE,
                profiles = listOf(Profile(PROFILE, "Me", null)), sourceTitle = title, sources = listOf(source, backup),
                preferences = PreferencesSnapshot())
            clock.act { if (kind.download) controller.playDownload(downloadId(PROFILE, title)) else controller.playSource(source) }
            clock.until(what = "the player opens") { controller.state.value.playback != null }
            scene = uiScene(1920, 1080) {
                ViptvTheme(television = true) {
                    val state by controller.state.collectAsState()
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        val fallback = state.nextFallbackSource()
                        TvPlayerScreen(input = state.playback, paused = state.paused, toggle = controller::pausePlayback,
                            observe = { fact -> controller.observePlaybackFor(controller.state.value.playback, fact) },
                            close = controller::closePlayer, title = state.sourceTitle,
                            extras = TvPlaybackExtras(fallbackLabel = fallback?.label),
                            chooseSources = controller::chooseAnotherSource, playEpisode = controller::playEpisode,
                            retry = fallback?.let { source -> { controller.retrySource(source) } }, backChanged = {},
                            playbackKey = playerScreenKey(playbackKey(state.sourceTitle, state.playingSource), state.playbackFailure),
                            failure = state.playbackFailure, failedSource = state.playingSource?.failureName(),
                            tryAgain = controller::tryPlaybackAgain, waitNotice = state.waitNotice?.text,
                            surface = surface)
                    }
                }
            }
            frames(4)
        }

        private suspend fun MockRequestHandleScope.answer(request: HttpRequestData) = with(this) {
            val path = request.url.encodedPath
            val body = when {
                path.endsWith("/segments") -> """{"segments":[]}"""
                path.startsWith("/api/subtitles/") -> """{"scope":{"connection_id":"c1","account_id":"a1","profile_id":"$PROFILE","revision":1},"candidates":[],"providers":[],"complete":true}"""
                path.startsWith("/api/meta/") -> Json.encodeToString(DetailSnapshot.serializer(), DetailSnapshot(title, episodes = emptyList()))
                else -> "{}"
            }
            respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }

        fun frames(count: Int = 3) {
            repeat(count) {
                clock.settle()
                scene.renderFrame(time)
                time += FRAME_NANOS
            }
        }

        private fun fact(fact: PlayerFact) {
            assertNotNull(observe, "the TV player composes a surface")(fact)
        }

        fun waiting() {
            fact(PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted))
            fact(PlayerFact.Status("Playing"))
            fact(PlayerFact.Progress(600_000, LENGTH))
            fact(PlayerFact.Status("Buffering"))
            frames(20)
            assertNotNull(controller.playbackStall, "${kind.name}: the wait is armed")
            assertTrue(ring(), "${kind.name}: the ring shows while the stream waits")
        }

        fun waitOut() {
            repeat(32) {
                fact(PlayerFact.Working(loaded = 19, decoded = 100, fed = kind == Wait.Device))
                clock.pass(1.seconds)
            }
            clock.pass(2.seconds)
            assertEquals(kind.failure, controller.state.value.playbackFailure, "${kind.name}: the wait runs out")
            frames(20)
            save("failure-${kind.name.lowercase()}")
        }

        fun retry() {
            val old = controller.state.value.playback
            val action = assertNotNull(nodes().firstOrNull { text(it) == kind.action && it.config.contains(SemanticsActions.OnClick) },
                "${kind.name}: the failure page offers ${kind.action}: ${labels()}")
            action.config[SemanticsActions.OnClick].action!!.invoke()
            clock.settle()
            if (kind != Wait.Device) clock.until(what = "the retry opens", timeout = 5.seconds) {
                val now = controller.state.value.playback
                now != null && now !== old && controller.state.value.playbackFailure == null
            }
            frames(20)
            save("retry-${kind.name.lowercase()}")
        }

        fun ring(): Boolean = ringOf(scene)

        fun labels(): List<String> = nodes().map(::label).filter { it.isNotEmpty() }

        fun hasTestTag(tag: String): Boolean = nodes().any { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

        fun nodes(): List<SemanticsNode> = nodes(scene)

        private fun save(name: String) {
            val dir = captureDir ?: return
            dir.mkdirs()
            scene.render(time).use { image -> image.encodeToData()?.use { File(dir, "$name.png").writeBytes(it.bytes) } }
        }

        override fun close() {
            scene.close()
            controller.job?.cancel()
            clock.close()
            client.close()
        }
    }

    private fun playerScene(input: PlaybackInput, extras: TvPlaybackExtras, scene: TvPlayerScene = TvPlayerScene.Controls,
        failure: androidx.compose.runtime.MutableState<PlaybackFailure?>) = uiScene(1920, 1080) {
        ViptvTheme(television = true) {
            Box(Modifier.fillMaxSize().background(Palette.background)) {
                TvPlayerScreen(input = input, paused = false, toggle = {}, observe = {}, close = {}, title = title,
                    extras = extras, chooseSources = {}, playEpisode = { }, retry = {}, backChanged = {},
                    scene = scene, initialFacts = waitingFacts, failure = failure.value,
                    surface = { _, _, _, _, _, _ -> })
            }
        }
    }

    private data class Layout(val name: String, val width: Int, val height: Int, val phone: Boolean)

    private val waitingFacts = listOf(PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted),
        PlayerFact.Status("Playing"), PlayerFact.Status("Buffering"))

    private fun ringOf(scene: ImageComposeScene): Boolean = nodes(scene).any {
        it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) == ProgressBarRangeInfo.Indeterminate
    }

    private fun frames(scene: ImageComposeScene, count: Int, from: Int = 0): Int {
        repeat(count) { scene.renderFrame((from + it) * FRAME_NANOS) }
        return from + count
    }

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

    private fun text(node: SemanticsNode): String =
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

    private fun label(node: SemanticsNode): String = text(node).ifEmpty {
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()
    }

    private fun labels(scene: ImageComposeScene): List<String> = nodes(scene).map(::label).filter { it.isNotEmpty() }

    private fun hasTestTag(scene: ImageComposeScene, tag: String): Boolean =
        nodes(scene).any { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    private fun click(scene: ImageComposeScene, name: String, from: Int): Int =
        scene.clickWhenReady(what = "a clickable \"$name\"", from = from.toLong()) {
            nodes(scene).firstOrNull { text(it) == name && it.config.contains(SemanticsActions.OnClick) }
        }.toInt()

    private companion object {
        const val PROFILE = "12"
        const val LENGTH = 1_800_000L
    }
}
