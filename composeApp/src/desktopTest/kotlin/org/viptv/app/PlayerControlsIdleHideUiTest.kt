@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.features.player.PlayerChromeTag
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.controlsAutoHideMillis
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.StartupProgress
import org.viptv.app.state.StartupSignals
import org.viptv.app.state.startupProgress
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import java.io.File
import kotlin.test.*

@RunWith(CaseRunner::class)
class PlayerControlsIdleHideUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    class Layout(val name: String, val width: Int, val height: Int, val phone: Boolean, val density: Float = 1f, val television: Boolean = false) {
        override fun toString() = name
    }

    private val touchLayouts = listOf(
        Layout("phone-landscape", 844, 390, phone = true),
        Layout("phone-portrait", 390, 844, phone = true),
        Layout("touch-web", 1280, 720, phone = false),
    )

    private class Player(layout: Layout, startup: StartupProgress? = null) : AutoCloseable {
        val opening: MutableState<StartupProgress?> = mutableStateOf(startup)
        val centre = Offset(layout.width / 2f, layout.height / 2f)
        val scene = ImageComposeScene(layout.width, layout.height, Density(layout.density)) {
            ViptvTheme(television = layout.television) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    PlayerScreen(null, false, {}, {}, {}, PreviewData.playerTitle, phone = layout.phone, television = layout.television,
                        canvasColor = Palette.background, startup = opening.value,
                        externalFacts = flowOf(PlayerFact.Progress(842_000, 3_132_000), PlayerFact.Status("Playing")))
                }
            }
        }
        var millis = 0L
            private set

        suspend fun until(target: Long) {
            while (millis <= target) { scene.render(millis * 1_000_000L).close(); millis += 16; delay(1) }
        }
        suspend fun advance(by: Long) = until(millis + by)
        fun chromeShown() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
            .any { it.config.getOrNull(SemanticsProperties.TestTag) == PlayerChromeTag }
        fun tap() {
            scene.sendPointerEvent(PointerEventType.Press, centre)
            scene.sendPointerEvent(PointerEventType.Release, centre)
        }
        fun capture(name: String) = System.getenv("VIPTV_CONTROLS_IDLE_CAPTURE_DIR")?.let { dir ->
            File(dir).mkdirs()
            scene.render(millis * 1_000_000L).use { image ->
                image.encodeToData()!!.use { File(dir, "$name.png").writeBytes(it.bytes) }
            }
        }
        override fun close() = scene.close()
    }

    @Test @Each("touchLayouts") fun theControlsHideFiveSecondsAfterTheFirstFrameWithoutATouch(layout: Layout): Unit = runBlocking {
        Player(layout).use { player ->
            player.until(1_000)
            assertTrue(player.chromeShown(), "${layout.name}: the controls show with the first frame")
            player.capture("${layout.name}-1s")
            player.until(controlsAutoHideMillis - 300)
            assertTrue(player.chromeShown(), "${layout.name}: the controls stay for the whole idle timer")
            player.until(controlsAutoHideMillis + 600)
            assertFalse(player.chromeShown(), "${layout.name}: the controls hide after 5 s with no touch")
            player.capture("${layout.name}-6s")
        }
    }

    @Test @Each("touchLayouts") fun theOpeningScreenHoldsTheControlsAndTheTimerStartsWhenItClears(layout: Layout): Unit = runBlocking {
        Player(layout, startupProgress(null, StartupSignals(buffering = true))).use { player ->
            player.until(1_000)
            assertFalse(player.chromeShown(), "${layout.name}: no controls sit under the opening screen")
            player.tap()
            player.advance(1_000)
            player.capture("${layout.name}-opening")
            player.opening.value = null
            val presented = player.millis
            player.advance(500)
            assertTrue(player.chromeShown(), "${layout.name}: a tap on the opening screen never hides the controls that follow it")
            player.capture("${layout.name}-presented")
            player.until(presented + controlsAutoHideMillis - 300)
            assertTrue(player.chromeShown(), "${layout.name}: the idle timer starts at the first frame, not at the opening screen")
            player.until(presented + controlsAutoHideMillis + 600)
            assertFalse(player.chromeShown(), "${layout.name}: the controls hide 5 s after the first frame")
        }
    }

    @Test @Each("touchLayouts") fun aTapBringsTheControlsBackForAnotherFiveSeconds(layout: Layout): Unit = runBlocking {
        Player(layout).use { player ->
            player.until(controlsAutoHideMillis + 600)
            assertFalse(player.chromeShown(), "${layout.name}: hidden before the tap")
            player.tap()
            player.advance(16)
            assertTrue(player.chromeShown(), "${layout.name}: the tap shows the controls in the next frame")
            val tapped = player.millis
            player.until(tapped + controlsAutoHideMillis - 300)
            assertTrue(player.chromeShown(), "${layout.name}: the tap restarts the idle timer")
            player.until(tapped + controlsAutoHideMillis + 600)
            assertFalse(player.chromeShown(), "${layout.name}: the controls hide again 5 s after the tap")
        }
    }

    @Test fun captureTelevisionSequence(): Unit = runBlocking {
        if (System.getenv("VIPTV_CONTROLS_IDLE_CAPTURE_DIR") == null) return@runBlocking
        Player(Layout("tv", 1920, 1080, phone = false, density = 2f, television = true)).use { player ->
            player.until(1_000); player.capture("tv-1s")
            player.until(controlsAutoHideMillis + 600); player.capture("tv-6s")
        }
    }
}
