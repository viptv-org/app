package org.viptv.app.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.state.preferenceTarget

internal fun tvSubtitleRows(style: ProfilePreferences): List<String> =
    listOf("Audio language", "Subtitles", "Subtitle language") + subtitleStyleSettings(style).map { it.row }

@Composable
internal fun TvSubtitleSettings(prefs: TvSettingsPreferences, scale: Float, initial: FocusRequester, sidebar: FocusRequester,
    change: (TvSettingsPreferences, String) -> Unit, choose: (String, List<String>, String?, (String) -> Unit) -> Unit) {
    val mutations = LocalPendingMutation.current
    @Composable fun Row(row: String, value: String, choices: List<String>, requester: FocusRequester? = null,
        current: String? = value, apply: (TvSettingsPreferences, String) -> TvSettingsPreferences) =
        TvSettingsRow(row, scale = scale, pending = mutations.isPending(preferenceTarget(row)), value = value, requester = requester, left = sidebar) {
            choose(row, choices, current) { change(apply(prefs, it), row) }
        }
    Column(verticalArrangement = Arrangement.spacedBy(40.dp * scale)) {
        TvSettingsHeading("Subtitles & audio", scale)
        Row(horizontalArrangement = Arrangement.spacedBy(48.dp * scale)) {
            Column(Modifier.width(560.dp * scale), verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
                Row("Audio language", prefs.audioLanguage, audioLanguageChoices.map { it.second }, initial) { p, v -> p.copy(audioLanguage = v) }
                Row("Subtitles", subtitleModeLabel(prefs.subtitleMode, prefs.audioLanguageTag()),
                    subtitleModeChoices(prefs.audioLanguageTag()).map { it.second }) { p, v -> p.copy(subtitleMode = subtitleModeValue(v)) }
                Row("Subtitle language", prefs.subtitleLanguage, subtitleLanguageChoices.map { it.second }) { p, v -> p.copy(subtitleLanguage = v) }
                subtitleStyleSettings(prefs.subtitleStyle).forEach { setting ->
                    Row(setting.row, setting.label(prefs.subtitleStyle), setting.choices, current = setting.selected(prefs.subtitleStyle)) { p, v ->
                        p.copy(subtitleStyle = setting.choose(p.subtitleStyle, v)) }
                }
            }
            SubtitleStylePreview(prefs.subtitleStyle, Modifier.width(576.dp * scale).focusProperties { canFocus = false },
                size = (25.6f * scale).sp, rest = 28.dp * scale, corner = 14.dp * scale, padding = 10.dp * scale)
        }
    }
}
