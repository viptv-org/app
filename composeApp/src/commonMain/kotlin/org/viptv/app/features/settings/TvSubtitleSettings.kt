package org.viptv.app.features.settings

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.features.player.repeatPlayerRows
import org.viptv.app.state.preferenceTarget

internal fun tvSubtitleRows(style: ProfilePreferences): List<String> =
    listOf("Preferred audio", "Subtitle language", "Show subtitles") + subtitleStyleSettings(style).map { it.row }

@Composable
internal fun TvSubtitleSettings(prefs: TvSettingsPreferences, scale: Float, initial: FocusRequester, sidebar: FocusRequester,
    change: (TvSettingsPreferences, String) -> Unit, choose: (String, List<String>, String?, (String) -> Unit) -> Unit) {
    val mutations = LocalPendingMutation.current
    var styleChoice by remember { mutableStateOf<SubtitleStyleSetting?>(null) }
    @Composable fun Row(row: String, value: String, requester: FocusRequester? = null, activate: () -> Unit) {
        val target = preferenceTarget(row)
        TvSettingsRow(row, scale = scale, pending = mutations.isPending(target), value = value, requester = requester,
            left = sidebar, rowHeight = 72, activate = activate)
        if (mutations.failure(target) != null) TvSettingsRow("Couldn't save this setting. Try again.", scale = scale,
            value = "Try again", rowHeight = 72, left = sidebar) { mutations.retry(target) }
    }
    Column(Modifier.repeatPlayerRows().focusGroup(), verticalArrangement = Arrangement.spacedBy(24.dp * scale)) {
        TvSettingsHeading("Subtitles & audio", scale)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp * scale)) {
            SubtitleSettingsHeading("Language", scale, television = true)
            Row("Preferred audio", prefs.audioLanguage, initial) {
                choose("Preferred audio", audioLanguageChoices.map { it.second }, prefs.audioLanguage) { change(prefs.copy(audioLanguage = it), "Preferred audio") }
            }
            Row("Subtitle language", prefs.subtitleLanguage) {
                choose("Subtitle language", subtitleLanguageChoices.map { it.second }, prefs.subtitleLanguage) { change(prefs.copy(subtitleLanguage = it), "Subtitle language") }
            }
            val mode = subtitleModeLabel(prefs.subtitleMode, prefs.audioLanguageTag())
            Row("Show subtitles", mode) {
                choose("Show subtitles", subtitleModeChoices(prefs.audioLanguageTag()).map { it.second }, mode) { change(prefs.copy(subtitleMode = subtitleModeValue(it)), "Show subtitles") }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp * scale)) {
            SubtitleSettingsHeading("Appearance", scale, television = true)
            SubtitleStylePreview(prefs.subtitleStyle, Modifier.width(480.dp * scale).focusProperties { canFocus = false },
                size = (24 * scale).sp, rest = 24.dp * scale, corner = 14.dp * scale, padding = 10.dp * scale)
            subtitleStyleSettings(prefs.subtitleStyle).forEach { setting ->
                Row(setting.row, setting.label(prefs.subtitleStyle)) { styleChoice = setting }
            }
            SubtitleShadowNote(prefs.subtitleStyle)
        }
        SubtitleSynchronizationSettings(scale, sidebar)
    }
    styleChoice?.let { setting ->
        val target = preferenceTarget(setting.row)
        val current = setting.selected(prefs.subtitleStyle)
        TvSettingsChoiceDialog(TvSettingsChoice(setting.row, setting.choices, current, { value ->
            if (value != current && !mutations.isPending(target)) change(prefs.copy(subtitleStyle = setting.choose(prefs.subtitleStyle, value)), setting.row)
        }), scale, dismiss = { styleChoice = null }, keepOpen = true, preview = {
            SubtitleStylePreview(prefs.subtitleStyle, Modifier.width(320.dp * scale), size = (20 * scale).sp,
                rest = 16.dp * scale, compactHeight = 140.dp * scale)
            if (mutations.failure(target) != null) SubtitleSettingFailure { mutations.retry(target) }
        }, pending = mutations.isPending(target))
    }
}
