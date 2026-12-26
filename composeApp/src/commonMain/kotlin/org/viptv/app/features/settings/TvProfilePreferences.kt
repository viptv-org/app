package org.viptv.app.features.settings

import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.skipCredits
import org.viptv.app.connection.subtitleMode
import org.viptv.app.connection.withSubtitleMode
import org.viptv.app.player.languageTag

internal fun ProfilePreferences.tvSettings() = TvSettingsPreferences(
    nextEpisode = next_episode_button,
    skipIntros = skip_intros,
    skipCredits = skipCredits,
    rememberSource = remembered_source_reuse,
    source = if (source_selection == "best") "Best match" else "Always ask",
    quality = max_quality_height?.let { if (it == 2160) "4K" else "${it}p" } ?: "Auto",
    hdr = hdrPreferenceLabel(hdr_preference),
    frameRate = match_frame_rate,
    subtitleMode = subtitleMode,
    subtitleLanguage = preferenceLanguageLabel(preferred_subtitle_language) ?: "Default",
    audioLanguage = preferenceLanguageLabel(preferred_audio_language) ?: "Original language",
    subtitleStyle = this,
)

internal fun TvSettingsPreferences.profilePreferences(base: ProfilePreferences = ProfilePreferences()) = base.copy(
    next_episode_button = nextEpisode,
    skip_intros = skipIntros,
    skip_credits = skipCredits.takeUnless { base.skip_credits == null && it },
    remembered_source_reuse = rememberSource,
    preferred_audio_language = base.preferred_audio_language.takeIf { preferenceLanguageLabel(it) == audioLanguage } ?: languageTag(audioLanguage),
    preferred_subtitle_language = base.preferred_subtitle_language.takeIf { preferenceLanguageLabel(it) == subtitleLanguage } ?: languageTag(subtitleLanguage),
    source_selection = if (source == "Best match") "best" else "ask",
    max_quality_height = if (quality == "4K") 2160 else quality.removeSuffix("p").toIntOrNull(),
    hdr_preference = hdrPreferenceValue(hdr),
    match_frame_rate = frameRate,
    subtitle_font_scale = subtitleStyle.subtitle_font_scale,
    subtitle_text_color = subtitleStyle.subtitle_text_color,
    subtitle_background_color = subtitleStyle.subtitle_background_color,
    subtitle_edge_style = subtitleStyle.subtitle_edge_style,
    subtitle_lift = subtitleStyle.subtitle_lift,
).let { if (it.subtitleMode == subtitleMode) it else it.withSubtitleMode(subtitleMode) }

internal fun TvSettingsPreferences.audioLanguageTag(): String? = languageTag(audioLanguage)
