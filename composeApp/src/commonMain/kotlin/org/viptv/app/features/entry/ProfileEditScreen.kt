package org.viptv.app.features.entry

import org.viptv.app.components.DangerConfirmButton
import org.viptv.app.components.FormFailure
import org.viptv.app.components.AppTextField
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.connection.Profile
import org.viptv.app.components.BackControl
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.Button
import org.viptv.app.components.FormSaveLabel
import org.viptv.app.components.LocalBottomClearance
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.components.rememberFormSave
import org.viptv.app.components.TextButton
import org.viptv.app.state.PROFILE_DELETE
import org.viptv.app.state.PROFILE_PIN
import org.viptv.app.state.PROFILE_RENAME
import org.viptv.app.state.profileAvatarTarget
import org.viptv.app.state.profileMutationTarget
import org.viptv.app.theme.Palette

@Composable
fun ProfileEditScreen(
    profile: Profile?, count: Int, busy: Boolean, error: String?, compact: Boolean,
    back: () -> Unit, rename: (String, String) -> Unit, setPin: (String, String) -> Unit,
    setAvatar: (String, Int, String) -> Unit, delete: (String) -> Unit,
    television: Boolean = false, backChanged: ((() -> Unit)?) -> Unit = {}, pinAvailable: Boolean = true,
    editingCurrent: Boolean = true, openSettings: ((String) -> Unit)? = null, maturity: String? = null, language: String? = null,
) {
    if (television) {
        TvProfileEditScreen(profile, count, busy, error, back, rename, setPin, setAvatar, delete, backChanged = backChanged, pinAvailable = pinAvailable, editingCurrent = editingCurrent, openSettings = openSettings, maturity = maturity, language = language)
        return
    }
    if (compact) {
        MobileProfileEdit(profile, count, busy, error, back, rename, setPin, setAvatar, delete, pinAvailable = pinAvailable, editingCurrent = editingCurrent, openSettings = openSettings)
        return
    }
    SecureWindow(secure = pinAvailable || profile.requiresLocalPin(pinAvailable))
    var guidance by remember(profile?.id) { mutableStateOf<Boolean?>(null) }
    var name by remember(profile?.id) { mutableStateOf(profile?.name.orEmpty()) }
    var oldPin by remember(profile?.id) { mutableStateOf("") }
    var newPin by remember(profile?.id) { mutableStateOf("") }
    var confirmingDelete by remember(profile?.id) { mutableStateOf(false) }
    var pickingAvatar by remember(profile?.id) { mutableStateOf(false) }
    val nameForm = rememberFormSave(profileMutationTarget(PROFILE_RENAME))
    val pinForm = rememberFormSave(profileMutationTarget(PROFILE_PIN))
    val blocked = busy || profileWriteRunning()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val minHeight = (maxHeight - LocalBottomClearance.current - 48.dp).coerceAtLeast(0.dp)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).pageBottomClearance().padding(horizontal = 24.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().heightIn(min = minHeight), contentAlignment = Alignment.Center) {
                Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(top = 36.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("Edit profile", style = MaterialTheme.typography.headlineLarge)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        ProfileAvatar(profile, 88.dp, 18.dp)
                        TextButton(onClick = { pickingAvatar = true }, enabled = !blocked) { Text("Change avatar") }
                    }
                    MutationFailure(profileAvatarTarget(profile?.id.orEmpty()))
                    AppTextField(name, { name = it }, label = "Name", enabled = !blocked, modifier = Modifier.fillMaxWidth())
                    if (profile.requiresLocalPin(pinAvailable)) AppTextField(oldPin, { if (it.length <= 8 && it.all(Char::isDigit)) oldPin = it },
                        label = "Current PIN", enabled = !blocked, visualTransformation = PasswordVisualTransformation(), autocomplete = "one-time-code", modifier = Modifier.fillMaxWidth())
                    if (pinAvailable) {
                        AppTextField(newPin, { if (it.length <= 8 && it.all(Char::isDigit)) newPin = it },
                            label = if (profile?.locked == true) "New PIN (blank to remove)" else "Set PIN (optional)", enabled = !blocked,
                            visualTransformation = PasswordVisualTransformation(), autocomplete = "one-time-code", modifier = Modifier.fillMaxWidth())
                        Text("A local PIN keeps profiles separate in the app. The device owner can access local files.",
                            style = MaterialTheme.typography.bodySmall, color = Palette.secondary)
                    }
                    listOfNotNull(nameForm.failure, pinForm.failure, error).distinct().forEach { Text(it, color = MaterialTheme.colorScheme.error) }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { nameForm.sent(); rename(name, oldPin) }, enabled = !blocked && name.isNotBlank() && name != profile?.name) { FormSaveLabel(nameForm.pending, "Save name") }
                        if (pinAvailable) Button(onClick = { pinForm.sent(); setPin(oldPin, newPin) },
                            enabled = !blocked && (newPin.length in 4..8 || (profile?.locked == true && newPin.isEmpty()))) {
                            FormSaveLabel(pinForm.pending, if (profile?.locked == true && newPin.isEmpty()) "Remove PIN" else "Save PIN")
                        }
                    }
                    HorizontalDivider(color = Palette.raised)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton({ guidance = true }, enabled = !busy) { Text("Audio & subtitles") }
                        TextButton({ guidance = false }, enabled = !busy) { Text("Maturity rating") }
                        if (count > 1 && profile?.canDelete != false) TextButton(
                            onClick = { confirmingDelete = true },
                            enabled = !busy,
                            colors = ButtonDefaults.textButtonColors(contentColor = Palette.danger),
                        ) { Text("Delete profile") }
                    }
                }
            }
        }
        BackControl(back, Modifier.align(Alignment.TopStart).offset(x = 24.dp, y = 24.dp), desktop = true)
    }
    if (confirmingDelete) {
        val form = rememberFormSave(profileMutationTarget(PROFILE_DELETE))
        InputAlertDialog(onDismissRequest = { if (!blocked) confirmingDelete = false },
            title = { Text("Delete ${profile?.name}?") }, text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("This permanently removes this profile’s watch history, favorites and preferences.")
                FormFailure(form.failure)
            } },
            confirmButton = { DangerConfirmButton("Delete", onClick = { form.sent(); delete(oldPin) }, enabled = !blocked, pending = form.pending, pendingLabel = "Deleting…") },
            dismissButton = { TextButton(onClick = { confirmingDelete = false }, enabled = !blocked) { Text("Cancel") } })
    }
    if (pickingAvatar) AvatarPicker(profile, blocked, AvatarPickerLayout.Desktop, { pickingAvatar = false }, { pick, pin ->
        setAvatar(pick.style, pick.choice, pin); pickingAvatar = false
    }, pinAvailable = pinAvailable)
    guidance?.let { ProfilePreferenceGuidance(it, pinAvailable, editingCurrent, profile?.name, { guidance = null }, openSettings) }
}
