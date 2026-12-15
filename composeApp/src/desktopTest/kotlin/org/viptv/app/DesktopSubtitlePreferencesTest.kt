package org.viptv.app

import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.player.DesktopAutoSubtitle
import org.viptv.app.player.PlaybackTrack
import org.viptv.app.player.desktopAutoSubtitleDecision
import org.viptv.app.player.desktopSubtitleConfig
import org.viptv.app.player.desktopSubtitleLanguages
import org.viptv.app.player.embeddedSubtitleTrack
import kotlin.test.*

class DesktopSubtitlePreferencesTest {
    @Test fun defaultsPreserveAuthoredStylesAndExplicitOverridesCarryArgbAlpha() {
        val defaults = desktopSubtitleConfig(ProfilePreferences())
        assertNull(defaults.style); assertEquals(1f, defaults.fontScale); assertTrue(defaults.typesetting)
        val custom = desktopSubtitleConfig(ProfilePreferences(subtitle_font_scale = 1.5,
            subtitle_text_color = "#80FFC107", subtitle_background_color = "#CC0000FF"))
        assertEquals(1.5f, custom.fontScale)
        assertEquals(0x80FFC107.toInt(), custom.style?.primaryColor)
        assertEquals(0xCC0000FF.toInt(), custom.style?.backgroundColor)
        assertFalse(custom.typesetting, "Explicit colour choices use the renderer which honours them even for ASS")
    }

    @Test fun invalidValuesKeepAuthoredStylesAndScaleRemainsWithinSupportedRange() {
        val invalid = desktopSubtitleConfig(ProfilePreferences(subtitle_font_scale = Double.NaN,
            subtitle_text_color = "yellow", subtitle_background_color = "#GG000000"))
        assertNull(invalid.style); assertEquals(1f, invalid.fontScale)
        assertEquals(.5f, desktopSubtitleConfig(ProfilePreferences(subtitle_font_scale = -10.0)).fontScale)
        assertEquals(2f, desktopSubtitleConfig(ProfilePreferences(subtitle_font_scale = 100.0)).fontScale)
        assertEquals(0xFFFFC107.toInt(), desktopSubtitleConfig(ProfilePreferences(subtitle_text_color = "#FFC107")).style?.primaryColor)
    }

    @Test fun subtitlesOffRetainsStylingWithoutAutomaticSelection() {
        val config = desktopSubtitleConfig(ProfilePreferences(subtitles_enabled = false,
            preferred_subtitle_language = "fr", subtitle_font_scale = 1.25, subtitle_background_color = "#80000000"))
        assertFalse(config.autoSelect); assertFalse(config.autoSelectForced)
        assertTrue(config.preferredLanguages.isEmpty()); assertEquals(1.25f, config.fontScale)
        assertEquals(0x80000000.toInt(), config.style?.backgroundColor)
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
