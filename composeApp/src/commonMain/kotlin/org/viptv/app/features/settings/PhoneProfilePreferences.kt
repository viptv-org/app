package org.viptv.app.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import org.viptv.app.components.pageBottomClearance
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.connection.*
import org.viptv.app.theme.Palette
import org.viptv.app.components.TextButton

@Composable
internal fun PhoneProfilePreferences(section: String, snapshot: PreferencesSnapshot?, busy: Boolean, error: String?,
    retry: () -> Unit, save: (ProfilePreferences) -> Unit, devicePlayback: DevicePlaybackState? = null, profileId: String? = null,
    saveRow: ((ProfilePreferences, String) -> Unit)? = null, subtitleDesktop: Boolean = false) {
    val sourceMemory = remember { org.viptv.app.state.SourceMemory.book() }
    var draft by remember(snapshot) { mutableStateOf(snapshot?.preferences) }
    var dialog by remember(section) { mutableStateOf<PhonePreferenceField?>(null) }
    var stillWatchingDialog by remember(section) { mutableStateOf(false) }
    val deviceHeight = remember { deviceMaxVideoHeight() }
    val subtitle = section == "Subtitles & audio"
    fun apply(next: ProfilePreferences, row: String) {
        draft = next
        if (saveRow != null) saveRow(next, row) else save(next)
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val short = maxHeight < 550.dp
    org.viptv.app.components.TvFocusScroll(horizontal = false) { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = if (subtitleDesktop) 24.dp else 16.dp, vertical = 12.dp).pageBottomClearance(),
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (busy && !subtitle) LinearProgressIndicator(Modifier.fillMaxWidth())
        val value = draft
        if (!subtitle || value == null) {
            error?.let { Text(it, color = Palette.danger) }
            if (value == null || error != null) TextButton(retry, enabled = !busy) { Text(if (value == null && error == null) "Load settings" else "Try again") }
        }
        if (subtitleDesktop) SettingsPaneTitle(section)
        if (section == "Playback" && devicePlayback != null) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Next episode", Modifier.padding(horizontal = 4.dp), color = Palette.secondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            PhonePreferenceGroup {
                PhonePreferenceSwitchRow(autoplayNextRow, autoplayNextDescription, devicePlayback.value.autoplayNext, devicePlayback::setAutoplayNext)
                PhonePreferenceDivider()
                PhonePreferenceRow(stillWatchingRow, org.viptv.app.features.player.stillWatchingLabel(devicePlayback.value.stillWatchingEpisodes), true) { stillWatchingDialog = true }
            }
            Text(stillWatchingDescription, Modifier.padding(horizontal = 4.dp), color = Palette.secondary, fontSize = 13.sp)
        }
        if (value != null) {
            if (subtitle) PhoneSubtitlePreferences(value, busy, { next, row -> apply(next, row) }, { dialog = it }, desktop = subtitleDesktop, short = short)
            else {
                Text("Playback resumes from your saved position.", color = Palette.secondary, fontSize = 13.sp)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PhonePreferenceGroup {
                        PhonePreferenceSwitchRow(nextEpisodeButtonRow, nextEpisodeButtonDescription, value.next_episode_button) {
                            apply(value.copy(next_episode_button = it), nextEpisodeButtonRow)
                        }
                        PhonePreferenceDivider()
                        PhonePreferenceSwitchRow(skipIntrosRow, skipIntrosDescription, value.skip_intros) {
                            apply(value.copy(skip_intros = it), skipIntrosRow)
                        }
                        PhonePreferenceDivider()
                        PhonePreferenceSwitchRow(skipCreditsRow, skipCreditsDescription, value.skipCredits) {
                            apply(value.copy(skip_credits = it), skipCreditsRow)
                        }
                        PhonePreferenceDivider()
                        PhonePreferenceSwitchRow(rememberedSourceRow, rememberedSourceDescription, value.remembered_source_reuse) {
                            apply(value.copy(remembered_source_reuse = it), rememberedSourceRow)
                        }
                        profileId?.let { profile ->
                            PhonePreferenceDivider()
                            PhonePreferenceSwitchRow(crossTitleSourceRow, crossTitleSourceDescription, sourceMemory.across(profile)) { sourceMemory.setAcross(profile, it) }
                        }
                    }
                    Text("Sources", Modifier.padding(horizontal = 4.dp), color = Palette.secondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    PhonePreferenceGroup {
                        PhonePreferenceRow("Default source", if (value.source_selection == "best") "Best match" else "Always ask", !busy) { dialog = PhonePreferenceField.Source }
                        PhonePreferenceDivider()
                        PhonePreferenceRow("Preferred quality", qualityLabel(value.max_quality_height, deviceHeight), !busy) { dialog = PhonePreferenceField.Quality }
                        PhonePreferenceDivider()
                        PhonePreferenceRow("HDR and Dolby Vision", hdrPreferenceLabel(value.hdr_preference), !busy) { dialog = PhonePreferenceField.Hdr }
                    }
                }
            }
        }
    } }
    }
    if (stillWatchingDialog && devicePlayback != null) PhoneChoiceDialog(stillWatchingRow,
        org.viptv.app.features.player.stillWatchingChoices.map { (episodes, label) -> episodes.toString() to label },
        devicePlayback.value.stillWatchingEpisodes.toString(),
        { key -> key.toIntOrNull()?.let(devicePlayback::setStillWatchingEpisodes); stillWatchingDialog = false }, { stillWatchingDialog = false })
    dialog?.let { field -> draft?.let { value -> PhonePreferenceDialog(field, value, busy, { updated ->
        val row = if (subtitle) when (field) {
            PhonePreferenceField.AudioLanguage -> "Preferred audio"
            PhonePreferenceField.SubtitleMode -> "Show subtitles"
            else -> field.row
        } else field.row
        apply(updated, row)
    }, { dialog = null }) } }
}
