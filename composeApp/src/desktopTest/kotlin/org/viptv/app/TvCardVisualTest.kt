package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.viptv.app.features.home.TvCatalogCard
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import java.io.File
import org.jetbrains.skia.Bitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvCardVisualTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private fun onEdt(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)

    private fun card(poster: String?, progress: Double? = null) = Card(
        MediaIdentity("tt1", "movie", emptyList()), provider_id = "simkl", title = "Cached title",
        subtitle = "1h 52m left", badges = listOf("Simkl", "4K"), progress = progress, poster = poster,
        metadata = CardMetadata(year = 2025, runtime_minutes = 108, rating = 7.4, certification = "R"),
    )

    @Test fun unfocusedCaptionBandsDrawTheName() = onEdt {
        val surface = Surfaces.tv
        fun render(title: String): Bitmap {
            val scene = surface.scene(deterministicImages) { surface.Themed {
                Row(Modifier.padding(24.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    TvCatalogCard(card(null).copy(title = title), 1f, true, focused = {}, open = {})
                    TvCatalogCard(card(null).copy(title = title, logo = TvCardFixtures.PENDING), 1f, false, focused = {}, open = {})
                }
            } }
            try {
                repeat(8) { scene.render(it * FRAME_NANOS).close() }
                return scene.render(8 * FRAME_NANOS).use { Bitmap.makeFromImage(it) }
            } finally { scene.close() }
        }
        val named = render("Cached title")
        val blank = render("")
        fun differing(left: Int, top: Int, width: Int) = (surface.px(top) until surface.px(top + 76)).sumOf { y ->
            (surface.px(left) until surface.px(left + width)).count { x -> named.getColor(x, y) != blank.getColor(x, y) }
        }
        assertTrue(differing(24, 24 + 348, 232) > 20, "the unfocused portrait card draws its name under the art")
        assertTrue(differing(24 + 232 + 16, 24 + 216, 384) > 20, "the unfocused landscape card with a logo draws its name under the art")
    }

    @Test fun captureFocusedCards() = onEdt {
        for ((name, portrait) in listOf("tv-card-focus-portrait" to true, "tv-card-focus-wide" to false)) {
            val model = card(null, 0.42)
            val scene = ImageComposeScene(720, 560, Density(1f)) { ViptvTheme(true) {
                val requester = remember { FocusRequester() }
                LaunchedEffect(Unit) { requester.requestFocus() }
                Row(Modifier.fillMaxSize().background(Palette.background).padding(24.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    TvCatalogCard(model, 1f, portrait, Modifier.focusRequester(requester), focused = {}, open = {})
                    TvCatalogCard(model, 1f, portrait, focused = {}, open = {})
                }
            } }
            try {
                repeat(12) { scene.render(it * 16_666_667L).close(); delay(4) }
                System.getenv("VIPTV_CARD_CAPTURE_DIR")?.let { path ->
                    File(path).mkdirs()
                    scene.render(4_000_000_000L).use { image ->
                        image.encodeToData()!!.use { File(path, "$name.png").writeBytes(it.bytes) }
                    }
                }
            } finally { scene.close() }
        }
    }

    @Test fun captureEveryCardState() = onEdt {
        val states = listOf(
            "full" to card(null),
            "watched" to card(null).copy(badges = listOf("Watched", "4K")),
            "new-episode" to card(null).copy(badges = listOf("New episode", "Returning"),
                identity = MediaIdentity("tt2", "series", emptyList())),
            "new-episodes" to card(null).copy(badges = listOf("+2"), subtitle = "S1 E2 · Chapter 2",
                identity = MediaIdentity("tt6", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, 2))),
            "ended" to card(null).copy(badges = listOf("Ended"), identity = MediaIdentity("tt3", "series", emptyList())),
            "title-only" to card(null).copy(metadata = null),
            "episode" to card(null).copy(subtitle = "S1 E2 · 52m",
                identity = MediaIdentity("tt4", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, 2))),
            "live" to card(null).copy(badges = listOf("LIVE"), identity = MediaIdentity("ch1", "channel", emptyList())),
            "progress" to card(null, 0.42),
        )
        val scene = ImageComposeScene(1100, 1000, Density(1f)) { ViptvTheme(true) {
            Column(Modifier.fillMaxSize().background(Palette.background).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp)) {
                states.chunked(4).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        row.forEach { (_, model) ->
                            TvCatalogCard(model, 1f, true, focused = {}, open = {})
                        }
                    }
                }
            }
        } }
        try {
            repeat(10) { scene.render(it * 16_666_667L).close(); delay(4) }
            System.getenv("VIPTV_CARD_CAPTURE_DIR")?.let { path ->
                File(path).mkdirs()
                scene.render(4_000_000_000L).use { image ->
                    image.encodeToData()!!.use { File(path, "tv-card-states.png").writeBytes(it.bytes) }
                }
            }
        } finally { scene.close() }
    }

    @Test fun captureContinueWatchingNewEpisodes() = onEdt {
        val model = card(null).copy(title = "Fixture Show", badges = listOf("+2"), subtitle = "S1 E2 · Chapter 2",
            identity = MediaIdentity("tt100:1:2", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, 2)))
        val scene = ImageComposeScene(900, 360, Density(1f)) { ViptvTheme(true) {
            val requester = remember { FocusRequester() }
            LaunchedEffect(Unit) { requester.requestFocus() }
            Row(Modifier.fillMaxSize().background(Palette.background).padding(24.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                TvCatalogCard(model, 1f, false, Modifier.focusRequester(requester), focused = {}, open = {})
                TvCatalogCard(model.copy(badges = listOf("+1")), 1f, false, focused = {}, open = {})
            }
        } }
        try {
            repeat(12) { scene.render(it * 16_666_667L).close(); delay(4) }
            System.getenv("VIPTV_CARD_CAPTURE_DIR")?.let { path ->
                File(path).mkdirs()
                scene.render(4_000_000_000L).use { image ->
                    image.encodeToData()!!.use { File(path, "tv-card-new-episodes.png").writeBytes(it.bytes) }
                }
            }
        } finally { scene.close() }
    }

    @Test fun captureCardsWithAndWithoutArtwork() = onEdt {
        for ((name, model) in listOf(
            "tv-card-no-art" to card(null),
            "tv-card-progress" to card(null, 0.42),
        )) {
            val scene = ImageComposeScene(560, 480, Density(1f)) { ViptvTheme(true) {
                Row(Modifier.fillMaxSize().background(Palette.background).padding(24.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    TvCatalogCard(model, 1f, true, focused = {}, open = {})
                    TvCatalogCard(model, 1f, true, focused = {}, open = {})
                }
            } }
            try {
                repeat(8) { scene.render(it * 16_666_667L).close(); delay(4) }
                System.getenv("VIPTV_CARD_CAPTURE_DIR")?.let { path ->
                    File(path).mkdirs()
                    scene.render(4_000_000_000L).use { image ->
                        image.encodeToData()!!.use { File(path, "$name.png").writeBytes(it.bytes) }
                    }
                }
            } finally { scene.close() }
        }
    }
}
