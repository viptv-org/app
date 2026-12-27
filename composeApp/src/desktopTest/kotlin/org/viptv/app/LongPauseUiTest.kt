package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import org.junit.Rule
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlaybackSurface
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PlayerRestart
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import java.io.File
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class LongPauseUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val film = Card(MediaIdentity("film", "movie", emptyList()), provider_id = "addon:7", title = "The Long Road Home", badges = emptyList())

    private class Window(val name: String, val width: Int, val height: Int, val phone: Boolean)

    @Test fun playShowsAWaitAtOnceAfterThePlayerFailedWhilePaused() {
        for (window in listOf(Window("wide", 1280, 720, false), Window("narrow", 390, 844, false), Window("phone", 844, 390, true))) {
            var paused by mutableStateOf(true)
            var reopened = 0
            var restart: PlayerRestart? = null
            val input = PlaybackInput("film", "https://media.example/film.m3u8", positionMillis = 842_000, durationMillis = 3_132_000).apply {
                viewing.shown = true
                remoteRestart = { reopened++ }
            }
            val surface: PlaybackSurface = { shown, held, _, modifier, observe, _ ->
                val player = remember(shown) { PlayerRestart(shown, observe).also { restart = it } }
                Box(modifier)
                LaunchedEffect(held) { if (held || !player.played()) observe(PlayerFact.Status(if (held) "Paused" else "Playing")) }
            }
            val scene = uiScene(window.width, window.height) { ViptvTheme {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    PlayerScreen(input, paused, { paused = !paused }, {}, {}, title = film, phone = window.phone, canvasColor = Palette.background,
                        preview = PlayerFact.Progress(842_000, 3_132_000), playbackKey = "film", surface = surface, controlInsets = WindowInsets(0, 0, 0, 0))
                }
            } }
            try {
                var frame = 0L
                fun frames(count: Int) = repeat(count) { scene.renderFrame(frame); frame += 16_666_667L }
                frames(20)
                restart!!.failed(paused = true, placeMillis = 842_000)
                frames(20)
                assertFalse(spinning(scene), "${window.name}: nothing waits while paused")
                capture(scene, frame, "${window.name}-1-paused")
                scene.clickWhenReady(what = "Play") { control(scene, "Play") }
                frames(2)
                assertTrue(spinning(scene), "${window.name}: the wait shows with the press")
                assertNotNull(control(scene, "Pause"), window.name)
                assertEquals(1, reopened, window.name)
                assertFalse(texts(scene).any { it.contains("Try again") }, window.name)
                frames(18)
                capture(scene, frame, "${window.name}-2-play-pressed")
            } finally { scene.close() }
        }
    }

    private fun merged(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
    private fun texts(scene: ImageComposeScene) = merged(scene).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
    private fun spinning(scene: ImageComposeScene) = merged(scene).any {
        it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) == ProgressBarRangeInfo.Indeterminate }
    private fun control(scene: ImageComposeScene, label: String) = merged(scene).firstOrNull {
        it.config.contains(SemanticsActions.OnClick) && it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }

    private fun capture(scene: ImageComposeScene, atNanos: Long, name: String) {
        System.getenv("VIPTV_LONG_PAUSE_CAPTURE_DIR")?.let { path ->
            File(path).mkdirs()
            scene.render(atNanos).use { image -> image.encodeToData()!!.use { File(path, "$name.png").writeBytes(it.bytes) } }
        }
    }
}
