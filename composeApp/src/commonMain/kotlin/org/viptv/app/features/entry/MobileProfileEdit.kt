package org.viptv.app.features.entry

import org.viptv.app.components.DangerConfirmButton
import org.viptv.app.components.FormFailure
import org.viptv.app.components.AppTextField
import com.composables.icons.lucide.*

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.connection.Profile
import org.viptv.app.theme.Palette
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.BackControl
import org.viptv.app.components.FormSaveLabel
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.rememberFormSave
import org.viptv.app.state.PROFILE_DELETE
import org.viptv.app.state.PROFILE_PIN
import org.viptv.app.state.PROFILE_RENAME
import org.viptv.app.state.profileAvatarTarget
import org.viptv.app.state.profileMutationTarget
import org.viptv.app.components.TextButton
import org.viptv.app.components.IconButton
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.pageBottomClearance

@Composable
internal fun MobileProfileEdit(
    profile: Profile?, count: Int, busy: Boolean, error: String?,
    back: () -> Unit, rename: (String, String) -> Unit, setPin: (String, String) -> Unit,
    setAvatar: (String, Int, String) -> Unit, delete: (String) -> Unit, pinAvailable: Boolean = true, editingCurrent: Boolean = true, openSettings: ((String) -> Unit)? = null,
) {
    var guidance by remember(profile?.id) { mutableStateOf<Boolean?>(null) }
    var pickingAvatar by remember(profile?.id) { mutableStateOf(false) }
    var editingName by remember(profile?.id) { mutableStateOf(false) }
    var editingPin by remember(profile?.id) { mutableStateOf(false) }
    var confirmingDelete by remember(profile?.id) { mutableStateOf(false) }
    val writeRunning = profileWriteRunning()
    val blocked = busy || writeRunning
    org.viptv.app.components.TvFocusScroll(horizontal = false) { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).pageBottomClearance().padding(start = 16.dp, end = 16.dp, bottom = 32.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { BackControl(back) }
            Text("Edit profile", Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                TextButton(onClick = back) { Text("Done", fontSize = 16.sp, fontWeight = FontWeight.Bold) }
            }
        }
        Spacer(Modifier.height(12.dp))
        Column(Modifier.fillMaxWidth().pointerClickable(enabled = !blocked) { pickingAvatar = true },
            horizontalAlignment = Alignment.CenterHorizontally) {
            ProfileAvatar(profile, 104.dp, 22.dp)
            Spacer(Modifier.height(12.dp))
            Text("Change avatar", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        MutationFailure(profileAvatarTarget(profile?.id.orEmpty()), Modifier.align(Alignment.CenterHorizontally).padding(top = 12.dp))
        Spacer(Modifier.height(28.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0xFF1B1B1D))) {
            EditSettingRow("Name", profile?.name.orEmpty(), onClick = { editingName = true })
            EditSettingRow("Audio & subtitles", "", onClick = { if (!busy) guidance = true })
            EditSettingRow("Maturity rating", "", onClick = { if (!busy) guidance = false })
            if (pinAvailable) HorizontalDivider(color = Color.White.copy(alpha = .08f))
            if (pinAvailable) EditSettingRow("Profile lock", if (profile?.locked == true) "On" else "Off",
                subtitle = "Ask for a PIN on this device", onClick = { editingPin = true })
        }
        error?.let { Text(it, Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.error) }
        if (count > 1 && profile?.canDelete != false) {
            Spacer(Modifier.height(24.dp))
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0xFF1B1B1D))) {
                EditSettingRow("Delete profile", "", danger = true, onClick = { confirmingDelete = true })
            }
        }
    } }
    if (pickingAvatar) AvatarPicker(profile, blocked, AvatarPickerLayout.Phone, { pickingAvatar = false }, { pick, pin ->
        setAvatar(pick.style, pick.choice, pin); pickingAvatar = false
    }, pinAvailable = pinAvailable)
    if (editingName) NameDialog(profile, blocked, pinAvailable, { editingName = false }, rename)
    if (editingPin) PinDialog(profile, blocked, { editingPin = false }, setPin)
    guidance?.let { ProfilePreferenceGuidance(it, pinAvailable, editingCurrent, profile?.name, { guidance = null }, openSettings) }
    if (confirmingDelete) DeleteProfileDialog(profile, blocked, pinAvailable, { confirmingDelete = false }, delete)
}

