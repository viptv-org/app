package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Rule
import org.viptv.app.components.UserInputRoot
import org.viptv.app.connection.*
import org.viptv.app.features.player.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.*
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import java.io.File
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class IdlePlayerCloseTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val second = 1_000_000_000L

    private inner class Idle(startPaused: Boolean = true) : AutoCloseable {
        val idle = PlayerIdle { 0L }
        var paused by mutableStateOf(startPaused)
        var closed = 0
        private var time = 0L
        private val focus = FocusRequester()
        private val scene = ImageComposeScene(390, 844, Density(1f)) {
            UserInputRoot(idle::input) {
                Box(Modifier.fillMaxSize().background(Palette.background).focusRequester(focus).focusable())
                IdlePlayerClose(idle, paused, presented = true, failed = false) { closed++ }
            }
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
        init { frame() }
        fun frame() { scene.render(time).close() }
        fun seconds(count: Int) = repeat(count) { time += second; frame() }
        fun minutes(count: Int) = seconds(count * 60)
        fun closesAt30Minutes() {
            minutes(29); seconds(59)
            assertEquals(0, closed, "still open just before 30 minutes")
            seconds(3)
            assertEquals(1, closed, "closed at 30 minutes")
        }
        fun key() { scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyUp)); frame() }
        fun press() { scene.sendPointerEvent(PointerEventType.Press, Offset(100f, 100f)); scene.sendPointerEvent(PointerEventType.Release, Offset(100f, 100f)); frame() }
        override fun close() = scene.close()
    }

    @Test fun aPausedPlayerStaysAt29MinutesAndClosesAt30() = Idle().use { player ->
        player.closesAt30Minutes()
        player.minutes(40)
        assertEquals(1, player.closed, "one close per idle window")
    }

    @Test fun aKeyAt29MinutesRestartsTheWindow() = Idle().use { player ->
        player.minutes(29)
        player.key()
        player.closesAt30Minutes()
    }

    @Test fun aTouchAt29MinutesRestartsTheWindow() = Idle().use { player ->
        player.minutes(29)
        player.press()
        player.closesAt30Minutes()
    }

    @Test fun aPlayingPlayerNeverClosesAndPausingStartsTheWindow() = Idle(startPaused = false).use { player ->
        player.minutes(60)
        assertEquals(0, player.closed)
        player.paused = true
        player.closesAt30Minutes()
    }

    @Test fun aBufferingPlayerCloses() = Idle(startPaused = false).use { player ->
        player.idle.buffering = true
        player.closesAt30Minutes()
    }

    private class ProgressHost : AutoCloseable {
        val positions = EngineRequests<Long>()
        val remote = RemoteConnection("https://watch.example", client = HttpClient(MockEngine { request ->
            assertEquals("/api/profiles/profile/progress", request.url.encodedPath)
            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            positions += body.getValue("record").jsonObject.getValue("position_millis").jsonPrimitive.long
            respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }, browserMode = false)
        override fun close() = remote.close()
    }

    private val movie = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "metadata", title = "Movie", badges = emptyList())

    private suspend fun pausedPlayer(controller: ApplicationController, host: ProgressHost): PlaybackInput {
        val input = PlaybackInput("attempt", "https://media.example/movie.mp4", profileId = "profile")
        controller.connection = host.remote
        controller.mutable.value = ApplicationState(screen = Screen.Player, playback = input, sourceTitle = movie, presentation = shown)
        controller.lastProgress = PlayerFact.Progress(833_467, 1_440_000)
        controller.pausePlayback(); controller.progressJob?.join()
        return input
    }

    private val shown = PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted)

    private fun closedNotice(state: ApplicationState, buffering: Boolean = false): String? = runBlocking {
        val controller = ApplicationController(this)
        controller.mutable.value = state.copy(screen = Screen.Player, playback = PlaybackInput("attempt", "https://media.example/movie.mp4"))
        controller.playerIdle.buffering = buffering
        controller.closeIdlePlayer()
        assertEquals(Screen.Home, controller.state.value.screen)
        controller.state.value.notice?.text
    }

    @Test fun aPausedPlayerSaysItWasPaused() =
        assertEquals("Closed after 30 minutes paused", closedNotice(ApplicationState(paused = true, presentation = shown)))

    @Test fun aBufferingPlayerSaysItHadNoActivity() =
        assertEquals("Closed after 30 minutes without activity", closedNotice(ApplicationState(presentation = shown), buffering = true))

    @Test fun aPlayerBeforeItsFirstFrameSaysItHadNoActivity() =
        assertEquals("Closed after 30 minutes without activity", closedNotice(ApplicationState(paused = true)))

    @Test fun aFailedPlayerSaysItHadNoActivity() =
        assertEquals("Closed after 30 minutes without activity",
            closedNotice(ApplicationState(paused = true, presentation = shown, playbackFailure = PlaybackFailure.Failed)))

    @Test fun anAppReturningAfter30MinutesPausedLandsOnHomeWithOneSave() = runBlocking {
        ProgressHost().use { host ->
            var clock = 1_000_000L
            val controller = ApplicationController(this)
            controller.clockMillis = { clock }
            pausedPlayer(controller, host)
            controller.suspendPlayback(); controller.appForeground(false); controller.progressJob?.join()
            clock += 29 * 60_000L
            controller.resumePlayback(); controller.appForeground(true)
            assertEquals(Screen.Player, controller.state.value.screen, "29 minutes keeps the player")
            controller.suspendPlayback(); controller.appForeground(false)
            clock += 60_000L
            controller.resumePlayback(); controller.appForeground(true); controller.progressJob?.join()
            val state = controller.state.value
            assertEquals(Screen.Home, state.screen)
            assertNull(state.playback)
            assertEquals(IdlePlayerClosedNotice, state.notice?.text)
            assertEquals(listOf(833_467L), host.positions, "one write at the paused position")
            controller.appForeground(false)
        }
    }

    @Test fun anInputBeforeLeavingRestartsTheWindowOnReturn() = runBlocking {
        ProgressHost().use { host ->
            var clock = 1_000_000L
            val controller = ApplicationController(this)
            controller.clockMillis = { clock }
            pausedPlayer(controller, host)
            controller.suspendPlayback()
            clock += 29 * 60_000L
            controller.resumePlayback()
            controller.viewerInput()
            controller.suspendPlayback()
            clock += 29 * 60_000L
            controller.resumePlayback()
            assertEquals(Screen.Player, controller.state.value.screen)
            controller.suspendPlayback()
            clock += 60_000L
            controller.resumePlayback(); controller.progressJob?.join()
            assertEquals(Screen.Home, controller.state.value.screen)
        }
    }

    @Test fun aPlayerPlayingWhenLeftResumesUntilItsWindowRunsOut() = runBlocking {
        val controller = ApplicationController(this)
        var clock = 1_000_000L
        controller.clockMillis = { clock }
        val input = PlaybackInput("attempt", "https://media.example/movie.mp4", positionMillis = 50_000)
        controller.mutable.value = ApplicationState(screen = Screen.Player, playback = input)
        controller.suspendPlayback()
        clock += 10 * 60_000L
        controller.resumePlayback()
        assertFalse(controller.state.value.paused)
        clock += 120 * 60_000L
        controller.suspendPlayback()
        clock += 29 * 60_000L
        controller.resumePlayback()
        assertEquals(Screen.Player, controller.state.value.screen, "playing time never counts toward the window")
    }

    @Test fun rendersHomeAfterTheIdleCloseOnEveryLayout() {
        val dir = System.getenv("VIPTV_IDLE_CLOSE_CAPTURE_DIR") ?: return
        listOf(Triple("phone-390", 390 to 844, false), Triple("desktop-1280", 1280 to 800, false),
            Triple("desktop-1440", 1440 to 900, false), Triple("tv-1920", 1920 to 1080, true)).forEach { (name, size, tv) ->
            listOf("before", "after", "after-inactive").forEach { state ->
                val closing = state != "before"
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val controller = ApplicationController(scope)
                controller.mutable.value = ApplicationState(screen = if (closing) Screen.Player else Screen.Home,
                    selectedProfile = "1", profiles = listOf(Profile("1", "QA", null)), home = PreviewData.home, paused = true, presentation = shown.takeIf { state != "after-inactive" },
                    playback = if (closing) PlaybackInput("attempt", "https://media.example/movie.mp4") else null)
                if (closing) controller.closeIdlePlayer()
                val scene = ImageComposeScene(size.first, size.second, Density(if (tv) 2f else 1f)) {
                    App(television = tv, desktopChrome = name.startsWith("desktop"), providedController = controller, manageControllerLifecycle = false)
                }
                try {
                    var frame = 0L
                    repeat(90) { scene.render(frame++ * 16_666_667L).close() }
                    if (closing) assertTrue(scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }.any { node ->
                        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == if (state == "after") IdlePlayerClosedNotice else IdlePlayerInactiveNotice } })
                    val image = scene.render(frame * 16_666_667L)
                    File(dir).mkdirs()
                    File(dir, "$state-$name.png").writeBytes(requireNotNull(image.encodeToData()).bytes)
                } finally { scene.close(); scope.cancel() }
            }
        }
    }
}
