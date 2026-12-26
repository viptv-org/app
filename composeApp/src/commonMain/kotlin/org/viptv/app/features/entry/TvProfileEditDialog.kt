package org.viptv.app.features.entry

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.rememberFormSave
import org.viptv.app.connection.Profile
import org.viptv.app.features.settings.TvDeleteProfileDialog
import org.viptv.app.features.settings.TvDialogAction
import org.viptv.app.features.settings.TvDialogField
import org.viptv.app.features.settings.TvDialogPanel
import org.viptv.app.features.settings.TvFailure
import org.viptv.app.features.settings.TvProfileNameDialog
import org.viptv.app.features.settings.pinDigits
import org.viptv.app.features.settings.rememberTvDialogStops
import org.viptv.app.state.MutationKind
import org.viptv.app.state.PROFILE_DELETE
import org.viptv.app.state.PROFILE_PIN
import org.viptv.app.state.PROFILE_RENAME
import org.viptv.app.state.profileMutationTarget
import org.viptv.app.theme.Palette

@Composable
internal fun TvProfileEditDialog(action: TvProfileEditAction, profile: Profile?, busy: Boolean, dismiss: () -> Unit,
    rename: (String, String) -> Unit, setPin: (String, String) -> Unit, delete: (String) -> Unit, pinAvailable: Boolean = true,
    editingCurrent: Boolean = true, openSettings: ((String) -> Unit)? = null, scale: Float = 1f) {
    if(action==TvProfileEditAction.Language||action==TvProfileEditAction.Maturity){
        ProfilePreferenceGuidance(action==TvProfileEditAction.Language,pinAvailable,editingCurrent,profile?.name,dismiss,openSettings, television = true, scale = scale)
        return
    }
    val writeRunning = profileWriteRunning()
    val blocked = busy || writeRunning
    if (action == TvProfileEditAction.Pin) {
        val form = rememberFormSave(profileMutationTarget(PROFILE_PIN))
        TvProfileLockDialog(profile, blocked, form.failure, scale, dismiss, { old, next -> form.sent(); setPin(old, next) },
            pinAvailable, form.pending)
        return
    }
    val pinRequired = profile.requiresLocalPin(pinAvailable)
    if (action == TvProfileEditAction.Name) {
        val form = rememberFormSave(profileMutationTarget(PROFILE_RENAME))
        TvProfileNameDialog(profile?.name.orEmpty(), pinRequired, blocked, form.failure, dismiss,
            save = { name, pin -> form.sent(); rename(name, pin) }, pending = form.pending, scale = scale)
        return
    }
    val form = rememberFormSave(profileMutationTarget(PROFILE_DELETE))
    TvDeleteProfileDialog(profile?.name.orEmpty(), pinRequired, blocked, form.failure, dismiss,
        delete = { pin -> form.sent(); delete(pin) }, pending = form.pending, scale = scale)
}

@Composable
internal fun profileWriteRunning() = LocalPendingMutation.current.pending.running(MutationKind.Profile)

@Composable
internal fun TvProfileLockDialog(profile: Profile?, busy: Boolean, failure: String?, scale: Float, dismiss: () -> Unit,
    setPin: (String, String) -> Unit, pinAvailable: Boolean = true, pending: Boolean = false) {
    SecureWindow()
    var currentPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var currentEntered by remember { mutableStateOf(false) }
    val locked = profile?.locked == true
    val needsCurrent = profile.requiresLocalPin(pinAvailable)
    val enteringCurrent = needsCurrent && !currentEntered
    LaunchedEffect(pending) { if (!pending && failure != null) currentEntered = false }
    val removing = locked && newPin.isEmpty()
    val valid = newPin.length in 4..8 || removing
    val stops = rememberTvDialogStops(4)
    val currentStop = stops[0]
    val newStop = stops[1]
    val actionStop = stops[2]
    val cancelStop = stops[3]
    val stageStops = if (enteringCurrent) listOf(currentStop, actionStop, cancelStop) else listOf(newStop, actionStop, cancelStop)
    val close = { if (!busy) dismiss() }
    TvDialogPanel(scale, if (enteringCurrent) "Enter the current PIN" else "Profile lock", stageStops,
        if (enteringCurrent) currentStop else newStop, close, actions = {
            TvDialogAction(scale, if (pending) "Saving…" else if (enteringCurrent) "Continue" else if (removing) "Remove PIN" else "Save", actionStop,
                danger = removing && !enteringCurrent, enabled = if (enteringCurrent) !busy && currentPin.length in 4..8 else !busy && valid) {
                if (enteringCurrent) currentEntered = true
                else setPin(currentPin, newPin)
            }
            TvDialogAction(scale, "Cancel", cancelStop, enabled = !busy) { dismiss() }
        }) {
        Text(if (enteringCurrent) "This profile is locked. Enter its current PIN to change the lock."
            else if (locked) "Enter a new PIN, or save it empty to remove the lock."
            else "Ask for a PIN before this profile opens.",
            color = Palette.secondary, fontSize = (26 * scale).sp, lineHeight = (38 * scale).sp)
        Spacer(Modifier.height((24 * scale).dp))
        if (enteringCurrent) {
            TvDialogField("Current PIN", currentPin, scale, !busy, currentStop, secret = true, onEscape = close) {
                currentPin = pinDigits(it)
            }
        } else {
            TvDialogField("New PIN", newPin, scale, !busy, newStop, secret = true, onEscape = close) { newPin = pinDigits(it) }
        }
        TvFailure(failure, scale)
    }
}