@Composable
private fun EditSettingRow(title: String, value: String, subtitle: String? = null, danger: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = if (subtitle == null) 52.dp else 58.dp)
        .pointerClickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, color = if (danger) Palette.danger else Palette.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            subtitle?.let { Text(it, color = Palette.secondary, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        if (value.isNotEmpty()) Text(value, Modifier.widthIn(max = 160.dp), color = Palette.secondary, fontSize = 14.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (!danger) Text(" ›", color = Palette.secondary, fontSize = 20.sp)
    }
}

@Composable
private fun NameDialog(profile: Profile?, busy: Boolean, pinAvailable: Boolean, dismiss: () -> Unit, save: (String, String) -> Unit) {
    SecureWindow(secure = profile.requiresLocalPin(pinAvailable), dialog = true)
    var name by remember(profile?.id) { mutableStateOf(profile?.name.orEmpty()) }
    var pin by remember(profile?.id) { mutableStateOf("") }
    val form = rememberFormSave(profileMutationTarget(PROFILE_RENAME))
    val close = { if (!busy) dismiss() }
    InputAlertDialog(onDismissRequest = close, title = { Text("Name") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AppTextField(name, { if (it.length <= 64) name = it }, enabled = !busy, onEscape = close)
            if (profile.requiresLocalPin(pinAvailable)) PinField(pin, enabled = !busy, onEscape = close) { pin = it }
            FormFailure(form.failure)
        }
    }, confirmButton = { TextButton(onClick = { form.sent(); save(name, pin) }, enabled = !busy && name.isNotBlank() && (!profile.requiresLocalPin(pinAvailable) || pin.length in 4..8)) { FormSaveLabel(form.pending, "Save") } },
        dismissButton = { TextButton(onClick = dismiss, enabled = !busy) { Text("Cancel") } })
}

@Composable
private fun PinDialog(profile: Profile?, busy: Boolean, dismiss: () -> Unit, save: (String, String) -> Unit) {
    SecureWindow(dialog = true)
    var old by remember(profile?.id) { mutableStateOf("") }
    var next by remember(profile?.id) { mutableStateOf("") }
    val form = rememberFormSave(profileMutationTarget(PROFILE_PIN))
    val close = { if (!busy) dismiss() }
    InputAlertDialog(onDismissRequest = close, title = { Text(if (profile?.locked == true) "Change profile PIN" else "Set profile PIN") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (profile?.locked == true) PinField(old, enabled = !busy, onEscape = close) { old = it }
            PinField(next, if (profile?.locked == true) "New PIN (blank removes lock)" else "New PIN", enabled = !busy, onEscape = close) { next = it }
            FormFailure(form.failure)
        }
    }, confirmButton = { TextButton(onClick = { form.sent(); save(old, next) },
        enabled = !busy && (profile?.locked != true || old.length in 4..8) && (next.isEmpty() && profile?.locked == true || next.length in 4..8)) { FormSaveLabel(form.pending, "Save") } },
        dismissButton = { TextButton(onClick = dismiss, enabled = !busy) { Text("Cancel") } })
}

@Composable
private fun DeleteProfileDialog(profile: Profile?, busy: Boolean, pinAvailable: Boolean, dismiss: () -> Unit, delete: (String) -> Unit) {
    SecureWindow(secure = profile.requiresLocalPin(pinAvailable), dialog = true)
    var pin by remember(profile?.id) { mutableStateOf("") }
    val form = rememberFormSave(profileMutationTarget(PROFILE_DELETE))
    val close = { if (!busy) dismiss() }
    InputAlertDialog(onDismissRequest = close, title = { Text("Delete ${profile?.name}?") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("This permanently removes this profile’s watch history, favorites and preferences.")
            if (profile.requiresLocalPin(pinAvailable)) PinField(pin, enabled = !busy, onEscape = close) { pin = it }
            FormFailure(form.failure)
        } },
        confirmButton = { DangerConfirmButton("Delete", onClick = { form.sent(); delete(pin) }, enabled = !busy && (!profile.requiresLocalPin(pinAvailable) || pin.length in 4..8), pending = form.pending, pendingLabel = "Deleting…") },
        dismissButton = { TextButton(onClick = dismiss, enabled = !busy) { Text("Cancel") } })
}

@Composable
private fun PinField(value: String, label: String = "Current PIN", enabled: Boolean = true, onEscape: (() -> Unit)? = null, change: (String) -> Unit) {
    AppTextField(value, { if (it.length <= 8 && it.all(Char::isDigit)) change(it) }, enabled = enabled,
        label = label, visualTransformation = PasswordVisualTransformation(), autocomplete = "one-time-code", onEscape = onEscape)
}
