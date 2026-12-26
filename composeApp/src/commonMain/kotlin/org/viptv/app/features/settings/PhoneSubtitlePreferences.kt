package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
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
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.pointerSelectable
import org.viptv.app.components.TextButton
import org.viptv.app.components.revealedOnFailure
import org.viptv.app.state.preferenceTarget

@Composable
internal fun PhoneSubtitlePreferences(value: ProfilePreferences, busy: Boolean, update: (ProfilePreferences, String) -> Unit,
    dialog: (PhonePreferenceField) -> Unit) {
    SubtitleStylePreview(value)
    PhonePreferenceGroup {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            subtitleStyleSettings(value).forEach { setting ->
                val choose = { choice: String -> update(setting.choose(value, choice), setting.row) }
                PhoneSubtitleStyleSetting(setting.row, enabled = !busy, custom = when (setting) {
                    SubtitleStyleSetting.Background -> "Custom background" to { dialog(PhonePreferenceField.BackgroundColour) }
                    SubtitleStyleSetting.TextColour -> "Custom colour" to { dialog(PhonePreferenceField.TextColour) }
                    else -> null
                }) {
                    if (setting == SubtitleStyleSetting.TextColour) SubtitleColourSwatches(setting.selected(value), !busy, choose = choose)
                    else PhonePreferenceSegments(setting.choices.map { it to (shortSizes[it] ?: it) }, setting.selected(value).orEmpty(), !busy, choose = choose)
                    if (setting == SubtitleStyleSetting.EdgeStyle) SubtitleShadowNote(value)
                }
            }
        }
    }
    PhonePreferenceGroup {
        PhonePreferenceRow("Audio language", phonePreferenceLanguage(value.preferred_audio_language, true), !busy) { dialog(PhonePreferenceField.AudioLanguage) }
        PhonePreferenceDivider()
        PhonePreferenceRow("Subtitles", subtitleModeLabel(value.subtitleMode, value.preferred_audio_language), !busy) { dialog(PhonePreferenceField.SubtitleMode) }
        PhonePreferenceDivider()
        PhonePreferenceRow("Subtitle language", phonePreferenceLanguage(value.preferred_subtitle_language, false), !busy) { dialog(PhonePreferenceField.SubtitleLanguage) }
    }
}

private val shortSizes = mapOf("Small" to "S", "Medium" to "M", "Large" to "L", "Extra large" to "XL")

@Composable
private fun PhoneSubtitleStyleSetting(label: String, enabled: Boolean, custom: Pair<String, () -> Unit>?, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.revealedOnFailure(preferenceTarget(label)), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, Modifier.align(Alignment.CenterVertically), color = Palette.secondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            custom?.let { (name, open) -> TextButton(open, enabled = enabled, contentPadding = PaddingValues(0.dp)) { Text(name, fontSize = 12.sp) } }
        }
        content()
        MutationFailure(preferenceTarget(label))
    }
}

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
