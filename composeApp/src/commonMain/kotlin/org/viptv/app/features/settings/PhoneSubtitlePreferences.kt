package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.MutationFailure
import org.viptv.app.state.preferenceTarget
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.subtitleMode
import org.viptv.app.player.captionLook
import org.viptv.app.theme.Palette
import org.viptv.app.components.pointerSelectable
import org.viptv.app.components.TextButton

@Composable
internal fun PhoneSubtitlePreferences(value: ProfilePreferences, busy: Boolean, update: (ProfilePreferences, String) -> Unit,
    dialog: (PhonePreferenceField) -> Unit, short: Boolean = false) {
    val mutations = LocalPendingMutation.current
    var styleChoice by remember { mutableStateOf<SubtitleStyleSetting?>(null) }
    Column(Modifier.widthIn(max = 720.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SubtitleSettingsHeading("Language")
            PhonePreferenceGroup {
                PhonePreferenceRow("Preferred audio", phonePreferenceLanguage(value.preferred_audio_language, true), !busy,
                    pending = mutations.isPending(preferenceTarget("Preferred audio"))) { dialog(PhonePreferenceField.AudioLanguage) }
                PhonePreferenceDivider()
                PhonePreferenceRow("Subtitle language", phonePreferenceLanguage(value.preferred_subtitle_language, false), !busy,
                    pending = mutations.isPending(preferenceTarget("Subtitle language"))) { dialog(PhonePreferenceField.SubtitleLanguage) }
                PhonePreferenceDivider()
                PhonePreferenceRow("Show subtitles", subtitleModeLabel(value.subtitleMode, value.preferred_audio_language), !busy,
                    pending = mutations.isPending(preferenceTarget("Show subtitles"))) { dialog(PhonePreferenceField.SubtitleMode) }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SubtitleSettingsHeading("Appearance")
            SubtitleStylePreview(value, Modifier.widthIn(max = if (short) 213.dp else 356.dp).fillMaxWidth(),
                compactHeight = 120.dp.takeIf { short })
            PhonePreferenceGroup {
                subtitleStyleSettings(value).forEachIndexed { index, setting ->
                    if (index > 0) PhonePreferenceDivider()
                    val target = preferenceTarget(setting.row)
                    PhonePreferenceRow(setting.row, setting.label(value), !busy, pending = mutations.isPending(target)) { styleChoice = setting }
                }
            }
            SubtitleShadowNote(value)
        }
        SubtitleSynchronizationSettings()
    }
    styleChoice?.let { setting ->
        PhoneSubtitleStyleDialog(setting, value, short, update, { field -> styleChoice = null; dialog(field) }) { styleChoice = null }
    }
}

@Composable
internal fun SubtitleSettingFailure(target: org.viptv.app.state.MutationTarget, modifier: Modifier = Modifier) = MutationFailure(target, modifier)

@Composable
internal fun SubtitleColourSwatches(selected: String?, enabled: Boolean, modifier: Modifier = Modifier, size: Dp = 48.dp, choose: (String) -> Unit) {
    Row(modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        subtitleColourChoices.forEach { (hex, label) ->
            val chosen = selected == label
            Box(Modifier.size(size).semantics { contentDescription = "Text colour $label" }
                .border(if (chosen) 2.dp else 0.dp, if (chosen) Palette.text else Color.Transparent, CircleShape)
                .pointerSelectable(chosen, enabled = enabled, role = Role.RadioButton, onClick = { choose(label) }, shape = CircleShape)
                .padding(4.dp).clip(CircleShape).background(phonePreferenceColor(hex)))
        }
    }
}

@Composable
internal fun SubtitleShadowNote(value: ProfilePreferences) {
    if (captionLook(value).losesShadow) Text("No shadow with a background here.", color = Palette.secondary, fontSize = 12.sp, lineHeight = 16.sp)
}
