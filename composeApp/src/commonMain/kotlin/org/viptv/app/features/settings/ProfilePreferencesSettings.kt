package org.viptv.app.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.SearchableSelect
import org.viptv.app.components.SelectOption
import org.viptv.app.components.TextButton
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.components.revealedOnFailure
import org.viptv.app.connection.*
import org.viptv.app.player.languageCode
import org.viptv.app.state.preferenceTarget
import org.viptv.app.theme.Palette

private val sourceOptions = listOf(SelectOption("best", "Best match"), SelectOption("ask", "Always ask"))
private val hdrOptions = hdrPreferenceChoices.map { (value, label) -> SelectOption(value, label) }
private val languageOptions = languageChoices.map { (tag, name) -> SelectOption(tag, name) }

@Composable
internal fun ProfilePreferencesSettings(section: String, snapshot: PreferencesSnapshot?, busy: Boolean, error: String?,
    retry: () -> Unit, save: (ProfilePreferences, String) -> Unit, devicePlayback: DevicePlaybackState? = null, profileId: String? = null) {
    val sourceMemory = remember { org.viptv.app.state.SourceMemory.book() }
    var draft by remember(snapshot) { mutableStateOf(snapshot?.preferences) }
    val deviceHeight = remember { deviceMaxVideoHeight() }
    fun apply(next: ProfilePreferences, row: String) {
        draft = next
        save(next, row)
    }
    org.viptv.app.components.TvFocusScroll(horizontal = false) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(settingsPanePadding(compact = false, fallback = 24.dp)).pageBottomClearance(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            SettingsPaneTitle(section)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            val value = draft
            if (value == null || section != "Subtitles & audio") error?.let { Text(it, color = Palette.danger) }
            if (value == null || error != null && section != "Subtitles & audio") TextButton(retry, enabled = !busy) { Text(if (value == null && error == null) "Load settings" else "Retry settings") }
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
                    Column(Modifier.widthIn(max = 720.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SubtitleSettingsHeading("Language")
                            PreferenceSelect("Preferred audio", languageOptions, listOfNotNull(languageCode(value.preferred_audio_language) ?: value.preferred_audio_language),
                                { ids -> apply(value.copy(preferred_audio_language = ids.firstOrNull()), "Preferred audio") },
                                anyLabel = "Original language", searchPlaceholder = "Search audio languages")
                            PreferenceSelect("Subtitle language", languageOptions, listOfNotNull(languageCode(value.preferred_subtitle_language) ?: value.preferred_subtitle_language),
                                { ids -> apply(value.copy(preferred_subtitle_language = ids.firstOrNull()), "Subtitle language") },
                                anyLabel = "Default", searchPlaceholder = "Search subtitle languages")
                            PreferenceSelect("Show subtitles", subtitleModeChoices(value.preferred_audio_language).map { (mode, label) -> SelectOption(mode, label, note = subtitleModeNote(mode)) },
                                listOf(value.subtitleMode), { ids -> ids.firstOrNull()?.let { mode -> apply(value.withSubtitleMode(mode), "Show subtitles") } },
                                anyLabel = null, placeholder = "Choose")
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SubtitleSettingsHeading("Appearance")
                            val choices: @Composable () -> Unit = {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    subtitleStyleSettings(value).forEach { setting ->
                                        PreferenceSelect(setting.row, setting.choices.map { SelectOption(it, it) }, listOfNotNull(setting.selected(value)),
                                            { ids -> ids.firstOrNull()?.let { apply(setting.choose(value, it), setting.row) } },
                                            anyLabel = null, placeholder = setting.label(value))
                                        if (setting == SubtitleStyleSetting.EdgeStyle) SubtitleShadowNote(value)
                                    }
                                }
                            }
                            BoxWithConstraints(Modifier.fillMaxWidth()) {
                                if (maxWidth >= 640.dp) Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                                    SubtitleStylePreview(value, Modifier.width(320.dp))
                                    Box(Modifier.weight(1f)) { choices() }
                                } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SubtitleStylePreview(value, Modifier.widthIn(max = 320.dp).fillMaxWidth())
                                    choices()
                                }
                            }
                        }
                        SubtitleSynchronizationSettings()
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
                        PreferenceSelect("Default source", sourceOptions, listOf(value.source_selection),
                            { ids -> ids.firstOrNull()?.let { apply(value.copy(source_selection = it), "Default source") } },
                            anyLabel = null, placeholder = "Choose")
                        PreferenceSelect("Preferred quality", qualityOptions(value.max_quality_height, deviceHeight),
                            listOf(value.max_quality_height?.toString().orEmpty()),
                            { ids -> apply(value.copy(max_quality_height = ids.firstOrNull()?.toIntOrNull()), "Preferred quality") },
                            anyLabel = null, placeholder = "Choose")
                        PreferenceSelect("HDR and Dolby Vision", hdrOptions, listOf(value.hdr_preference),
                            { ids -> ids.firstOrNull()?.let { apply(value.copy(hdr_preference = it), "HDR and Dolby Vision") } },
                            anyLabel = null, placeholder = "Choose")
                    }
                }
            }
        }
    }
}

@Composable
private fun PreferenceSelect(row: String, options: List<SelectOption>, selected: List<String>, choose: (List<String>) -> Unit,
    anyLabel: String? = null, placeholder: String = anyLabel ?: "Choose", searchPlaceholder: String = "Search ${row.lowercase()}") {
    Column(Modifier.revealedOnFailure(preferenceTarget(row)), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SearchableSelect(row, options, selected, choose, anyLabel = anyLabel, placeholder = placeholder, searchPlaceholder = searchPlaceholder)
        MutationFailure(preferenceTarget(row))
    }
}

private fun qualityOptions(current: Int?, deviceHeight: Int?): List<SelectOption> =
    (listOf<Int?>(null, 720, 1080, 2160) + current).distinct().map { height ->
        SelectOption(height?.toString().orEmpty(), qualityLabel(height, deviceHeight))
    }
