package org.viptv.app.player

import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.subtitleMode
import org.viptv.engine.wire.SubtitleCandidate
import java.util.Locale

internal data class SubtitleStyleOverride(val primaryColor: Int?, val backgroundColor: Int?)
internal data class SubtitleConfig(val preferredLanguages: List<String>, val autoSelect: Boolean, val autoSelectForced: Boolean, val fontScale: Float, val style: SubtitleStyleOverride?, val typesetting: Boolean)

internal sealed interface DesktopAutoSubtitle {
    data object Keep : DesktopAutoSubtitle
    data object Off : DesktopAutoSubtitle
    data object Auto : DesktopAutoSubtitle
    data class Embedded(val id: Int) : DesktopAutoSubtitle
    data class Provider(val candidate: SubtitleCandidate) : DesktopAutoSubtitle
}

internal fun desktopSubtitleLanguages(
    preferences: ProfilePreferences,
    audioLanguage: String? = null,
    systemLanguage: String? = Locale.getDefault().language,
): List<String> {
    if (preferences.subtitleMode == "never") return emptyList()
    preferences.preferred_subtitle_language?.takeIf { languageCode(it) != null }?.let { return listOf(it) }
    return listOfNotNull(
        preferences.preferred_audio_language?.takeIf { languageCode(it) != null },
        systemLanguage?.takeIf { languageCode(it) != null },
        audioLanguage?.takeIf { languageCode(it) != null },
    ).distinctBy(::languageCode)
}

internal fun desktopAutoSubtitleDecision(
    preferences: ProfilePreferences,
    audio: List<PlaybackTrack>,
    embeddedSubtitles: List<PlaybackTrack>,
    selectedSubtitle: PlaybackTrack?,
    providerCandidates: List<SubtitleCandidate>,
    systemLanguage: String? = Locale.getDefault().language,
): DesktopAutoSubtitle {
    val activeAudioLanguage = audio.firstOrNull { it.selected }?.language
    val desired = preferences.preferred_subtitle_language
    if (!subtitleModeEnabled(preferences.subtitleMode, preferences.preferred_audio_language, activeAudioLanguage)) {
        val signs = dubSignsSubtitle(
            embeddedSubtitles,
            preferences.subtitleMode,
            preferences.preferred_audio_language,
            desired,
            activeAudioLanguage,
        )
        return when {
            signs != null -> if (selectedSubtitle?.id == signs) DesktopAutoSubtitle.Keep else DesktopAutoSubtitle.Embedded(signs)
            selectedSubtitle != null -> DesktopAutoSubtitle.Off
            else -> DesktopAutoSubtitle.Keep
        }
    }
    val preferredLanguages = desktopSubtitleLanguages(preferences, activeAudioLanguage, systemLanguage)
    val full = preferredLanguages.firstNotNullOfOrNull { lang -> fullDialogueSubtitle(embeddedSubtitles, lang) }
        ?: if (desired == null) fullDialogueSubtitle(embeddedSubtitles, null) else null
    val selectedMatches = selectedSubtitle != null &&
        !signsOnlySubtitle(selectedSubtitle.name, selectedSubtitle.forced) &&
        (full == null || selectedSubtitle.id == full) &&
        preferredLanguages.any { sameLanguage(selectedSubtitle.language, it) }
    val provider = if (preferences.subtitleMode == "never") null else preferredLanguages.firstNotNullOfOrNull { lang ->
        val targetTag = languageTag(lang) ?: return@firstNotNullOfOrNull null
        providerCandidates.firstOrNull { languageTag(it.language) == targetTag }
            ?: providerCandidates.firstOrNull { sameLanguage(it.language, lang) }
    }
    return when {
        selectedMatches -> DesktopAutoSubtitle.Keep
        full != null -> if (selectedSubtitle?.id == full) DesktopAutoSubtitle.Keep else DesktopAutoSubtitle.Embedded(full)
        provider != null -> DesktopAutoSubtitle.Provider(provider)
        selectedSubtitle == null -> DesktopAutoSubtitle.Auto
        else -> DesktopAutoSubtitle.Keep
    }
}

internal fun desktopSubtitleConfig(preferences: ProfilePreferences): SubtitleConfig {
    val foreground = captionTextArgb(preferences.subtitle_text_color).takeUnless { it == CAPTION_WHITE }
    val background = (captionBacking(preferences.subtitle_background_color) as? CaptionBacking.Box)?.argb
    val style = if (foreground != null || background != null)
        SubtitleStyleOverride(primaryColor = foreground, backgroundColor = background) else null
    val enabled = preferences.subtitleMode != "never"
    return SubtitleConfig(
        preferredLanguages = if (enabled) listOfNotNull(preferences.preferred_subtitle_language) else emptyList(),
        autoSelect = enabled,
        autoSelectForced = enabled,
        fontScale = preferences.subtitle_font_scale.takeIf { it.isFinite() }?.coerceIn(.5, 2.0)?.toFloat() ?: 1f,
        style = style,
        // Explicit overrides use libass forced styles; defaults preserve authored ASS.
        typesetting = style == null,
    )
}
