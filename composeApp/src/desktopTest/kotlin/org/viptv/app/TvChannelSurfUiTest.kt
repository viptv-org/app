@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Rule
import org.viptv.app.features.live.LiveSurf
import org.viptv.app.features.live.LiveSurfOverlay
import org.viptv.app.features.live.SurfSettleMillis
import org.viptv.app.features.live.surfRing
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.features.player.TvPlayerScreen
import org.viptv.app.state.StartupProgress
import org.viptv.app.state.StartupStage
import kotlin.test.*

class TvChannelSurfUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private fun ui(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)

    private inner class Player(startup: StartupProgress? = null) : AutoCloseable {
        val timers = TestScope()
        val tuned = mutableListOf<Long>()
        val surf = LiveSurf(timers) { tuned += it.number }.also { it.start(surfRing, "ch-3625") }
        private var back: (() -> Unit)? = null
        private var time = 0L
        val scene = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                Box(Modifier.fillMaxSize()) {
                    LiveSurfOverlay(surf, emptyMap(), {}, nowMillis = 0) {
                        TvPlayerScreen(null, false, {}, {}, {}, surf.playing!!.channel.card, TvPlaybackExtras(), null, null, null, { back = it },
                            playbackKey = "live", startup = startup, liveSurf = surf)
                    }
                }
            }
        }

        fun frames(count: Int = 1) = repeat(count) { time += 16_666_667L; scene.render(time).close() }
        fun press(key: Key) { scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp)) }
        fun back() = assertNotNull(back).invoke()
        fun texts(): List<String> = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
            .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { text -> text.text } }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        fun settle(millis: Long) { timers.advanceTimeBy(millis); timers.runCurrent() }
        override fun close() { surf.stop(); scene.close() }
    }

    @Test fun fiveChannelUpsDrawFiveBannersInTheirOwnFrameAndOpenOneStream() = ui {
        Player().use { player ->
            player.frames(4)
            for (number in 3626..3630) {
                player.press(Key.ChannelUp)
                player.frames(1)
                assertTrue("$number" in player.texts(), "the banner draws $number in the frame after the key: ${player.texts()}")
                player.settle(SurfSettleMillis - 100)
            }
            assertEquals(emptyList(), player.tuned)
            player.settle(100)
            assertEquals(listOf(3630L), player.tuned)
        }
    }

    @Test fun dpadSurfsAndLeftReturnsOnceTheChromeIsHidden() = ui {
        Player().use { player ->
            player.frames(4)
            player.back()
            player.frames(4)
            player.press(Key.DirectionDown)
            player.frames(1)
            assertTrue("3778" in player.texts())
            player.settle(SurfSettleMillis)
            assertEquals(listOf(3778L), player.tuned)
            player.press(Key.DirectionLeft)
            player.frames(1)
            assertEquals(listOf(3778L, 3625), player.tuned)
            assertTrue("Last  3778 NESN" in player.texts(), "${player.texts()}")
        }
    }

    @Test fun digitsOpenTheEntryBoxInTheSameFrameAndBackClearsIt() = ui {
        Player().use { player ->
            player.frames(4)
            player.press(Key.Three); player.press(Key.Seven); player.press(Key.Seven)
            player.frames(1)
            assertTrue("377–" in player.texts(), "${player.texts()}")
            assertTrue("No channel 377" in player.texts(), "${player.texts()}")
            player.press(Key.Escape)
            player.frames(1)
            player.frames(1)
            assertFalse("377–" in player.texts())
            player.settle(5_000)
            assertEquals(emptyList(), player.tuned)
            repeat(4) { player.press(Key.Nine) }
            player.frames(1)
            assertTrue("No channel 9999" in player.texts())
            assertEquals(emptyList(), player.tuned)
            player.settle(5_000)
            player.press(Key.Three); player.press(Key.Seven); player.press(Key.Six); player.press(Key.Zero)
            player.frames(1)
            assertEquals(listOf(3760L), player.tuned)
            assertTrue("Anchorage Local" in player.texts(), "${player.texts()}")
        }
    }

    @Test fun dpadSurfsWhileTheChannelIsStillOpening() = ui {
        Player(StartupProgress(StartupStage.Opening, .4f, "Opening NESN")).use { player ->
            player.frames(4)
            player.press(Key.DirectionUp)
            player.frames(1)
            assertTrue("3626" in player.texts(), "${player.texts()}")
            player.settle(SurfSettleMillis)
            assertEquals(listOf(3626L), player.tuned)
        }
    }
}
