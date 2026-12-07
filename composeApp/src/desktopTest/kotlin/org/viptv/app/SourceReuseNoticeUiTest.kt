package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.features.sources.SourceReuseNotice
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class SourceReuseNoticeUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun samplePixels(bitmap: Bitmap, node: SemanticsNode, insetX: Int = 8, insetY: Int = 4): List<Int> {
        val b = node.boundsInRoot
        val x0 = (b.left.toInt() + insetX).coerceAtLeast(0)
        val x1 = (b.right.toInt() - insetX).coerceAtMost(bitmap.width - 1)
        val y0 = (b.top.toInt() + insetY).coerceAtLeast(0)
        val y1 = (b.bottom.toInt() - insetY).coerceAtMost(bitmap.height - 1)
        val pixels = ArrayList<Int>()
        for (y in y0..y1) for (x in x0..x1) pixels += bitmap.getColor(x, y)
        return pixels
    }

    @Test fun theManualOverrideAppearsAfterTheVisibleFrameBudgetAndInvokesItsAction() {
        val card = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "catalog", title = "Movie", badges = emptyList())
        var chosen = 0
        val scene = ImageComposeScene(960, 640, Density(1f)) { MaterialTheme { SourceReuseNotice(card) { chosen++ } } }
        fun button() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }.firstOrNull {
            it.config.contains(SemanticsActions.OnClick) && it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == "Choose source" }
        }
        fun draw(nanos: Long) { scene.render(nanos).close() }
        try {
            draw(0); draw(1_000_000); draw(2_000_000)
            assertNull(button())
            draw(600_000_000); draw(601_000_000)
            assertNull(button(), "600 ms of displayed frames do not expose the override")
            draw(800_000_000); draw(801_000_000)
            assertTrue(assertNotNull(button()).config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(1, chosen)
        } finally { scene.close() }
    }

    @Test fun sourceReuseNoticeUsesDarkSurfaceAndReadableTextAndAction() {
        val card = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "catalog", title = "Movie", badges = emptyList())
        val scene = ImageComposeScene(960, 640, Density(1f)) {
            ViptvTheme {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    SourceReuseNotice(card) {}
                }
            }
        }
        try {
            scene.render(0).close()
            scene.render(1_000_000).close()
            scene.render(800_000_000).close()
            val bitmap = scene.render(801_000_000).use { Bitmap.makeFromImage(it) }
            val nodes = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
            val snackbar = assertNotNull(nodes.firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == "source-reuse-notice" })
            val action = assertNotNull(nodes.firstOrNull {
                it.config.contains(SemanticsActions.OnClick) && it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { t -> t.text == "Choose source" }
            })
            val containerPixels = samplePixels(bitmap, snackbar)
            val dominant = containerPixels.groupingBy { it }.eachCount().maxBy { it.value }.key
            assertEquals(Palette.surface3.toArgb(), dominant, "SourceReuseNotice must render with dark VIPTV surface")
            assertTrue(Color(dominant).luminance() < 0.1f, "SourceReuseNotice container must not be light")
            assertTrue(containerPixels.any { Color(it).luminance() > 0.5f }, "SourceReuseNotice copy must remain readable on the dark container")
            val actionPixels = samplePixels(bitmap, action, insetX = 2, insetY = 2)
            assertTrue(actionPixels.any { Color(it).luminance() > 0.4f }, "Choose source action must contrast against the dark container")
        } finally { scene.close() }
    }
}
