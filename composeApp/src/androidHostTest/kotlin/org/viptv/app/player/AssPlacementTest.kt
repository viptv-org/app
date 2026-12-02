package org.viptv.app.player

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AssPlacementTest {
    private val script = requireNotNull(javaClass.getResourceAsStream("/subtitles/anime-hidden-warning.ass")).readBytes()
    private val placement = AssPlacement(script.decodeToString())

    private fun lifts(text: String, style: String = "Default", effect: String = "") =
        placement.lifts("0,0:00:00.00,0:00:01.00,$style,,0,0,0,$effect,$text")

    @Test fun bottomAlignedDialogueLifts() {
        assertTrue(lifts("Plain dialogue"))
        assertTrue(lifts("{\\i1}Italic{\\i0}, with commas, in the text"))
        assertTrue(lifts("{\\an1}Bottom left"))
        assertTrue(lifts("{\\an3}Bottom right", style = "Sign"))
        assertTrue(lifts("{\\a2}Legacy bottom centre", style = "Sign"))
        assertTrue(lifts("Unknown style falls back to Default", style = "Nope"))
        assertTrue(lifts("{\\an2}First alignment wins{\\an8}", style = "Sign"))
    }

    @Test fun signsAndTopLinesKeepTheirPlace() {
        assertFalse(lifts("Top sign", style = "Sign"))
        assertFalse(lifts("{\\an8}Top line"))
        assertFalse(lifts("{\\an5}Middle"))
        assertFalse(lifts("{\\a6}Legacy top"))
        assertFalse(lifts("{\\pos(960,1000)}Positioned at the bottom"))
        assertFalse(lifts("{\\an2\\move(0,0,100,100)}Moving"))
        assertFalse(lifts("{\\fad(200,200)}Banner", effect = "Banner;20"))
        assertFalse(lifts("Scrolling", effect = "Scroll up;0;1080;20"))
        assertFalse(lifts("{\\an8}Top first{\\an2}"))
    }

    @Test fun alphaTagsAreNotAlignment() {
        assertTrue(lifts("{\\alpha&H80&}Half transparent"))
        assertTrue(lifts("{\\1a&H80&}Half transparent fill"))
    }

    @Test fun matroskaBlocksUseTheirOwnEventFormat() {
        val matroska = AssPlacement(script.decodeToString(), "ReadOrder, Layer, Style, Name, MarginL, MarginR, MarginV, Effect, Text")
        assertTrue(matroska.lifts("4,0,Default,,0,0,0,,We're late again, aren't we?"))
        assertFalse(matroska.lifts("2,0,Sign,,0,0,0,,{\\an7\\pos(100,120)}Class 2-B"))
        assertFalse(matroska.lifts("1,0,Sign,,0,0,0,,Top sign"))
    }

    @Test fun aScriptSplitsIntoFixedAndLiftedTracksThatKeepTheHeader() {
        val split = placement.split(script)
        val fixed = assertNotNull(split.fixed).decodeToString()
        val lifted = assertNotNull(split.lifted).decodeToString()
        assertTrue(fixed.contains("Ramen Shop"))
        assertFalse(fixed.contains("hungry"))
        assertTrue(lifted.contains("hungry"))
        assertFalse(lifted.contains("Ramen Shop"))
        listOf(fixed, lifted).forEach { part ->
            assertTrue(part.contains("[V4+ Styles]"))
            assertTrue(part.contains("Style: Sign,"))
            assertTrue(part.contains("Format: Layer, Start, End"))
        }
        val events = script.decodeToString().lines().count { it.startsWith("Dialogue:") }
        assertEquals(events, (fixed + lifted).lines().count { it.startsWith("Dialogue:") })
    }

    @Test fun nonUtf8BytesReachLibassUnchanged() {
        val latin = "[Script Info]\nPlayResY: 1080\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n" +
            "Dialogue: 0,0:00:00.00,0:00:01.00,Default,,0,0,0,,Caf"
        val bytes = latin.encodeToByteArray() + byteArrayOf(0xE9.toByte(), '\n'.code.toByte())
        val split = AssPlacement(bytes.decodeToString()).split(bytes)
        assertNull(split.fixed)
        assertTrue(assertNotNull(split.lifted).contentEquals(bytes))
    }
}
