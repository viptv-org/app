package org.viptv.app.features.settings

import org.viptv.app.components.InputAlertDialog
import org.viptv.app.components.AppTextField
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.viptv.app.components.aboveKeyboard
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.theme.Palette
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.subtitleMode
import org.viptv.app.connection.withSubtitleMode
import org.viptv.app.components.pointerSelectable
import org.viptv.app.components.TextButton

internal enum class PhonePreferenceField { Source, Quality, Hdr, SubtitleMode, AudioLanguage, SubtitleLanguage, TextColour, BackgroundColour }

internal val PhonePreferenceField.row: String
    get() = when (this) {
        PhonePreferenceField.Source -> "Default source"
        PhonePreferenceField.Quality -> "Preferred quality"
        PhonePreferenceField.Hdr -> "HDR and Dolby Vision"
        PhonePreferenceField.SubtitleMode -> "Show subtitles"
        PhonePreferenceField.AudioLanguage -> "Preferred audio"
        PhonePreferenceField.SubtitleLanguage -> "Subtitle language"
        PhonePreferenceField.TextColour -> "Text colour"
        PhonePreferenceField.BackgroundColour -> "Background"
    }

internal fun phonePreferenceTag(value: String): Boolean = value.isEmpty() || value.length <= 32 &&
    value.split('-').let { parts -> parts.first().length in 2..3 && parts.withIndex().all { (i, part) ->
        part.isNotEmpty() && part.length <= 8 && part.all { it in 'A'..'Z' || it in 'a'..'z' || i > 0 && it in '0'..'9' }
    } }

@Composable
internal fun PhonePreferenceDialog(field: PhonePreferenceField, value: ProfilePreferences, busy: Boolean,
    update: (ProfilePreferences) -> Unit, close: () -> Unit) {
    val title = when (field) {
        PhonePreferenceField.Source -> "Default source"; PhonePreferenceField.Quality -> "Preferred quality"
        PhonePreferenceField.Hdr -> "HDR and Dolby Vision"; PhonePreferenceField.SubtitleMode -> "Show subtitles"
        PhonePreferenceField.AudioLanguage -> "Preferred audio"; PhonePreferenceField.SubtitleLanguage -> "Subtitle language"
        PhonePreferenceField.TextColour -> "Text colour"; PhonePreferenceField.BackgroundColour -> "Background colour"
    }
    val current = when (field) {
        PhonePreferenceField.Source -> value.source_selection; PhonePreferenceField.Quality -> value.max_quality_height?.toString().orEmpty()
        PhonePreferenceField.Hdr -> value.hdr_preference; PhonePreferenceField.SubtitleMode -> value.subtitleMode
        PhonePreferenceField.AudioLanguage -> value.preferred_audio_language.orEmpty(); PhonePreferenceField.SubtitleLanguage -> value.preferred_subtitle_language.orEmpty()
        PhonePreferenceField.TextColour -> value.subtitle_text_color; PhonePreferenceField.BackgroundColour -> value.subtitle_background_color
    }
    val language = field in listOf(PhonePreferenceField.AudioLanguage, PhonePreferenceField.SubtitleLanguage)
    val custom = language || field in listOf(PhonePreferenceField.TextColour, PhonePreferenceField.BackgroundColour)
    var entry by remember(field) { mutableStateOf(current) }
    fun apply(selected: String) {
        update(when (field) {
            PhonePreferenceField.Source -> value.copy(source_selection = selected)
            PhonePreferenceField.Quality -> value.copy(max_quality_height = selected.toIntOrNull())
            PhonePreferenceField.Hdr -> value.copy(hdr_preference = selected)
            PhonePreferenceField.SubtitleMode -> value.withSubtitleMode(selected)
            PhonePreferenceField.AudioLanguage -> value.copy(preferred_audio_language = selected.takeIf(String::isNotEmpty))
            PhonePreferenceField.SubtitleLanguage -> value.copy(preferred_subtitle_language = selected.takeIf(String::isNotEmpty))
            PhonePreferenceField.TextColour -> value.copy(subtitle_text_color = selected.uppercase())
            PhonePreferenceField.BackgroundColour -> value.copy(subtitle_background_color = selected.uppercase())
        }); close()
    }
    val choices = when (field) {
        PhonePreferenceField.Source -> listOf("best" to "Best match", "ask" to "Always ask")
        PhonePreferenceField.Quality -> (listOf<Int?>(null, 720, 1080, 2160) + value.max_quality_height).distinct().map {
            it?.toString().orEmpty() to (it?.let { height -> if (height == 2160) "4K" else "${height}p" } ?: "Auto") }
        PhonePreferenceField.Hdr -> hdrPreferenceChoices
        PhonePreferenceField.SubtitleMode -> subtitleModeChoices(value.preferred_audio_language)
        PhonePreferenceField.AudioLanguage -> audioLanguageChoices
        PhonePreferenceField.SubtitleLanguage -> subtitleLanguageChoices
        else -> emptyList()
    }
    val valid = if (language) phonePreferenceTag(entry) else entry.startsWith('#') &&
        (entry.length == 7 || field == PhonePreferenceField.BackgroundColour && entry.length == 9) && entry.drop(1).all { it.isDigit() && it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }
    // Material's text slot shrinks and scrolls while its title and actions stay fixed, so apply IME padding inside this dialog's layout.
    InputAlertDialog(onDismissRequest = { if (!busy) close() },
        modifier = Modifier.aboveKeyboard(), textScrolls = true, title = { Text(title) },
        text = { org.viptv.app.components.TvFocusScroll(horizontal = false) { Column(Modifier.heightIn(max = 450.dp).verticalScroll(rememberScrollState()).selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            choices.forEach { (key, label) -> Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).pointerSelectable(current.equals(key, true),
                enabled = !busy, role = Role.RadioButton, onClick = { apply(key) }), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(current.equals(key, true), onClick = null, enabled = !busy); Spacer(Modifier.width(8.dp))
                val note = if (field == PhonePreferenceField.SubtitleMode) subtitleModeNote(key) else null
                if (note == null) Text(label) else Column { Text(label); Text(note, fontSize = 12.sp, color = Palette.secondary) }
            } }
            if (custom) AppTextField(entry, { entry = it.take(if (language) 32 else 9) }, enabled = !busy,
                label = if (language) "Language tag" else title, onEscape = { if (!busy) close() }, supportingText = { Text(if (language) "For example en or pt-BR. Empty uses the default."
                    else if (field == PhonePreferenceField.BackgroundColour) "Use #RRGGBB or #AARRGGBB, including transparency." else "Use #RRGGBB.") })
        } } }, confirmButton = {
            if (custom) TextButton({ apply(entry) }, enabled = !busy && valid) { Text("Use value") }
        }, dismissButton = { TextButton(close, enabled = !busy) { Text("Cancel") } })
}

