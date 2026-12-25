package org.viptv.app

import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.player.CAPTION_OUTLINE_EM
import org.viptv.app.player.browserCaptionDeclarations
import org.viptv.app.player.browserCueLine
import org.viptv.app.player.captionLook
import org.viptv.app.player.matchingProviderSubtitle
import org.viptv.engine.wire.SubtitleCandidate
import kotlin.math.hypot
import kotlin.test.*

class BrowserCaptionStyleTest {
    private fun declarations(preferences: ProfilePreferences) = browserCaptionDeclarations(captionLook(preferences))
    private val noBox = declarations(ProfilePreferences())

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
        assertEquals(noBox, declarations(ProfilePreferences(subtitle_edge_style = "auto", subtitle_lift = 0)))
        assertEquals(noBox, declarations(ProfilePreferences(subtitle_font_scale = Double.NaN)))
    }

    @Test fun androidArgbColorsRetainAlphaWhenConvertedToCss() {
        val css = declarations(ProfilePreferences(subtitle_font_scale = 1.25, subtitle_text_color = "#80fFeEaa", subtitle_background_color = "#40000000"))
        assertEquals("font-size:6.25vh;color:#FFEEAA80;background-color:#00000040;", css)
    }

    @Test fun malformedStyleTextCannotBecomeCssAndSizeStaysBounded() {
        val preferences = ProfilePreferences(subtitle_text_color = "red;}body{display:none", subtitle_background_color = "url(https://invalid)")
        assertEquals("font-size:10.0vh;$noBox", declarations(preferences.copy(subtitle_font_scale = 99.0)))
        assertEquals("font-size:2.5vh;$noBox", declarations(preferences.copy(subtitle_font_scale = -1.0)))
    }
    @Test fun providerCuesSitOnSnappedLinesLiftedTheSameDistanceAtEverySize() {
        fun line(scale: Double) = browserCueLine(captionLook(ProfilePreferences(subtitle_font_scale = scale)), 0f)
        assertEquals(listOf(-5, -3, -9, -4), listOf(1.0, 2.0, .5, 1.5).map(::line))
        assertEquals(listOf(-5, -3), listOf(Double.NaN, 99.0).map(::line))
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
