package org.viptv.app.player

import android.graphics.Bitmap
import android.graphics.Canvas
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
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Media3's real parsers and SubtitleView drawing (app#43). A text line on screen
 * is a horizontal band of white glyph pixels, so overlapping cues show as fewer bands.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SubtitleRenderingTest {
    private fun fixture(name: String) = parseSidecarCues(requireNotNull(javaClass.getResourceAsStream("/subtitles/$name")).readBytes())

    private fun renderedLines(cues: List<Cue>, width: Int = 2400, height: Int = 1080,
        preferences: ProfilePreferences = ProfilePreferences(), scale: Float = 1f, capture: String? = null, stack: Boolean = true): Int =
        glyphRows(cues, width, height, preferences, scale, capture, stack).bands

    private class GlyphRows(val bands: Int, val lowest: Int)

    private fun glyphRows(cues: List<Cue>, width: Int = 2400, height: Int = 1080,
        preferences: ProfilePreferences = ProfilePreferences(), scale: Float = 1f, capture: String? = null, stack: Boolean = true): GlyphRows {
        val bitmap = drawn(cues, width, height, preferences, scale, capture, stack)
        val row = IntArray(width)
        var bands = 0; var inside = false; var gap = 0; var lowest = -1
        for (y in 0 until height) {
            bitmap.getPixels(row, 0, width, 0, y, width, 1)
            // White glyph pixels only: a profile background box joins the lines.
            if (row.any { it ushr 24 > 0x80 && it shr 16 and 0xFF > 0xC0 }) { if (!inside) bands++; inside = true; gap = 0; lowest = y }
            else if (inside && ++gap > 3) inside = false
        }
        return GlyphRows(bands, lowest)
    }

    private fun drawn(cues: List<Cue>, width: Int = 2400, height: Int = 1080, preferences: ProfilePreferences = ProfilePreferences(),
        scale: Float = 1f, capture: String? = null, stack: Boolean = true): Bitmap {
        val view = SubtitleView(RuntimeEnvironment.getApplication())
        val caption = Media3CaptionStyle(captionLook(preferences.copy(subtitle_font_scale = scale.toDouble())))
        caption.attach(view)
        if (stack) caption.show(view, cues) else view.setCues(cues)
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, width, height)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        capture?.let { name -> System.getenv("VIPTV_SUBTITLE_CAPTURE_DIR")?.let { dir ->
            val framed = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            Canvas(framed).apply { drawColor(android.graphics.Color.DKGRAY); drawBitmap(bitmap, 0f, 0f, null) }
            File(dir, "$name.png").outputStream().use { framed.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } }
        return bitmap
    }

    private fun Bitmap.yellowRows(): IntRange? {
        val row = IntArray(width)
        val rows = (0 until height).filter { y ->
            getPixels(row, 0, width, 0, y, width, 1)
            row.any { it ushr 24 > 0x80 && it shr 16 and 0xFF > 0xC0 && it shr 8 and 0xFF > 0xC0 && it and 0xFF < 0x60 }
        }
        return rows.firstOrNull()?.let { it..rows.last() }
    }

    @Test fun twoLineCueDrawsBothLines() {
        assertEquals(2, renderedLines(fixture("multi-line-dialogue.srt").cuesAt(2_000_000)))
        assertEquals(2, renderedLines(fixture("multi-line-dialogue.vtt").cuesAt(2_000_000)))
    }

    /** WebVTT's auto line (-1) put the last line on the screen's bottom edge, under a phone's gesture bar. */
    @Test fun webVttCueKeepsTheSameBottomMarginAsSubRip() {
        val subRip = glyphRows(fixture("multi-line-dialogue.srt").cuesAt(2_000_000)).lowest
        val webVtt = glyphRows(fixture("multi-line-dialogue.vtt").cuesAt(2_000_000)).lowest
        assertTrue(subRip < 1080 * 0.95, "SubRip keeps Media3's bottom padding: $subRip")
        assertEquals(subRip, webVtt)
    }

    @Test fun overlappingSubRipCuesStackInsteadOfDrawingOverEachOther() {
        assertEquals(2, renderedLines(fixture("multi-line-dialogue.srt").cuesAt(7_000_000)))
    }

    @Test fun laterWebVttCueStacksAboveATwoLineCue() {
        assertEquals(3, renderedLines(fixture("multi-line-dialogue.vtt").cuesAt(7_000_000)))
    }

    @Test fun overlappingCuesStackWithAProfileBackgroundAndLargerText() {
        val boxed = ProfilePreferences(subtitle_background_color = "#99000000")
        assertEquals(2, renderedLines(fixture("multi-line-dialogue.srt").cuesAt(7_000_000), preferences = boxed, scale = 1.5f))
    }

    @Test fun longLineWrapsOnAPhone() {
        assertEquals(2, renderedLines(fixture("multi-line-dialogue.srt").cuesAt(10_000_000), width = 1600, height = 720, scale = 1.5f))
    }

    /** PR evidence only: `VIPTV_SUBTITLE_CAPTURE_DIR=<dir>` writes Media3's raw drawing next to the stacked one. */
    @Test fun captureOverlappingCuesBeforeAndAfter() {
        val dir = System.getenv("VIPTV_SUBTITLE_CAPTURE_DIR") ?: return
        File(dir).mkdirs()
        val srt = fixture("multi-line-dialogue.srt").cuesAt(7_000_000)
        val vtt = fixture("multi-line-dialogue.vtt").cuesAt(7_000_000)
        renderedLines(srt, capture = "android-srt-overlap-before", stack = false)
        renderedLines(srt, capture = "android-srt-overlap-after")
        renderedLines(vtt, capture = "android-vtt-overlap-before", stack = false)
        renderedLines(vtt, capture = "android-vtt-overlap-after")
        renderedLines(fixture("multi-line-dialogue.srt").cuesAt(10_000_000), width = 1600, height = 720, scale = 1.5f, capture = "android-long-line-wraps")
    }

    @Test fun aSignsTrackKeepsEachSignWhereAndHowTheScriptDrawsIt() {
        val cues = fixture("anime-signs-and-songs.ass").cuesAt(3_000_000)
        val sign = cues.single { it.text.toString() == "Ramen Shop" }
        assertEquals(480f / 1920, sign.position, .01f)
        assertEquals(300f / 1080, sign.line, .01f)
        assertEquals(Cue.ANCHOR_TYPE_START, sign.lineAnchor)
        val song = cues.single { it.text.toString() == "Running toward the morning light" }
        assertTrue(song.line < .1f, "An \\an8 song line sits at the top: ${song.line}")
        val yellow = requireNotNull(drawn(cues, capture = "android-anime-signs-3s").yellowRows()) { "The sign keeps its yellow style colour" }
        assertTrue(yellow.first >= 1080 * .25 && yellow.last < 1080 * .45, "The sign hangs from its \\pos point, not at the bottom: $yellow")
        val corner = fixture("anime-signs-and-songs.ass").cuesAt(8_000_000).single()
        assertEquals(100f / 1920, corner.position, .01f)
        assertEquals(Cue.ANCHOR_TYPE_START, corner.positionAnchor)
        assertEquals(Cue.ANCHOR_TYPE_START, corner.lineAnchor)
    }

    @Test fun theFullTrackDrawsDialogueAtTheBottomBesideTheSigns() {
        val cues = fixture("anime-full.ass").cuesAt(3_000_000)
        assertEquals(setOf("Ramen Shop", "Running toward the morning light", "Are you coming or not?"), cues.map { it.text.toString() }.toSet())
        assertTrue(glyphRows(cues, capture = "android-anime-full-3s").lowest > 1080 * .8, "Dialogue stays at the bottom")
        drawn(fixture("anime-full.ass").cuesAt(9_000_000), capture = "android-anime-full-9s")
    }

    @Test fun laterCueSitsAboveTheEarlierOneLikeMpvAndBrowsers() {
        val stacked = stackedCues(fixture("multi-line-dialogue.srt").cuesAt(7_000_000))
        assertEquals(listOf("- Home.\n- Where are you going?"), stacked.map { it.text.toString() })
    }

    @Test fun aRepeatedIdenticalCueDrawsOnce() {
        val cue = Cue.Builder().setText("Same cue from two segments").build()
        assertEquals(listOf("Same cue from two segments"), stackedCues(listOf(cue, cue.buildUpon().build())).map { it.text.toString() })
    }

    @Test fun positionedCuesKeepTheirOwnPlace() {
        val top = Cue.Builder().setText("Sign on the wall").setLine(.1f, Cue.LINE_TYPE_FRACTION).build()
        val bottom = Cue.Builder().setText("Dialogue").build()
        assertEquals(listOf(top, bottom), stackedCues(listOf(top, bottom)))
        val authored = Cue.Builder().setText("Authored WebVTT line:-4").setLine(-4f, Cue.LINE_TYPE_NUMBER).build()
        assertEquals(listOf(authored), stackedCues(listOf(authored)))
    }

    @Test fun withoutLibassTheFansubWarningIsDroppedAndTheDialogueAndSignShow() {
        val timeline = fixture("anime-hidden-warning.ass")
        assertTrue(timeline.cuesAt(500_000).isEmpty(), "every warning event is hidden")
        val shown = timeline.cuesAt(2_000_000)
        val text = shown.joinToString("\n") { it.text.toString() }
        assertTrue("Ramen Shop" in text && "hungry" in text, text)
        assertTrue("media player" !in text && "mpv" !in text, text)
        val sign = shown.single { it.text.toString() == "Ramen Shop" }
        assertEquals(.25f, sign.position, .01f)
        assertTrue(renderedLines(shown, 1920, 1080, capture = "ass-fallback-tv") >= 2)
        renderedLines(shown, 2400, 1080, capture = "ass-fallback-phone")
    }

    @Test fun stockMedia3ParsingShowsTheWarningTheCleanerDrops() {
        val bytes = requireNotNull(javaClass.getResourceAsStream("/subtitles/anime-hidden-warning.ass")).readBytes()
        val stock = parseSidecarCues(bytes, androidx.media3.extractor.text.DefaultSubtitleParserFactory()).cuesAt(2_000_000)
        assertTrue(stock.any { "media player" in it.text.toString() })
        renderedLines(stock, 1920, 1080, capture = "ass-stock-media3-tv")
        renderedLines(stock, 2400, 1080, capture = "ass-stock-media3-phone")
    }

    @Test fun aBottomInsetLiftsTheDialogueAboveIt() {
        val cue = fixture("multi-line-dialogue.srt").cuesAt(1_500_000)
        val free = glyphRows(cue, 1920, 1080).lowest
        val view = SubtitleView(RuntimeEnvironment.getApplication())
        Media3CaptionStyle(captionLook(ProfilePreferences())).run { attach(view); show(view, cue) }
        view.setPadding(0, 0, 0, 234)
        view.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1920, 1080)
        val bitmap = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val row = IntArray(1920)
        val lowest = (1079 downTo 0).first { y -> bitmap.getPixels(row, 0, 1920, 0, y, 1920, 1); row.any { it ushr 24 > 0x80 && it shr 16 and 0xFF > 0xC0 } }
        assertTrue(free > 1080 - 234, "unlifted dialogue sits in the controls band: $free")
        assertTrue(lowest < 1080 - 234, "lifted dialogue ends above the controls: $lowest")
    }
}
