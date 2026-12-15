@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.test.TestScope
import org.junit.Rule
import org.viptv.app.features.live.LiveChannel
import org.viptv.app.features.live.LiveProgram
import org.viptv.app.features.live.LiveSurf
import org.viptv.app.features.live.TvLiveScreen
import org.viptv.app.features.live.surfRing
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.features.player.TvPlayerScreen
import org.viptv.app.player.PlaybackInput
import kotlin.test.*

class TvGuideFromPlayerUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val rows = surfRing.take(3).mapIndexed { index, surf ->
        LiveChannel(surf.channel.card, number = surf.number.toString(), id = surf.id,
            programs = listOf(LiveProgram("p$index", "Programme $index", -30, 30)))
    }

    private inner class Player : AutoCloseable {
        val surf = LiveSurf(TestScope()) { }.also { it.start(surfRing, "ch-3625") }
        var open by mutableStateOf(false)
        var starts = 0; var stops = 0; var closes = 0
        val tuned = mutableListOf<String>()
        private var back: (() -> Unit)? = null
        private var time = 0L
        val scene = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                Box(Modifier.fillMaxSize()) {
                    TvPlayerScreen(PlaybackInput("live", "https://media.example/live", live = true), false, {}, {}, { if (open) closes++ else open = true },
                        surf.playing!!.channel.card, TvPlaybackExtras(), null, null, null, { back = it }, playbackKey = "live", liveSurf = surf,
                        guide = if (open) ({ window ->
                            TvLiveScreen(rows, 0, { tuned += it.id; open = false }, playing = rows.first(),
                                video = { modifier -> Box(modifier.onGloballyPositioned(window)) }, resume = { open = false })
                        }) else null,
                        openGuide = { open = true },
                        surface = { _, _, _, modifier, _, _ ->
                            DisposableEffect(Unit) { starts++; onDispose { stops++ } }
                            Box(modifier.testTag("video"))
                        })
                }
            }
        }

        fun frames(count: Int = 4) = repeat(count) { time += 16_666_667L; scene.render(time).close() }
        fun press(key: Key) { scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp)) }
        fun back() = assertNotNull(back).invoke()
        private fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        fun texts() = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }
        fun video(): Rect = nodes().single { it.config.getOrNull(SemanticsProperties.TestTag) == "video" }.boundsInRoot
        fun focusedGuide(): String? = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
            ?.config?.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
        fun until(what: String, check: () -> Boolean) { if (!check()) time = (scene.renderUntil(from = time / FRAME_NANOS + 1, what = what, condition = check) - 1) * FRAME_NANOS }
        override fun close() { surf.stop(); scene.close() }
    }

    @Test fun backOpensTheGuideOnThePlayingChannelWithTheVideoInThePreview() {
        Player().use { player ->
            player.frames()
            val full = player.video()
            player.back()
            player.frames(1)
            assertTrue("Channel" in player.texts(), "Back draws the guide in the next frame: ${player.texts()}")
            player.until("the preview window") { player.video().width < full.width / 2 }
            assertTrue(player.texts().any { it.startsWith("Playing · 3625") })
            player.until("the guide's focus") { player.focusedGuide()?.startsWith("3625") == true }
            assertEquals(1 to 0, player.starts to player.stops, "the stream keeps playing; the surface only moves")
            assertEquals(0, player.closes)
        }
    }

    @Test fun okOnThePlayingChannelReturnsFullScreenOnTheSameStream() {
        Player().use { player ->
            player.frames()
            val full = player.video()
            player.press(Key.Guide)
            player.until("the guide's focus") { player.focusedGuide()?.startsWith("3625") == true }
            player.press(Key.DirectionCenter)
            player.frames(1)
            assertFalse(player.open)
            assertFalse("Channel" in player.texts(), "OK returns to full screen in the next frame")
            player.until("full screen") { player.video() == full }
            assertEquals(1 to 0, player.starts to player.stops)
            assertEquals(emptyList(), player.tuned)
        }
    }

    @Test fun backInTheGuideLeavesThePlayer() {
        Player().use { player ->
            player.frames()
            player.back()
            player.until("the guide's focus") { player.focusedGuide() != null }
            player.back()
            assertEquals(1, player.closes)
        }
    }
}
