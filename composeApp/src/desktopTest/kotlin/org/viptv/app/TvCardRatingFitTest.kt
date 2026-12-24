package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.features.home.TvCatalogCard
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.MediaIdentity

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@TestTimeout(300)
class TvCardRatingFitTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun surface(fontScale: Float) =
        TestSurface("tv", 960, 540, 2f, FormFactor.Television, fontScale = fontScale)

    private fun card(certification: String) = Card(
        MediaIdentity("invented-1", "movie", emptyList()), provider_id = "fixture",
        title = "Invented Film", subtitle = "2026 · 1h 32m · Drama / Mystery", badges = emptyList(),
        metadata = CardMetadata(year = 2026, runtime_minutes = 92, genres = listOf("Drama", "Mystery"), certification = certification),
    )

    private fun render(surface: TestSurface, model: Card): Bitmap {
        val scene = surface.scene(deterministicImages) {
            surface.Themed {
                Box(Modifier.fillMaxSize().background(Palette.background).padding(48.dp)) {
                    TvCatalogCard(model, 0.5f, portrait = false, focused = {}, open = {})
                }
            }
        }
        try {
            var frame = 0L
            repeat(24) { scene.renderFrame(frame++ * FRAME_NANOS) }
            return scene.render(frame * FRAME_NANOS).use { Bitmap.makeFromImage(it) }
        } finally { scene.close() }
    }

    private fun diffBounds(left: Bitmap, right: Bitmap): Rect {
        var minX = Int.MAX_VALUE; var maxX = -1; var minY = Int.MAX_VALUE; var maxY = -1
        for (y in 0 until left.height) for (x in 0 until left.width) {
            if (left.getColor(x, y) != right.getColor(x, y)) {
                minX = minOf(minX, x); maxX = maxOf(maxX, x)
                minY = minOf(minY, y); maxY = maxOf(maxY, y)
            }
        }
        return Rect(minX.toFloat(), minY.toFloat(), maxX.toFloat(), maxY.toFloat())
    }

    @Test fun theAgeRatingStaysWholeAndInsideTheCard() {
        val failures = mutableListOf<String>()
        for (scale in listOf(1f, 1.3f)) {
            val surface = surface(scale)
            val pg = render(surface, card("PG"))
            val pg13 = render(surface, card("PG-13"))
            val bounds = diffBounds(pg, pg13)
            if (bounds.width < 6f) failures += "@${scale}x: the rating badge does not widen for PG-13 ($bounds)"
            if (bounds.height > 44f) failures += "@${scale}x: the rating text wrapped onto extra lines ($bounds)"
            val cardRight = 48f * surface.density + 384f * surface.density * 0.5f
            if (bounds.right > cardRight + 2f) failures += "@${scale}x: the rating badge runs past the card edge at ${bounds.right}, card ends at $cardRight"
            val capture = System.getenv("VIPTV_RATING_CAPTURE_DIR")
            if (capture != null) {
                File(capture).mkdirs()
                val scene = surface.scene(deterministicImages) {
                    surface.Themed {
                        Box(Modifier.fillMaxSize().background(Palette.background).padding(48.dp)) {
                            TvCatalogCard(card("PG"), 0.5f, portrait = false, focused = {}, open = {})
                        }
                    }
                }
                try {
                    var frame = 0L
                    repeat(24) { scene.renderFrame(frame++ * FRAME_NANOS) }
                    scene.render(frame * FRAME_NANOS).use { image ->
                        File(capture, "card-$scale.png").writeBytes(requireNotNull(image.encodeToData()).bytes)
                    }
                } finally { scene.close() }
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }
}
