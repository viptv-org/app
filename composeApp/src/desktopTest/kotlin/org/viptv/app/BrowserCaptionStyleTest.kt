package org.viptv.app

import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.player.CAPTION_OUTLINE_EM
import org.viptv.app.player.browserCaptionDeclarations
import org.viptv.app.player.matchingProviderSubtitle
import org.viptv.app.player.providerCueLine
import org.viptv.engine.wire.SubtitleCandidate
import kotlin.math.hypot
import kotlin.test.*

class BrowserCaptionStyleTest {
    private val noBox = browserCaptionDeclarations(ProfilePreferences(), 1f)

    @Test fun noneCancelsTheBrowserBoxAndRingsTheTextOnEverySide() {
        assertTrue(noBox.startsWith("background-color:transparent;text-shadow:"), noBox)
        val ring = noBox.substringAfter("text-shadow:").removeSuffix(";").split(",").map { it.split(" ") }
        assertTrue(ring.all { it.size == 4 && it[2] == "0" && it[3] == "#000" }, "An unblurred black ring: $noBox")
        val offsets = ring.map { (x, y) -> x.removeSuffix("em").toDouble() to y.removeSuffix("em").toDouble() }
        offsets.forEach { (x, y) -> assertEquals(CAPTION_OUTLINE_EM.toDouble(), hypot(x, y), .0002, "Even width all round, in the cue's own em") }
        assertEquals(0.0, offsets.sumOf { it.first }, .001, "Not a one-sided shadow")
        assertEquals(0.0, offsets.sumOf { it.second }, .001, "Not a one-sided shadow")
    }

    @Test fun defaultPreferencesKeepAuthoredCueStylesAndCancelTheBrowserBox() {
        assertEquals(noBox, browserCaptionDeclarations(ProfilePreferences(), 1f))
        assertEquals(noBox, browserCaptionDeclarations(ProfilePreferences(), Float.NaN))
    }

    @Test fun androidArgbColorsRetainAlphaWhenConvertedToCss() {
        val css = browserCaptionDeclarations(ProfilePreferences(subtitle_text_color = "#80fFeEaa", subtitle_background_color = "#40000000"), 1.25f)
        assertEquals("font-size:6.25vh;color:#FFEEAA80;background-color:#00000040;", css)
    }

    @Test fun malformedStyleTextCannotBecomeCssAndSizeStaysBounded() {
        val preferences = ProfilePreferences(subtitle_text_color = "red;}body{display:none", subtitle_background_color = "url(https://invalid)")
        assertEquals("font-size:10.0vh;$noBox", browserCaptionDeclarations(preferences, 99f))
        assertEquals("font-size:2.5vh;$noBox", browserCaptionDeclarations(preferences, -1f))
    }
    @Test fun providerCuesSitOnSnappedLinesLiftedTheSameDistanceAtEverySize() {
        assertEquals(-5, providerCueLine(1f))
        assertEquals(-3, providerCueLine(2f))
        assertEquals(-9, providerCueLine(.5f))
        assertEquals(-4, providerCueLine(1.5f))
        assertEquals(-5, providerCueLine(Float.NaN))
        assertEquals(-3, providerCueLine(99f))
    }
    @Test fun retainedChoiceMatchesNewLeaseIdsOnlyWithinTheSameUnambiguousProviderTrack() {
        val old = SubtitleCandidate("old", "addon:1", "en", "English")
        val renewed = old.copy(id = "new")
        assertEquals(renewed, matchingProviderSubtitle(old, listOf(old.copy(id = "foreign", provider_id = "addon:2"), renewed)))
        assertNull(matchingProviderSubtitle(old, listOf(renewed, renewed.copy(id = "also-new"))))
        assertEquals(old, matchingProviderSubtitle(old, listOf(renewed, old)))
        assertNull(matchingProviderSubtitle(old, listOf(renewed.copy(language = "fr"))))
    }

}
