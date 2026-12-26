package org.viptv.app.features.settings

import org.viptv.app.components.DangerConfirmButton
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.FormFailure
import org.viptv.app.components.AppTextField
import org.viptv.app.components.Button
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.PhoneSheet
import org.viptv.app.components.TextButton
import org.viptv.app.components.dangerButtonColors
import org.viptv.app.connection.AccountDevice
import org.viptv.app.connection.cleanDeviceName
import org.viptv.app.theme.Palette

internal sealed interface DeviceSignOut {
    val title: String
    val body: String
    val confirm: String

    data class One(val name: String) : DeviceSignOut {
        override val title get() = "Sign out $name?"
        override val body get() = "This device will need to sign in again. Your profiles, lists and history stay on your account."
        override val confirm get() = "Sign out"
    }
    data object Others : DeviceSignOut {
        override val title = "Sign out all other devices?"
        override val body = "Every device except this one will need to sign in again. Your profiles, lists and history stay on your account."
        override val confirm = "Sign out other devices"
    }
    data object All : DeviceSignOut {
        override val title = "Sign out of all devices?"
        override val body = "Every device, including this one, will need to sign in again. Your profiles, lists and history stay on your account."
        override val confirm = "Sign out of all devices"
    }
}

@Composable
internal fun AccountDeviceConfirmation(kind: DeviceSignOut, error: String?, dismiss: () -> Unit, confirm: () -> Unit,
    pending: Boolean = false) {
    var submitting by remember { mutableStateOf(false) }
    LaunchedEffect(pending, error) { if (!pending) submitting = false }
    val locked = submitting || pending
    InputAlertDialog(onDismissRequest = { if (!locked) dismiss() }, containerColor = Palette.surface,
        title = { Text(kind.title) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(kind.body)
            error?.let { Text(it, color = Palette.danger) }
        } },
        // The guard re-reads the live state: a repeat press inside the same frame must not publish twice.
        confirmButton = { DangerConfirmButton(kind.confirm, onClick = { if (!submitting && !pending) { submitting = true; confirm() } },
            enabled = !locked, pending = locked, pendingLabel = "Signing out…") },
        dismissButton = { TextButton({ if (!locked) dismiss() }, enabled = !locked) { Text("Cancel") } })
}

@Composable
internal fun RenameDeviceDialog(current: String, sheet: Boolean, pending: Boolean, failure: String?, save: (String) -> Unit,
    dismiss: () -> Unit) {
    var typed by remember { mutableStateOf(current) }
    var submitted by remember { mutableStateOf(false) }
    LaunchedEffect(pending) { if (!pending) submitted = false }
    val locked = pending || submitted
    val trimmed = typed.trim()
    val valid = trimmed.isNotEmpty() && trimmed != current
    val submit = { if (valid && !submitted && !pending) { submitted = true; save(trimmed) } }
    val close = { if (!locked) dismiss() }
    val field = @Composable {
        AppTextField(typed, { typed = cleanDeviceName(it) }, Modifier.fillMaxWidth(), enabled = !locked, label = "Device name",
            isError = failure != null, onEscape = close)
        Text("Only shown in your account's device list.", color = Palette.secondary, fontSize = 13.sp, lineHeight = 18.sp)
        FormFailure(failure, fontSize = 13.sp, lineHeight = 18.sp)
    }
    val saveLabel = @Composable {
        if (locked) { MutationSpinner(16.dp); Spacer(Modifier.width(8.dp)); Text("Saving…") } else Text("Save")
    }
    if (sheet) PhoneSheet(visible = true, title = "Rename device", dismiss = close, touch = true, closeEnabled = !locked,
        closeLabel = "Cancel", dragEnabled = !locked) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            field()
            Button(submit, Modifier.fillMaxWidth().heightIn(min = 44.dp), enabled = valid && !locked, shape = RoundedCornerShape(12.dp)) {
                saveLabel()
            }
            TextButton(close, Modifier.fillMaxWidth(), enabled = !locked) { Text("Cancel") }
        }
    } else InputAlertDialog(onDismissRequest = close, containerColor = Palette.surface, title = { Text("Rename device") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { field() } },
        confirmButton = { TextButton(submit, enabled = valid && !locked) { saveLabel() } },
        dismissButton = { TextButton(close, enabled = !locked) { Text("Cancel") } })
}

@Composable
internal fun DeviceMoreSheet(device: AccountDevice, now: Long, clock24: Boolean, rename: (() -> Unit)?, signOut: (() -> Unit)?,
    dismiss: () -> Unit) {
    PhoneSheet(visible = true, title = device.displayName(), dismiss = dismiss, touch = true) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 24.dp)) {
            Text(device.platformLine(), Modifier.padding(horizontal = 12.dp), color = Palette.secondary, fontSize = 13.sp, lineHeight = 18.sp)
            Text(device.activityLine(now, clock24).joinToString(" · "), Modifier.padding(horizontal = 12.dp).padding(bottom = 8.dp),
                color = Palette.tertiary, fontSize = 13.sp, lineHeight = 18.sp)
            rename?.let { SheetAction("Rename", danger = false, click = it) }
            signOut?.let { SheetAction("Sign out", danger = true, click = it) }
        }
    }
}

@Composable
private fun SheetAction(label: String, danger: Boolean, click: () -> Unit) {
    TextButton(click, Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 12.dp),
        colors = if (danger) dangerButtonColors() else ButtonDefaults.textButtonColors(contentColor = Palette.text)) {
        Text(label, Modifier.fillMaxWidth(), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}
