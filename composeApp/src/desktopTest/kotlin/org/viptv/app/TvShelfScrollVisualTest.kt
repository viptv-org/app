package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.unit.dp
import org.viptv.app.features.home.TvHomeShelf
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvShelfScrollVisualTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private fun onEdt(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)

    private fun cards(count: Int) = (1..count).map { index ->
        Card(MediaIdentity("tt$index", "movie", emptyList()), provider_id = "simkl",
            title = "Title $index", subtitle = "Subtitle $index", badges = emptyList())
    }

    @Test fun captureShelfScrollFrames() = onEdt {
        val dir = System.getenv("VIPTV_SHELF_CAPTURE_DIR")
        val captures = linkedMapOf<String, ByteArray>()
        val requester = FocusRequester()
        val scene = uiScene(1920, 1080) { ViptvTheme(true) {
            Box(Modifier.fillMaxSize().background(Palette.background)) {
                TvHomeShelf(
                    row = HomeRow(id = "popular", title = "Popular", provider_id = "simkl", state = RowState.READY, cards = cards(14)),
                    scale = 1f, first = requester,
                    up = {}, focus = {}, open = {},
                    modifier = Modifier.padding(top = 40.dp),
                )
            }
        } }
        var frame = 0
        fun render() { scene.renderFrame(frame * 16_666_667L); frame++ }
        fun capture(name: String) {
            if (dir == null) return
            File(dir).mkdirs()
            scene.render(frame * 16_666_667L).use { image -> captures[name] = image.encodeToData()!!.bytes }
        }
        fun press(key: Key) {
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        }
        try {
            repeat(6) { render() }
            requester.requestFocus()
            repeat(6) { render() }
            capture("shelf-0-rest")
            repeat(6) { press(Key.DirectionRight); repeat(4) { render() } }
            capture("shelf-1-scrolled-out")
            press(Key.DirectionRight)
            for (step in 0..24) {
                render()
                if (step in setOf(1, 4, 8, 13, 23)) capture("shelf-2-scroll-$step")
            }
            capture("shelf-3-settled")
            repeat(3) { press(Key.DirectionLeft); repeat(5) { render() } }
            capture("shelf-4-back-start")
            for (step in 0..24) {
                render()
                if (step in setOf(1, 4, 8, 13, 23)) capture("shelf-5-back-$step")
            }
            capture("shelf-6-back-settled")
        } finally { scene.close() }
        if (dir != null) for ((name, bytes) in captures) File(dir, "$name.png").writeBytes(bytes)
    }
}