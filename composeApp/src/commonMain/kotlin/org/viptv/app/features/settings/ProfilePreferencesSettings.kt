package org.viptv.app.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.SearchableSelect
import org.viptv.app.components.SelectOption
import org.viptv.app.components.TextButton
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.connection.*
import org.viptv.app.player.languageCode
import org.viptv.app.theme.Palette

private val sourceOptions = listOf(SelectOption("best", "Best match"), SelectOption("ask", "Always ask"))
private val hdrOptions = hdrPreferenceChoices.map { (value, label) -> SelectOption(value, label) }
private val textColourOptions = listOf(
    SelectOption("#FFFFFF", "White"), SelectOption("#FFE16B", "Yellow"),
    SelectOption("#7AE0EC", "Blue"), SelectOption("#B5EF98", "Green"))
private val languageOptions = languageChoices.map { (tag, name) -> SelectOption(tag, name) }

@Composable
internal fun ProfilePreferencesSettings(section: String, snapshot: PreferencesSnapshot?, busy: Boolean, error: String?,
    retry: () -> Unit, save: (ProfilePreferences) -> Unit, devicePlayback: DevicePlaybackState? = null, profileId: String? = null,
    saveRow: ((ProfilePreferences, String) -> Unit)? = null) {
    val sourceMemory = remember { org.viptv.app.state.SourceMemory.book() }
    var draft by remember(snapshot) { mutableStateOf(snapshot?.preferences) }
    val deviceHeight = remember { deviceMaxVideoHeight() }
    fun apply(next: ProfilePreferences, row: String) {
        draft = next
        if (saveRow != null) saveRow(next, row) else save(next)
    }
    org.viptv.app.components.TvFocusScroll(horizontal = false) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(settingsPanePadding(compact = false, fallback = 24.dp)).pageBottomClearance(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            SettingsPaneTitle(section)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, color = Palette.danger) }
            val value = draft
            if (value == null || error != null) TextButton(retry, enabled = !busy) { Text(if (value == null && error == null) "Load settings" else "Retry settings") }
            if (section == "Playback" && devicePlayback != null) {
                PhonePreferenceGroup { PhonePreferenceSwitchRow(autoplayNextRow, autoplayNextDescription, devicePlayback.value.autoplayNext, devicePlayback::setAutoplayNext) }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SearchableSelect(stillWatchingRow, org.viptv.app.features.player.stillWatchingChoices.map { (episodes, label) -> SelectOption(episodes.toString(), label) },
                        listOf(devicePlayback.value.stillWatchingEpisodes.toString()),
                        { ids -> ids.firstOrNull()?.toIntOrNull()?.let(devicePlayback::setStillWatchingEpisodes) },
                        anyLabel = null, placeholder = "Choose")
                    Text(stillWatchingDescription, color = Palette.secondary, fontSize = 13.sp)
                }
            }
            if (value != null) {
                if (section == "Subtitles & audio") {
                    SubtitleStylePreview(value)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SearchableSelect("Size", subtitleSizeChoices.map { (scale, label) -> SelectOption(scale.toString(), label) },
                            listOf(value.subtitle_font_scale.toString()),
                            { ids -> ids.firstOrNull()?.toDoubleOrNull()?.let { apply(value.copy(subtitle_font_scale = it), "Size") } },
                            anyLabel = null, placeholder = "Choose")
                        SearchableSelect("Background", listOf(SelectOption("none", "None"), SelectOption("box", "Box")),
                            listOf(if (value.subtitle_background_color.equals("#00000000", true)) "none" else "box"),
                            { ids -> apply(value.copy(subtitle_background_color = when (ids.firstOrNull()) {
                                "none" -> "#00000000"; else -> value.subtitle_background_color.takeUnless { it.equals("#00000000", true) } ?: "#B3000000" }), "Background") },
                            anyLabel = null, placeholder = "Choose")
                        SearchableSelect("Text colour", textColourOptions, listOf(value.subtitle_text_color.uppercase()),
                            { ids -> ids.firstOrNull()?.let { apply(value.copy(subtitle_text_color = it), "Text colour") } },
                            anyLabel = null, placeholder = "Choose")
                        SearchableSelect("Audio language", languageOptions, listOfNotNull(languageCode(value.preferred_audio_language) ?: value.preferred_audio_language),
                            { ids -> apply(value.copy(preferred_audio_language = ids.firstOrNull()), "Audio language") },
                            anyLabel = "Original language", searchPlaceholder = "Search audio languages")
                        SearchableSelect("Subtitles", subtitleModeChoices(value.preferred_audio_language).map { (mode, label) -> SelectOption(mode, label, note = subtitleModeNote(mode)) },
                            listOf(value.subtitleMode),
                            { ids -> ids.firstOrNull()?.let { mode -> apply(value.withSubtitleMode(mode), "Subtitles") } },
                            anyLabel = null, placeholder = "Choose")
                        SearchableSelect("Subtitle language", languageOptions, listOfNotNull(languageCode(value.preferred_subtitle_language) ?: value.preferred_subtitle_language),
                            { ids -> apply(value.copy(preferred_subtitle_language = ids.firstOrNull()), "Subtitle language") },
                            anyLabel = "Default", searchPlaceholder = "Search subtitle languages")
                    }
                } else {
                    PhonePreferenceGroup {
                        PhonePreferenceSwitchRow(nextEpisodeButtonRow, nextEpisodeButtonDescription, value.next_episode_button) { apply(value.copy(next_episode_button = it), nextEpisodeButtonRow) }
                        PhonePreferenceDivider()
                        PhonePreferenceSwitchRow(skipIntrosRow, skipIntrosDescription, value.skip_intros) { apply(value.copy(skip_intros = it), skipIntrosRow) }
                        PhonePreferenceDivider()
                        PhonePreferenceSwitchRow(skipCreditsRow, skipCreditsDescription, value.skipCredits) { apply(value.copy(skip_credits = it), skipCreditsRow) }
                        PhonePreferenceDivider()
                        PhonePreferenceSwitchRow(rememberedSourceRow, rememberedSourceDescription, value.remembered_source_reuse) { apply(value.copy(remembered_source_reuse = it), rememberedSourceRow) }
                        profileId?.let { profile ->
                            PhonePreferenceDivider()
                            PhonePreferenceSwitchRow(crossTitleSourceRow, crossTitleSourceDescription, sourceMemory.across(profile)) { sourceMemory.setAcross(profile, it) }
                        }
                    }
                    Text("Sources", color = Palette.secondary, style = MaterialTheme.typography.bodySmall)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SearchableSelect("Default source", sourceOptions, listOf(value.source_selection),
                            { ids -> ids.firstOrNull()?.let { apply(value.copy(source_selection = it), "Default source") } },
                            anyLabel = null, placeholder = "Choose")
                        SearchableSelect("Preferred quality", qualityOptions(value.max_quality_height, deviceHeight),
                            listOf(value.max_quality_height?.toString().orEmpty()),
                            { ids -> apply(value.copy(max_quality_height = ids.firstOrNull()?.toIntOrNull()), "Preferred quality") },
                            anyLabel = null, placeholder = "Choose")
                        SearchableSelect("HDR and Dolby Vision", hdrOptions, listOf(value.hdr_preference),
                            { ids -> ids.firstOrNull()?.let { apply(value.copy(hdr_preference = it), "HDR and Dolby Vision") } },
                            anyLabel = null, placeholder = "Choose")
                    }
                }
            }
        }
    }
}

private fun qualityOptions(current: Int?, deviceHeight: Int?): List<SelectOption> =
    (listOf<Int?>(null, 720, 1080, 2160) + current).distinct().map { height ->
        SelectOption(height?.toString().orEmpty(), qualityLabel(height, deviceHeight))
    }
