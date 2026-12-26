package org.viptv.app.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.View
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.viptv.app.connection.ProfilePreferences
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w914dp-h411dp-land-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Media3CaptionOutlineTest {
    private val width = 2400
    private val height = 1080

    private fun draw(style: Media3CaptionStyle, view: SubtitleView, cues: List<Cue>): Bitmap {
        style.show(view, cues)
        return redraw(view)
    }

    private fun redraw(view: SubtitleView): Bitmap {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, width, height)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE); view.draw(Canvas(it)) }
    }

    private fun drawn(preferences: ProfilePreferences, text: CharSequence): Bitmap {
        val view = SubtitleView(RuntimeEnvironment.getApplication())
        val style = Media3CaptionStyle(captionLook(preferences)).also { it.attach(view) }
        return draw(style, view, listOf(Cue.Builder().setText(text).build()))
    }

    /** On a white frame a glyph can only show through its outline: the black run on each side of a capital I's white stem. */
    private fun outline(bitmap: Bitmap, text: (Int) -> Boolean = { it == Color.WHITE }): List<Int> {
        val pixels = IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
        fun dark(x: Int, y: Int) = pixels[y * width + x].let { Color.red(it) < 128 && Color.green(it) < 128 && Color.blue(it) < 128 }
        val columns = (0 until width).filter { x -> (0 until height).any { y -> dark(x, y) } }
        val rows = (0 until height).filter { y -> (columns.first()..columns.last()).any { x -> dark(x, y) } }
        val midRow = (rows.first() + rows.last()) / 2
        val midColumn = (columns.first() + columns.last()) / 2
        assertTrue(text(pixels[midRow * width + midColumn]), "The glyph keeps its own colour: ${Integer.toHexString(pixels[midRow * width + midColumn])}")
        fun run(positions: Iterable<Int>, at: (Int) -> Boolean) = positions.takeWhile(at).size
        return listOf(run(columns.first()..columns.last()) { dark(it, midRow) }, run(columns.last() downTo columns.first()) { dark(it, midRow) },
            run(rows.first()..rows.last()) { dark(midColumn, it) }, run(rows.last() downTo rows.first()) { dark(midColumn, it) })
    }

    private fun expected(scale: Float) = SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * height * scale * CAPTION_OUTLINE_EM

    private fun assertOutlined(sides: List<Int>, scale: Float, message: String) =
        sides.forEach { assertEquals(expected(scale), it.toFloat(), 1.2f, "$message: $sides") }

    @Test fun everyNoneOutlinesAllFourSidesInProportionToTheTextSize() {
        outlinedBackgrounds.filterNotNull().forEach { background ->
            captionScales.forEach { scale ->
                val preferences = ProfilePreferences(subtitle_background_color = background, subtitle_font_scale = scale.toDouble())
                assertOutlined(outline(drawn(preferences, "I")), scale, "$background at $scale")
            }
        }
    }

    @Test fun everyBoxReplacesTheOutline() {
        listOf("#B3FF0000", "#FFFF0000", "#FF0000").forEach { background ->
            val pixels = IntArray(width * height)
            drawn(ProfilePreferences(subtitle_background_color = background), "I").getPixels(pixels, 0, width, 0, 0, width, height)
            assertTrue(pixels.any { Color.red(it) == 255 && Color.green(it) < 90 }, "$background draws its box")
            assertTrue(pixels.none { Color.red(it) < 128 }, "$background draws no black outline")
        }
    }

    @Test fun aTextColourChoiceKeepsTheOutline() {
        val yellow = drawn(ProfilePreferences(subtitle_text_color = "#FFE16B"), "I")
        assertOutlined(outline(yellow) { it == 0xFFFFE16B.toInt() }, 1f, "yellow text")
    }

    @Test fun embeddedCueStylesKeepTheOutline() {
        val coloured = SpannableString("I").apply { setSpan(ForegroundColorSpan(Color.YELLOW), 0, 1, 0) }
        assertOutlined(outline(drawn(ProfilePreferences(), coloured)) { it == Color.YELLOW }, 1f, "authored colour")
        val backed = SpannableString("I").apply { setSpan(BackgroundColorSpan(0x4000FF00), 0, 1, 0) }
        assertOutlined(outline(drawn(ProfilePreferences(), backed)), 1f, "authored background")
        val large = SpannableString("I").apply { setSpan(RelativeSizeSpan(1.5f), 0, 1, 0) }
        assertOutlined(outline(drawn(ProfilePreferences(), large)), 1.5f, "authored size")
    }

    @Test fun rightToLeftTextIsOutlined() {
        val pixels = IntArray(width * height)
        drawn(ProfilePreferences(), "\u05E9\u05DC\u05D5\u05DD").getPixels(pixels, 0, width, 0, 0, width, height)
        assertTrue(pixels.any { it == Color.BLACK })
    }

    @Test fun theMedia3FallbackForAssIsOutlined() {
        val cues = parseSidecarCues(requireNotNull(javaClass.getResourceAsStream("/subtitles/anime-full.ass")).readBytes()).cuesAt(3_000_000)
        cues.forEach { cue ->
            val view = SubtitleView(RuntimeEnvironment.getApplication())
            val style = Media3CaptionStyle(captionLook(ProfilePreferences())).also { it.attach(view) }
            val pixels = IntArray(width * height)
            draw(style, view, listOf(cue)).getPixels(pixels, 0, width, 0, 0, width, height)
            assertTrue(pixels.count { it == Color.BLACK } > 200, "${cue.text}")
        }
    }

    @Test fun switchingTheBackgroundWhileACueIsOnScreenRestylesThatCue() {
        val view = SubtitleView(RuntimeEnvironment.getApplication())
        val box = captionLook(ProfilePreferences(subtitle_background_color = "#FFFF0000"))
        val none = captionLook(ProfilePreferences())
        val style = Media3CaptionStyle(box).also { it.attach(view) }
        val boxed = draw(style, view, listOf(Cue.Builder().setText("I").build()))
        style.show(none)
        assertOutlined(outline(redraw(view)), 1f, "Box to None")
        style.show(none.copy(scale = 1.5f))
        assertOutlined(outline(redraw(view)), 1.5f, "None at Extra large")
        style.show(box)
        assertTrue(boxed.sameAs(redraw(view)), "None back to Box draws the same box")
    }

    @Test fun aBitmapSubtitleIsDrawnAsItCame() {
        val picture = Bitmap.createBitmap(200, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3366CC.toInt()) }
        val cue = Cue.Builder().setBitmap(picture).setPosition(.4f).setLine(.8f, Cue.LINE_TYPE_FRACTION).setSize(.2f).build()
        val plain = SubtitleView(RuntimeEnvironment.getApplication()).also { it.setCues(listOf(cue)) }
        val styled = SubtitleView(RuntimeEnvironment.getApplication())
        val style = Media3CaptionStyle(captionLook(ProfilePreferences())).also { it.attach(styled) }
        val blank = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE) }
        val expected = redraw(plain)
        assertNotEquals(true, blank.sameAs(expected))
        assertTrue(expected.sameAs(draw(style, styled, listOf(cue))))
    }

    private fun styled(edge: String, background: String = CAPTION_NO_BOX) =
        ProfilePreferences(subtitle_text_color = "#FF0000", subtitle_background_color = background, subtitle_edge_style = edge)

    private fun Bitmap.count(matches: (Int) -> Boolean) =
        IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }.count(matches)

    private fun dark(pixel: Int) = Color.red(pixel) < 100 && Color.green(pixel) < 100 && Color.blue(pixel) < 100

    @Test fun aShadowFallsBelowAndToTheRightOnly() {
        val bitmap = drawn(styled("shadow"), "I")
        val pixels = IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
        fun reach(matches: (Int) -> Boolean): List<Int> {
            val at = pixels.indices.filter { matches(pixels[it]) }
            return listOf(at.minOf { it % width }, at.minOf { it / width }, at.maxOf { it % width }, at.maxOf { it / width })
        }
        val (left, top, right, bottom) = reach { it != Color.WHITE }.zip(reach { it == Color.RED }) { all, glyph -> all - glyph }
        assertTrue(right > 2 && bottom > 2 && right > -left && bottom > -top, "$left $top $right $bottom")
    }

    @Test fun noneLeavesTextBareAndABoxKeepsAChosenEdge() {
        assertEquals(0, drawn(styled("none"), "I").count(::dark))
        val box = 0xFF00FF00.toInt()
        for (edge in listOf("outline", "shadow")) {
            val bitmap = drawn(styled(edge, "#FF00FF00"), "I")
            assertTrue(bitmap.count { it == box } > 0, "$edge keeps the box")
            assertTrue(bitmap.count(::dark) > 0, "$edge is drawn in the box")
        }
        assertEquals(0, drawn(styled("auto", "#FF00FF00"), "I").count(::dark))
    }

    @Test fun changingTheEdgeWhileACueIsOnScreenRestylesThatCue() {
        val view = SubtitleView(RuntimeEnvironment.getApplication())
        val style = Media3CaptionStyle(captionLook(styled("none"))).also { it.attach(view) }
        assertEquals(0, draw(style, view, listOf(Cue.Builder().setText("I").build())).count(::dark))
        for (edge in listOf("shadow", "outline")) {
            style.show(captionLook(styled(edge)))
            assertTrue(drawn(styled(edge), "I").sameAs(redraw(view)), "$edge on the cue already shown")
        }
        style.show(captionLook(styled("none")))
        assertEquals(0, redraw(view).count(::dark))
    }

    @Test fun aLiftedPictureStaysWhereItIsAndAPictureUnderTheControlsMovesAboveThem() {
        val picture = Bitmap.createBitmap(200, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3366CC.toInt()) }
        val cue = Cue.Builder().setBitmap(picture).setPosition(.4f).setPositionAnchor(Cue.ANCHOR_TYPE_START)
            .setLine(.8f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_START).setSize(.2f).build()
        val view = SubtitleView(RuntimeEnvironment.getApplication())
        val style = Media3CaptionStyle(captionLook(ProfilePreferences())).also { it.attach(view) }
        fun reach(controlsTop: Int?, lift: Float): List<Int> {
            style.show(view, listOf(cue))
            style.place(view, subtitlePlace(width, height, 0, 0, width, height, controlsTop, lift))
            val bitmap = redraw(view)
            val pixels = IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
            val at = pixels.indices.filter { pixels[it] == 0xFF3366CC.toInt() }
            return listOf(at.minOf { it % width }, at.minOf { it / width }, at.maxOf { it % width }, at.maxOf { it / width })
        }
        val rest = reach(null, 0f)
        assertEquals(rest, reach(null, .2f))
        val clear = reach(800, .2f)
        assertTrue(clear[3] < 800, "$clear")
        assertEquals(rest[0] to rest[2], clear[0] to clear[2])
        assertEquals((rest[3] - rest[1]).toFloat(), (clear[3] - clear[1]).toFloat(), 1f, "Its size stays")
    }
}
