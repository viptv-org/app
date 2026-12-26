package org.viptv.app

import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.player.DesktopAutoSubtitle
import org.viptv.app.player.PlaybackTrack
import org.viptv.app.player.desktopAutoSubtitleDecision
import org.viptv.app.player.captionLook
import org.viptv.app.player.desktopSubtitleLanguages
import org.viptv.app.player.embeddedSubtitleTrack
import org.viptv.app.player.mpv.mpvCaptionOptions
import kotlin.test.*

class DesktopSubtitlePreferencesTest {
    private fun options(preferences: ProfilePreferences) = mpvCaptionOptions(captionLook(preferences))

    @Test fun defaultsPreserveAuthoredStylesAndExplicitOverridesCarryArgbAlpha() {
        assertEquals("scale", options(ProfilePreferences())["sub-ass-override"])
        val custom = options(ProfilePreferences(subtitle_font_scale = 1.5,
            subtitle_text_color = "#80FFC107", subtitle_background_color = "#CC0000FF"))
        assertEquals("1.5", custom["sub-scale"])
        assertEquals("#80FFC107", custom["sub-color"])
        assertEquals("#CC0000FF", custom["sub-back-color"])
        assertEquals("force", custom["sub-ass-override"], "Explicit colour choices are honoured even for ASS")
    }

    @Test fun invalidValuesKeepAuthoredStylesAndScaleRemainsWithinSupportedRange() {
        assertEquals(options(ProfilePreferences()), options(ProfilePreferences(subtitle_font_scale = Double.NaN,
            subtitle_text_color = "yellow", subtitle_background_color = "#GG000000")))
        assertEquals("0.5", options(ProfilePreferences(subtitle_font_scale = -10.0))["sub-scale"])
        assertEquals("2.0", options(ProfilePreferences(subtitle_font_scale = 100.0))["sub-scale"])
        assertEquals("#FFFFC107", options(ProfilePreferences(subtitle_text_color = "#FFC107"))["sub-color"])
    }

    @Test fun subtitlesOffRetainsStylingWithoutAutomaticSelection() {
        val off = ProfilePreferences(subtitles_enabled = false,
            preferred_subtitle_language = "fr", subtitle_font_scale = 1.25, subtitle_background_color = "#80000000")
        assertTrue(desktopSubtitleLanguages(off).isEmpty())
        assertEquals("1.25" to "#80000000", options(off).let { it["sub-scale"] to it["sub-back-color"] })
    }

    @Test fun unsetSubtitleLanguagePrefersEnglishSdhOverForeignDefaultTrack() {
        val englishAudio = listOf(PlaybackTrack(1, "English", selected = true, language = "eng"))
        val tracks = listOf(
            embeddedSubtitleTrack(1, 1, "SDH", "eng", selected = false, forced = false, default = false),
            embeddedSubtitleTrack(2, 2, null, "dut", selected = false, forced = false, default = true),
        )
        val unset = ProfilePreferences(preferred_subtitle_language = null, preferred_audio_language = null, subtitle_mode = "always")
        assertEquals(
            DesktopAutoSubtitle.Embedded(1),
            desktopAutoSubtitleDecision(unset, englishAudio, tracks, selectedSubtitle = null, providerCandidates = emptyList(), systemLanguage = "en"),
        )
        // Even under LC_ALL=C (no system language), active English audio beats a foreign default=1 subtitle track.
        assertEquals(
            DesktopAutoSubtitle.Embedded(1),
            desktopAutoSubtitleDecision(unset, englishAudio, tracks, selectedSubtitle = null, providerCandidates = emptyList(), systemLanguage = ""),
        )
        // On a Dutch OS with unset preference, Dutch still wins.
        assertEquals(
            DesktopAutoSubtitle.Embedded(2),
            desktopAutoSubtitleDecision(unset, englishAudio, tracks, selectedSubtitle = null, providerCandidates = emptyList(), systemLanguage = "nl"),
        )
    }

    @Test fun explicitSubtitleLanguageOverridesWrongDefaultTrackEvenAfterLateTrackLoad() {
        val englishAudio = listOf(PlaybackTrack(1, "English", selected = true, language = "eng"))
        val dutchSelected = embeddedSubtitleTrack(2, 2, null, "dut", selected = true, forced = false, default = true)
        val tracks = listOf(
            embeddedSubtitleTrack(1, 1, "SDH", "eng", selected = false, forced = false, default = false),
            dutchSelected,
        )
        val englishPrefs = ProfilePreferences(preferred_subtitle_language = "en", subtitle_mode = "always")
        assertEquals(
            DesktopAutoSubtitle.Embedded(1),
            desktopAutoSubtitleDecision(englishPrefs, englishAudio, tracks, selectedSubtitle = dutchSelected, providerCandidates = emptyList(), systemLanguage = "nl"),
        )
        assertEquals(listOf("en"), desktopSubtitleLanguages(englishPrefs, audioLanguage = "dut", systemLanguage = "nl"))
    }

    @Test fun foreignAndNeverModesRemainHonoured() {
        val englishAudio = listOf(PlaybackTrack(1, "English", selected = true, language = "eng"))
        val dutchSelected = embeddedSubtitleTrack(2, 2, null, "dut", selected = true, forced = false, default = true)
        val tracks = listOf(
            embeddedSubtitleTrack(1, 1, "SDH", "eng", selected = false, forced = false, default = false),
            dutchSelected,
        )
        assertEquals(
            DesktopAutoSubtitle.Off,
            desktopAutoSubtitleDecision(ProfilePreferences(subtitle_mode = "never"), englishAudio, tracks, selectedSubtitle = dutchSelected, providerCandidates = emptyList(), systemLanguage = "en"),
        )
        assertEquals(
            DesktopAutoSubtitle.Off,
            desktopAutoSubtitleDecision(ProfilePreferences(preferred_audio_language = "en", preferred_subtitle_language = "en", subtitle_mode = "foreign"), englishAudio, tracks, selectedSubtitle = dutchSelected, providerCandidates = emptyList(), systemLanguage = "en"),
        )
    }
}
