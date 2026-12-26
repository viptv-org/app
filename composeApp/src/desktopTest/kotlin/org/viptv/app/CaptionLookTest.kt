package org.viptv.app

import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.player.*
import org.viptv.app.player.mpv.mpvCaptionOptions
import kotlin.math.roundToInt
import kotlin.test.*

class CaptionLookTest {
    private fun look(scale: Double = 1.0, text: String = "#FFFFFF", background: String = CAPTION_NO_BOX, edge: String? = null, lift: Int? = null) =
        captionLook(ProfilePreferences(subtitle_font_scale = scale, subtitle_text_color = text, subtitle_background_color = background,
            subtitle_edge_style = edge, subtitle_lift = lift))

    @Test fun autoOutlinesTextWithoutABoxAndNothingInOne() {
        listOf(null, "auto", "glow").forEach { stored ->
            assertEquals(CaptionEdge.Outline, look(edge = stored).edge, "$stored")
            assertEquals(CaptionEdge.None, look(edge = stored, background = "#80000000").edge, "$stored in a box")
        }
        listOf("outline" to CaptionEdge.Outline, "shadow" to CaptionEdge.Shadow, "none" to CaptionEdge.None).forEach { (stored, edge) ->
            assertEquals(edge, look(edge = stored).edge)
            assertEquals(edge, look(edge = stored, background = "#80000000").edge, "$stored in a box")
        }
    }

    @Test fun storedNumbersStayInRange() {
        assertEquals(listOf(0f, 0f, .1f, .4f, .4f), listOf(null, -5, 10, 40, 90).map { look(lift = it).lift })
        assertEquals(listOf(.5f, 1f, 2f), listOf(-10.0, Double.NaN, 100.0).map { look(scale = it).scale })
        assertEquals(CAPTION_WHITE, look(text = "yellow").text)
    }

    @Test fun onlyAColourOrABoxReplacesAFilesOwnColours() {
        assertFalse(look(scale = 1.5, edge = "shadow", lift = 20).replacesAuthoredColours)
        assertTrue(look(text = "#FFE16B").replacesAuthoredColours)
        assertTrue(look(background = "#40000000").replacesAuthoredColours)
    }

    @Test fun textRisesByItsLiftAndNeverSitsUnderTheControlsOrPastTheMiddle() {
        assertEquals(.05f, captionRise(.05f, 0f, 0f), .0001f)
        assertEquals(.25f, captionRise(.05f, .2f, 0f), .0001f)
        assertEquals(.35f, captionRise(.05f, .1f, 1f / 3, gap = .025f), .001f, "The controls are higher than the lift")
        assertEquals(.25f, captionRise(.05f, .2f, .1f), .0001f, "The lift already clears the controls")
        assertEquals(.5f, captionRise(.05f, .4f, .5f), .0001f)
        assertEquals(0f, captionCovered(0f, 1080f, null))
        assertEquals(.25f, captionCovered(100f, 1000f, 850f))
        assertEquals(.5f, captionCovered(0f, 1000f, 100f))
        assertEquals(0f, captionCovered(0f, 1000f, 1200f))
    }

    @Test fun libmpvDrawsTheWholeLook() {
        val plain = mpvCaptionOptions(look())
        assertEquals(mapOf("sub-scale" to "1.0", "sub-color" to "#FFFFFFFF", "sub-ass-override" to "scale", "sub-back-color" to "#00000000",
            "sub-border-style" to "outline-and-shadow", "sub-border-size" to "1.65", "sub-shadow-offset" to "0.0", "sub-pos" to "100.0",
            "sub-margin-y" to "34"), plain)
        fun changed(look: CaptionLook, covered: Float = 0f) = mpvCaptionOptions(look, covered).filter { (key, value) -> plain[key] != value }
        assertEquals(mapOf("sub-back-color" to "#FF000000", "sub-border-size" to "0.0", "sub-shadow-offset" to "2.28"), changed(look(edge = "shadow")))
        assertEquals(mapOf("sub-border-size" to "0.0"), changed(look(edge = "none")))
        assertEquals(mapOf("sub-color" to "#FFFFE16B", "sub-ass-override" to "force"), changed(look(text = "#FFE16B")))
        assertEquals(mapOf("sub-ass-override" to "force", "sub-back-color" to "#40000000", "sub-border-style" to "background-box"),
            changed(look(background = "#40000000", edge = "outline")))
        assertEquals(mapOf("sub-ass-override" to "force", "sub-back-color" to "#40000000", "sub-border-style" to "background-box",
            "sub-border-size" to "0.0"), changed(look(background = "#40000000", edge = "shadow")), "libmpv has no shadow with a box")
        assertEquals(mapOf("sub-margin-y" to "178"), changed(look(lift = 20)))
        assertEquals(mapOf("sub-scale" to "1.5", "sub-margin-y" to "${((34 * 1.5 / 720 + .2) * 720 / 1.5).roundToInt()}"), changed(look(scale = 1.5, lift = 20)),
            "The same share of the player at every size")
    }

    @Test fun libmpvMovesEverythingAboveTheControlsAndTextByWhatIsLeft() {
        val covered = mpvCaptionOptions(look(lift = 20), covered = .25f)
        assertEquals("75.0", covered["sub-pos"])
        val margin = covered.getValue("sub-margin-y").toInt()
        assertEquals(captionRise(34f / 720, .2f, .25f), .25f + margin / 720f, .001f)
        assertEquals("0", mpvCaptionOptions(look(lift = 40), covered = .5f)["sub-margin-y"], "Half the player is the limit")
    }

    @Test fun webCuesTakeTheEdgeAndTheNearestLine() {
        fun css(look: CaptionLook) = browserCaptionDeclarations(look)
        assertEquals("background-color:transparent;text-shadow:0.06em 0.06em 0.06em #000;", css(look(edge = "shadow")))
        assertEquals("background-color:transparent;", css(look(edge = "none")))
        assertEquals("background-color:#00000080;text-shadow:0.06em 0.06em 0.06em #000;", css(look(edge = "shadow", background = "#80000000")))
        assertEquals(listOf(-5, -7, -8), listOf(0, 10, 20).map { browserCueLine(look(lift = it), 0f) })
        assertEquals(-6, browserCueLine(look(), .28f), "Just above the controls")
        assertEquals(-8, browserCueLine(look(lift = 20), .28f), "A higher place already clears them")
        assertTrue(browserCueLine(look(scale = 2.0, lift = 40), .5f) >= -5, "Never past the middle")
    }
}
