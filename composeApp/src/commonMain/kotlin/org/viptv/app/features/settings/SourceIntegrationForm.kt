package org.viptv.app.features.settings

import org.viptv.app.components.AppTextField
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.aboveKeyboard
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*
import org.viptv.app.connection.SourceIntegrationSchema
import org.viptv.app.components.TextButton
import org.viptv.app.components.TitleActionRow
import org.viptv.app.components.CheckboxRow
import org.viptv.app.theme.Palette

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SourceIntegrationForm(schema: SourceIntegrationSchema, busy: Boolean, error: String?, dismiss: () -> Unit,
    save: (JsonObject) -> Unit) {
    SecureWindow(dialog = true)
    val values = remember(schema.plugin_id) { mutableStateMapOf<String, String>() }
    var selected by remember(schema.plugin_id) { mutableStateOf(schema.initialProviders()) }
    var hideAdult by remember(schema.plugin_id) { mutableStateOf(true) }
    val valid = schema.canSave(values)
    InputAlertDialog(onDismissRequest = { if (!busy) dismiss() },
        modifier = Modifier.aboveKeyboard(),
        title = { Text(schema.name) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            org.viptv.app.components.TvFocusScroll(horizontal = false) { Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                schema.savedSummary()?.let { Text(it, color = Palette.secondary) }
                schema.credential_fields.forEach { field ->
                    AppTextField(values[field.id].orEmpty(), { values[field.id] = it }, label = field.label, enabled = !busy, onEscape = { if (!busy) dismiss() },
                        keyboardOptions = if (field.secret) KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false) else KeyboardOptions.Default,
                        visualTransformation = if (field.secret) PasswordVisualTransformation() else VisualTransformation.None,
                        supportingText = if (schema.keepsSaved(field)) ({ Text(KEEP_SAVED_HINT) }) else null)
                }
                if (schema.provider_choices.isNotEmpty()) {
                    val recommended = schema.recommendedProviders()
                    TitleActionRow(
                        title = { Text("Providers · ${selected.size} of ${schema.maximum_providers}") },
                        modifier = Modifier.fillMaxWidth(),
                        actions = {
                            if (recommended.isNotEmpty()) TextButton({ selected = recommended }, enabled = !busy && selected != recommended) {
                                Text("Use recommended")
                            }
                        },
                    )
                    Text(when {
                        selected.isEmpty() && recommended.isNotEmpty() -> "No providers selected. Saving uses the recommended set."
                        recommended.isNotEmpty() -> "Recommended providers are selected by default. Pick up to ${schema.maximum_providers}; Anime marks anime-only providers."
                        else -> "Pick up to ${schema.maximum_providers}."
                    }, color = Palette.secondary)
                    schema.provider_choices.forEach { provider ->
                        val info = provider.providerInfo()
                        CheckboxRow(provider.id in selected, { checked ->
                            selected = if (checked) selected + provider.id else selected - provider.id
                        }, Modifier.fillMaxWidth(), enabled = !busy && (provider.id in selected || selected.size < schema.maximum_providers),
                            boxModifier = Modifier.minimumInteractiveComponentSize()) {
                            Column(Modifier.padding(start = 8.dp, top = 4.dp, bottom = 4.dp)) {
                                Text(provider.label)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    SourcePill(info.category.label,
                                        if (info.category == SourceProviderCategory.Anime) Palette.tertiary else Palette.secondary)
                                    if (info.recommended) SourcePill("Recommended", Palette.accent)
                                }
                            }
                        }
                    }
                }
                if (schema.supportsAdultFilter()) {
                    Text("Content filtering", style = MaterialTheme.typography.titleSmall)
                    CheckboxRow(hideAdult, { hideAdult = it }, Modifier.fillMaxWidth(), enabled = !busy,
                        boxModifier = Modifier.minimumInteractiveComponentSize()) {
                        Column(Modifier.padding(start = 4.dp)) {
                            Text("Hide adult / XXX content")
                            Text("Hides adult channels and titles from this playlist.", color = Palette.secondary)
                        }
                    }
                }
            } }
        }
    }, confirmButton = {
        TextButton({
            if (!busy && valid) save(schema.configuration(values, selected, hideAdult))
        }, enabled = valid && !busy) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text("Save")
        }
    }, dismissButton = { TextButton({ if (!busy) { values.clear(); dismiss() } }, enabled = !busy) { Text("Cancel") } })
}
