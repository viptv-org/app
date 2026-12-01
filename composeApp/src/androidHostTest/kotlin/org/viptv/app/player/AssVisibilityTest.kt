package org.viptv.app.player

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AssVisibilityTest {
    private val script = requireNotNull(javaClass.getResourceAsStream("/subtitles/anime-hidden-warning.ass")).readBytes().decodeToString()
    private val visibility = AssVisibility(script)

    private fun shown(text: String, style: String = "Default") = visibility.visible("0,0:00:00.00,0:00:01.00,$style,,0,0,0,,$text")

    @Test fun theFansubWarningIsDroppedAndTheSignAndDialogueStay() {
        val cleaned = visibility.clean(script)
        assertEquals(5, cleaned.dropped)
        assertFalse(cleaned.text.contains("Your media player"))
        assertFalse(cleaned.text.contains("mpv"))
        assertFalse(cleaned.text.contains("inquiries"))
        assertFalse(cleaned.text.contains("fansub team"))
        assertTrue(cleaned.text.contains("Ramen Shop"))
        assertTrue(cleaned.text.contains("hungry"))
        assertTrue(cleaned.text.contains("[V4+ Styles]"))
    }

    @Test fun overrideTagsThatHideAnEventDropIt() {
        assertFalse(shown("{\\alpha&HFF&}hidden"))
        assertFalse(shown("{\\1a&HFF&}hidden"))
        assertFalse(shown("{\\fscy0}hidden"))
        assertFalse(shown("{\\fscx0}hidden"))
        assertFalse(shown("{\\pos(1921,500)}hidden"))
        assertFalse(shown("{\\move(-10,-10,-20,-20)}hidden"))
        assertFalse(shown("{\\clip(100,100,50,200)}hidden"))
        assertFalse(shown("{\\p1}m 0 0 l 100 0 100 100 0 100"))
        assertFalse(shown("{\\alpha&HFF&}"))
        assertFalse(shown("text", style = "Warning"))
    }

    @Test fun visibleOrAnimatedEventsStay() {
        assertTrue(shown("plain"))
        assertTrue(shown("{\\fs0}libass reads a zero size as the style's size"))
        assertTrue(shown("{\\alpha&HFF&\\alpha}reset to the style alpha"))
        assertTrue(shown("{\\pos(1920,1080)}corner sign"))
        assertTrue(shown("{\\move(-100,500,960,500)}slides in"))
        assertTrue(shown("{\\alpha&HFF&\\t(0,500,\\alpha&H00&)}fades in"))
        assertTrue(shown("{\\alpha&HFF&}hidden {\\alpha&H00&}shown"))
        assertFalse(shown("{\\r}reset", style = "Warning"))
        assertTrue(shown("{\\rDefault}reset to a visible style", style = "Warning"))
        assertTrue(shown("{\\clip(0,0,1920,540)}top half"))
        assertTrue(shown("{\\clip(m 0 0 l 10 0 10 10)}vector clip"))
    }

    @Test fun matroskaSamplesUseTheirOwnEventFormat() {
        val matroska = AssVisibility(script, "Format: Start, End, ReadOrder, Layer, Style, Name, MarginL, MarginR, MarginV, Effect, Text")
        val hidden = matroska.clean("Dialogue: 0:00:00:00,0:00:05:00,3,0,Default,,0,0,0,,{\\alpha&HFF&}warning")
        assertEquals(1, hidden.dropped)
        val shown = matroska.clean("Dialogue: 0:00:00:00,0:00:05:00,4,0,Default,,0,0,0,,Spoken line")
        assertEquals(0, shown.dropped)
        assertEquals("Dialogue: 0:00:00:00,0:00:05:00,4,0,Default,,0,0,0,,Spoken line", shown.text)
    }

    @Test fun commasInsideTheTextStayInTheText() {
        assertTrue(shown("Well, well, {\\i1}well{\\i0}."))
    }
}
