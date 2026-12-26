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
import org.viptv.app.connection.ProfilePreferences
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

    private fun look(colour: String = "#FFFFFF", background: String = CAPTION_NO_BOX, edge: String? = null) = captionLook(
        ProfilePreferences(subtitle_text_color = colour, subtitle_background_color = background, subtitle_edge_style = edge))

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
        listOf("#FFFFFF" to Color.White, "#FFE16B" to Color(0xFFFFE16B)).forEach { (stored, colour) ->
            captionScales.forEach { scale ->
                val sides = drawn { CaptionText("I", look(stored), (22 * scale).sp) }.outline(colour)
                sides.forEach { assertEquals(22 * 3 * scale * CAPTION_OUTLINE_EM, it.toFloat(), 1.2f, "$colour at $scale: $sides") }
            }
        }
    }

    @Test fun linesNeverTouchAtAnySize() {
        captionScales.forEach { scale ->
            val pixels = drawn { CaptionText("I\nI", look(), (22 * scale).sp) }
            val inked = (0 until pixels.height).filter { y -> (0 until pixels.width).any { x -> pixels.dark(x, y) } }
            assertEquals(1, inked.zipWithNext().count { (above, below) -> below - above > 1 }, "Two separate lines at $scale")
        }
    }

    @Test fun aBoxReplacesTheOutline() {
        val all = drawn { CaptionText("I", look(background = "#FFFF0000"), 22.sp) }.colours()
        assertTrue(Color.Red in all)
        assertTrue(all.none { it.red < .5f })
    }

    @Test fun anOutlineChosenWithABoxIsDrawnInTheBox() {
        val all = drawn { CaptionText("I", look(background = "#FFFF0000", edge = "outline"), 22.sp) }.colours()
        assertTrue(Color.Red in all)
        assertTrue(Color.Black in all)
    }

    @Test fun aShadowFallsBelowAndToTheRightOnly() {
        val pixels = drawn { CaptionText("I", look("#FF0000", edge = "shadow"), 44.sp) }
        val inked = (0 until pixels.height).flatMap { y -> (0 until pixels.width).filter { x -> pixels[x, y] != Color.White }.map { it to y } }
        val text = inked.filter { (x, y) -> pixels[x, y] == Color.Red }
        fun reach(of: List<Pair<Int, Int>>) = listOf(of.minOf { it.first }, of.minOf { it.second }, of.maxOf { it.first }, of.maxOf { it.second })
        val (left, top, right, bottom) = reach(inked).zip(reach(text)) { all, glyph -> all - glyph }
        assertTrue(right > -left && bottom > -top && right > 4 && bottom > 4, "$left $top $right $bottom")
    }

    @Test fun noneLeavesTheTextBare() {
        val all = drawn { CaptionText("I", look("#FF0000", edge = "none"), 22.sp) }.colours()
        assertTrue(all.none { it.red < .9f }, "Nothing dark is drawn")
    }

    private fun PixelMap.colours() = (0 until height).flatMap { y -> (0 until width).map { x -> this[x, y] } }
}
