package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import org.junit.Rule
import org.viptv.app.player.*
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class CaptionTextUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun drawn(content: @Composable () -> Unit): PixelMap {
        val scene = ImageComposeScene(600, 300, Density(3f)) { ViptvTheme(false) {
            Box(Modifier.fillMaxSize().background(Color.White), contentAlignment = Alignment.Center) { content() }
        } }
        return try { scene.render().use { it.toComposeImageBitmap().toPixelMap() } } finally { scene.close() }
    }

    private fun PixelMap.dark(x: Int, y: Int) = this[x, y].let { it.red < .5f && it.green < .5f && it.blue < .5f }

    private fun PixelMap.outline(fill: Color): List<Int> {
        val columns = (0 until width).filter { x -> (0 until height).any { y -> dark(x, y) } }
        val rows = (0 until height).filter { y -> (0 until width).any { x -> dark(x, y) } }
        val x = (columns.first() + columns.last()) / 2
        val y = (rows.first() + rows.last()) / 2
        assertEquals(fill, this[x, y], "The glyph keeps its own colour")
        return listOf((columns.first()..columns.last()).takeWhile { dark(it, y) }, (columns.last() downTo columns.first()).takeWhile { dark(it, y) },
            (rows.first()..rows.last()).takeWhile { dark(x, it) }, (rows.last() downTo rows.first()).takeWhile { dark(x, it) }).map { it.size }
    }

    @Test fun noneOutlinesAllFourSidesInProportionToTheTextSize() {
        listOf(Color.White, Color(0xFFFFE16B)).forEach { colour ->
            captionScales.forEach { scale ->
                val sides = drawn { CaptionText("I", captionBacking(CAPTION_NO_BOX), colour, (22 * scale).sp) }.outline(colour)
                sides.forEach { assertEquals(22 * 3 * scale * CAPTION_OUTLINE_EM, it.toFloat(), 1.2f, "$colour at $scale: $sides") }
            }
        }
    }

    @Test fun linesNeverTouchAtAnySize() {
        captionScales.forEach { scale ->
            val pixels = drawn { CaptionText("I\nI", captionBacking(CAPTION_NO_BOX), Color.White, (22 * scale).sp) }
            val inked = (0 until pixels.height).filter { y -> (0 until pixels.width).any { x -> pixels.dark(x, y) } }
            assertEquals(1, inked.zipWithNext().count { (above, below) -> below - above > 1 }, "Two separate lines at $scale")
        }
    }

    @Test fun aBoxReplacesTheOutline() {
        val pixels = drawn { CaptionText("I", captionBacking("#FFFF0000"), Color.White, 22.sp) }
        val all = (0 until pixels.height).flatMap { y -> (0 until pixels.width).map { x -> pixels[x, y] } }
        assertTrue(Color.Red in all)
        assertTrue(all.none { it.red < .5f })
    }
}
