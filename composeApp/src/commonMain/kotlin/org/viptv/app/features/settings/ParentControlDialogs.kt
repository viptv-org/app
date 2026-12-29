package org.viptv.app.features.settings

import org.viptv.app.components.DangerConfirmButton
import org.viptv.app.components.FormFailure
import org.viptv.app.components.FormSaveLabel
import org.viptv.app.components.AppTextField
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.connection.*
import org.viptv.app.theme.Palette
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.TextButton
import org.viptv.app.components.Switch
import org.viptv.app.components.FilterChip
import org.viptv.app.components.TvFocusScroll

@Composable
internal fun ParentPinDialog(mode: String, configured: Boolean, busy: Boolean, failure: String?, dismiss: () -> Unit,
    submit: (String, String) -> Unit, pending: Boolean = false) {
    val blocked = busy || pending
    SecureWindow(dialog = true)
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    val needsCurrent = configured || mode != "save"
    val changesPin = mode == "save"
    val mismatch = confirmation.isNotEmpty() && next != confirmation
    val valid = (!needsCurrent || validParentPin(current)) && (!changesPin || validParentPin(next) && next == confirmation)
    LaunchedEffect(Unit) { withFrameNanos { }; first.requestFocus() }
    InputAlertDialog(onDismissRequest = { if (!blocked) dismiss() },
        title = { Text(when (mode) { "unlock" -> "Unlock parental controls"; "remove" -> "Remove parent PIN?"; else -> if (configured) "Change parent PIN" else "Set parent PIN" }) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (mode == "remove") Text("The household PIN will be removed. Kids restrictions must be off for every profile.")
            if (needsCurrent) ParentPinField(if (mode == "unlock") "Parent PIN" else "Current PIN", current, { current = it }, !busy, Modifier.focusRequester(first), onEscape = { if (!busy) dismiss() })
            if (changesPin) {
                ParentPinField("New PIN", next, { next = it }, !busy, if (needsCurrent) Modifier else Modifier.focusRequester(first), onEscape = { if (!busy) dismiss() })
                ParentPinField("Confirm new PIN", confirmation, { confirmation = it }, !busy,
                    if (mismatch) Modifier.semantics { error("PINs do not match") } else Modifier, mismatch, onEscape = { if (!busy) dismiss() })
                Text(if (mismatch) "PINs do not match." else "Use 4 to 8 digits. Keep your parent PIN private.", color = if (mismatch) Palette.danger else Palette.secondary)
            }
            FormFailure(failure)
        } },
        confirmButton = {
            val label = when (mode) { "unlock" -> "Unlock"; "remove" -> "Remove PIN"; else -> "Save PIN" }
            if (mode == "remove") DangerConfirmButton(label, onClick = { if (!blocked && valid) submit(current, "") },
                enabled = !blocked && valid, pending = pending, pendingLabel = "Saving…")
            else TextButton({ if (!blocked && valid) submit(current, if (changesPin) next else "") }, enabled = !blocked && valid) {
                FormSaveLabel(pending, label, "Saving…")
            }
        },
        dismissButton = { TextButton(dismiss, enabled = !blocked) { Text("Cancel") } })
}

@Composable
private fun ParentPinField(label: String, value: String, change: (String) -> Unit, enabled: Boolean,
    modifier: Modifier = Modifier, invalid: Boolean = false, onEscape: (() -> Unit)? = null) {
    AppTextField(value, { change(it.filter { c -> c in '0'..'9' }.take(8)) }, modifier.fillMaxWidth(),
        enabled = enabled, label = label, isError = invalid,
        visualTransformation = PasswordVisualTransformation(), autocomplete = "one-time-code", onEscape = onEscape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
}

@Composable
internal fun LeavePinDialog(profileName: String, configured: Boolean, busy: Boolean, failure: String?,
    dismiss: () -> Unit, submit: (String, String) -> Unit, pending: Boolean = false) {
    val blocked = busy || pending
    SecureWindow(dialog = true)
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    val mismatch = confirmation.isNotEmpty() && next != confirmation
    val canSave = (!configured || validParentPin(current)) && validParentPin(next) && next == confirmation
    val canRemove = !configured || validParentPin(current)
    LaunchedEffect(Unit) { withFrameNanos { }; first.requestFocus() }
    InputAlertDialog(onDismissRequest = { if (!blocked) dismiss() },
        title = { Text(if (configured) "Change ${profileName}’s leave PIN" else "Set ${profileName}’s leave PIN") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Ask for this PIN before leaving ${profileName}’s profile.", color = Palette.secondary)
            if (configured) ParentPinField("Current PIN", current, { current = it }, !busy, Modifier.focusRequester(first), onEscape = { if (!busy) dismiss() })
            ParentPinField("New PIN", next, { next = it }, !busy, if (configured) Modifier else Modifier.focusRequester(first), onEscape = { if (!busy) dismiss() })
            ParentPinField("Confirm new PIN", confirmation, { confirmation = it }, !busy,
                if (mismatch) Modifier.semantics { error("PINs do not match") } else Modifier, mismatch, onEscape = { if (!busy) dismiss() })
            Text(if (mismatch) "PINs do not match." else "Use 4 to 8 digits.", color = if (mismatch) Palette.danger else Palette.secondary)
            FormFailure(failure)
        } },
        confirmButton = { TextButton({ if (!blocked && canSave) submit(current, next) }, enabled = !blocked && canSave) {
            if (pending) { MutationSpinner(16.dp); Spacer(Modifier.width(8.dp)); Text("Saving…") } else Text("Save PIN")
        } },
        dismissButton = { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (configured) DangerConfirmButton("Remove PIN", onClick = { if (!blocked && canRemove) submit(current, "") },
                enabled = !blocked && canRemove)
            TextButton(dismiss, enabled = !blocked) { Text("Cancel") }
        } })
}

