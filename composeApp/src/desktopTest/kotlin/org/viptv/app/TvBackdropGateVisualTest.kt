package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import org.viptv.app.components.LocalReducedMotion
import org.viptv.app.connection.ClientPlatform
import org.viptv.app.features.home.LoadedArtwork
import org.viptv.app.features.home.TV_HERO_PRIME_TAG
import org.viptv.app.features.home.TvBillboardSelection
import org.viptv.app.features.home.TvHomeBackdrop
import org.viptv.app.features.home.TvHomeVisibility
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvBackdropGateVisualTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private fun onEdt(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)

    private val hero = Card(MediaIdentity("tt-hero", "movie", emptyList()), provider_id = "simkl",
        title = "Backdrop Hero", subtitle = "2026", badges = emptyList())
    private val picked = Card(MediaIdentity("tt-pick", "movie", emptyList()), provider_id = "simkl",
        title = "Shelf Pick", subtitle = "2024", badges = emptyList())

    @Test fun androidTvPreparesTranslationBehindTheHeroAndReleasesItBeforeNavigation() {
        val art = LoadedArtwork("pending://shelf", ColorPainter(Color.Magenta))
        val card = picked.copy(landscape = art.url)
        fun checkPreview(platform: ClientPlatform, reduced: Boolean, expected: Boolean) {
            var prepared by mutableStateOf<TvBillboardSelection?>(null)
            val scene = uiScene(320, 180) {
                CompositionLocalProvider(LocalReducedMotion provides reduced) {
                    TvHomeBackdrop(card, false, hero = hero, prepared = prepared, platform = { platform })
                }
            }
            fun priming() = scene.semanticsOwners.any { owner ->
                owner.getAllSemanticsNodes(false).any { it.config.getOrNull(SemanticsProperties.TestTag) == TV_HERO_PRIME_TAG }
            }
            var frame = 0L
            fun pixels() = scene.render(frame++ * 16_666_667L).use { image ->
                image.encodeToData()!!.use { it.bytes }
            }.also { pumpSceneEvents() }
            try {
                val resting = pixels()
                assertFalse(priming())
                prepared = TvBillboardSelection(card, portrait = false, artwork = art)
                var seen = false
                repeat(6) {
                    assertContentEquals(resting, pixels(), "Hero changed during preparation on $platform at frame $frame")
                    seen = seen || priming()
                }
                assertEquals(expected, seen)
                assertFalse(priming())
                assertFalse(scene.hasInvalidations())
            } finally { scene.close() }
        }
        checkPreview(ClientPlatform.AndroidTv, reduced = false, expected = true)
        checkPreview(ClientPlatform.AndroidTv, reduced = true, expected = false)
        checkPreview(ClientPlatform.DesktopLinux, reduced = false, expected = false)
    }

    @Test fun captureBackdropSwapFrames() = onEdt {
        val dir = System.getenv("VIPTV_BACKDROP_CAPTURE_DIR")
        val captures = linkedMapOf<String, ByteArray>()
        val browsing = mutableStateOf(false)
        val scene = uiScene(1920, 1080) { ViptvTheme(true) {
            TvHomeBackdrop(card = if (browsing.value) picked else hero, browsing = browsing.value,
                portrait = true, hero = hero)
        } }
        var frame = 0L
        fun render(steps: Int = 1) { repeat(steps) { scene.renderFrame(frame++ * 16_666_667L) } }
        fun capture(name: String) {
            if (dir == null) return
            scene.render(frame++ * 16_666_667L).use { image -> captures[name] = image.encodeToData()!!.bytes }
        }
        try {
            render(8)
            capture("backdrop-0-hero-settled")
            browsing.value = true
            render(8)
            capture("backdrop-1-mid-swap")
            render(24)
            capture("backdrop-2-browse-settled")
            browsing.value = false
            render(8)
            capture("backdrop-3-mid-return")
            render(24)
            capture("backdrop-4-hero-again")
        } finally { scene.close() }
        if (dir != null) { File(dir).mkdirs(); for ((name, bytes) in captures) File(dir, "$name.png").writeBytes(bytes) }
    }

    @Test fun captureRetainedVisibilityGate() = onEdt {
        val dir = System.getenv("VIPTV_BACKDROP_CAPTURE_DIR")
        val captures = linkedMapOf<String, ByteArray>()
        val visible = mutableStateOf(true)
        val scene = uiScene(640, 360) { ViptvTheme(true) {
            Box(Modifier.fillMaxSize().background(Color(0xFF102030))) {
                TvHomeVisibility(visible.value, 1f, 24, 450, retain = true) {
                    Box(Modifier.fillMaxSize().background(Color(0xFFE05050)))
                }
            }
        } }
        var frame = 0L
        fun render(steps: Int = 1) { repeat(steps) { scene.renderFrame(frame++ * 16_666_667L) } }
        fun capture(name: String) {
            if (dir == null) return
            scene.render(frame++ * 16_666_667L).use { image -> captures[name] = image.encodeToData()!!.bytes }
        }
        try {
            render(8)
            capture("gate-0-visible")
            visible.value = false
            render(6)
            capture("gate-1-mid-exit")
            render(24)
            capture("gate-2-hidden")
            visible.value = true
            render(6)
            capture("gate-3-mid-enter")
            render(24)
            capture("gate-4-visible-again")
        } finally { scene.close() }
        if (dir != null) { File(dir).mkdirs(); for ((name, bytes) in captures) File(dir, "$name.png").writeBytes(bytes) }
    }
}