@Composable
internal fun PhoneChoiceDialog(title: String, choices: List<Pair<String, String>>, current: String, choose: (String) -> Unit, close: () -> Unit) {
    InputAlertDialog(onDismissRequest = close, title = { Text(title) },
        text = { Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            choices.forEach { (key, label) -> Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).pointerSelectable(current == key,
                role = Role.RadioButton, onClick = { choose(key) }), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(current == key, onClick = null); Spacer(Modifier.width(8.dp)); Text(label)
            } }
        } }, confirmButton = {}, dismissButton = { TextButton(close) { Text("Cancel") } })
}

@Composable
internal fun PhoneSubtitleStyleDialog(setting: SubtitleStyleSetting, value: ProfilePreferences, short: Boolean,
    update: (ProfilePreferences, String) -> Unit, custom: (PhonePreferenceField) -> Unit, close: () -> Unit) {
    val target = org.viptv.app.state.preferenceTarget(setting.row)
    val mutations = org.viptv.app.components.LocalPendingMutation.current
    val pending = mutations.isPending(target)
    val chosen = setting.selected(value)
    InputAlertDialog(onDismissRequest = close, textScrolls = false, title = { Text(setting.row) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SubtitleStylePreview(value, Modifier.widthIn(max = if (short) 213.dp else 320.dp).fillMaxWidth(),
                compactHeight = 120.dp.takeIf { short })
            Column(Modifier.heightIn(max = if (short) 95.dp else 250.dp).verticalScroll(rememberScrollState()).selectableGroup()) {
                setting.choices.forEach { choice ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .pointerSelectable(chosen == choice, enabled = !pending, role = Role.RadioButton, onClick = {
                            if (chosen != choice) update(setting.choose(value, choice), setting.row)
                        }), verticalAlignment = Alignment.CenterVertically) {
                        if (chosen == choice && pending) org.viptv.app.components.MutationSpinner(24.dp)
                        else RadioButton(chosen == choice, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text(choice)
                    }
                }
            }
            SubtitleSettingFailure(target)
            val extra = when (setting) {
                SubtitleStyleSetting.Background -> "Custom background" to PhonePreferenceField.BackgroundColour
                SubtitleStyleSetting.TextColour -> "Custom colour" to PhonePreferenceField.TextColour
                else -> null
            }
            if (extra != null) TextButton({ custom(extra.second) }, enabled = !pending) { Text(extra.first) }
        }
    }, confirmButton = { TextButton(close) { Text("Done") } })
}