@Composable
internal fun KidsPolicyDialog(profile: ServerProfile, policy: KidsPolicy, pinConfigured: Boolean, busy: Boolean,
    failure: String?, dismiss: () -> Unit, save: (KidsPolicy) -> Unit, pending: Boolean = false) {
    val blocked = busy || pending
    var enabled by remember(profile.id, policy) { mutableStateOf(policy.enabled) }
    var age by remember(profile.id, policy) { mutableStateOf(policy.max_age.toString()) }
    var movie by remember(profile.id, policy) { mutableStateOf(policy.movie_rating) }
    var series by remember(profile.id, policy) { mutableStateOf(policy.series_rating) }
    var unrated by remember(profile.id, policy) { mutableStateOf(policy.allow_unrated) }
    val parsed = age.toIntOrNull()
    val valid = parsed != null && parsed in 0..17 && (!enabled || pinConfigured)
    val editable = !busy && enabled
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { withFrameNanos { }; first.requestFocus() }
    InputAlertDialog(onDismissRequest = { if (!blocked) dismiss() }, textScrolls = true, title = { Text("Restrictions for ${profile.name}") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Kids restrictions")
                Switch(enabled, { enabled = it }, enabled = !busy && pinConfigured)
            }
            if (!pinConfigured) Text("Set a parent PIN before enabling kids restrictions.", color = Palette.secondary)
            AppTextField(age, { age = it.filter { c -> c in '0'..'9' }.take(2) },
                label = "Maximum age", modifier = Modifier.focusRequester(first),
                supportingText = { Text("Used for any kind without its own rating limit.") },
                enabled = editable, isError = enabled && (parsed == null || parsed !in 0..17),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), onEscape = { if (!busy) dismiss() })
            if (policy.ratings.movie.isNotEmpty())
                RatingChoices("Movies up to", policy.ratings.movie, movie, editable) { movie = it }
            if (policy.ratings.series.isNotEmpty())
                RatingChoices("Series up to", policy.ratings.series, series, editable) { series = it }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Allow titles with no rating")
                    Text("Unrated titles and titles whose ratings disagree stay hidden unless you allow them.",
                        color = Palette.secondary, style = MaterialTheme.typography.bodySmall)
                }
                Switch(unrated, { unrated = it }, enabled = editable)
            }
            FormFailure(failure)
        } }, confirmButton = { TextButton({
            if (valid && !blocked) save(KidsPolicy(enabled, requireNotNull(parsed), movie, series, unrated))
        }, enabled = valid && !blocked) {
            if (pending) { MutationSpinner(16.dp); Spacer(Modifier.width(8.dp)); Text("Saving…") } else Text("Save restrictions")
        } },
        dismissButton = { TextButton(dismiss, enabled = !blocked) { Text("Cancel") } })
}

@Composable
internal fun RatingChoices(title: String, labels: List<RatingLabel>, selected: String?, enabled: Boolean,
    choose: (String?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title)
        TvFocusScroll(horizontal = true) { Row(Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected == null, { choose(null) }, enabled = enabled, label = { Text("All ratings") })
            labels.forEach { label ->
                FilterChip(selected == label.label, { choose(label.label) }, enabled = enabled, label = { Text(label.label) })
            }
        } }
    }
}
