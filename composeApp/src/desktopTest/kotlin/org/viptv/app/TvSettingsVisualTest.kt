package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import org.viptv.app.preview.PreviewTvSettings
import org.viptv.app.state.Screen
import org.viptv.app.theme.ViptvTheme
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvSettingsVisualTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun captureSourcesSection() = runBlocking {
        for (variant in listOf("Sources")) {
            val scene = uiScene(1920, 1080) { ViptvTheme(true) { PreviewTvSettings(variant) { _: Screen -> } } }
            try {
                repeat(10) { scene.renderFrame(it * 16_666_667L) }
                System.getenv("VIPTV_SETTINGS_CAPTURE_DIR")?.let { path ->
                    File(path).mkdirs()
                    scene.render(4_000_000_000L).use { image ->
                        image.encodeToData()!!.use { File(path, "tv-settings-$variant.png").writeBytes(it.bytes) }
                    }
                }
            } finally { scene.close() }
        }
    }
}
