package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.KeyRound
import com.composables.icons.lucide.Lucide
import org.viptv.app.components.AppTextField
import org.viptv.app.components.Button
import org.viptv.app.components.CheckboxRow
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.Switch
import org.viptv.app.components.TextButton
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.components.pointerToggleable
import org.viptv.app.connection.AccountIdentity
import org.viptv.app.connection.AccountPasskey
import org.viptv.app.connection.epochMillis
import org.viptv.app.connection.historyDayLabel
import org.viptv.app.connection.passkeyUnsupportedMessage
import org.viptv.app.connection.validPasskeyName
import org.viptv.app.theme.Palette

@Composable
internal fun PasskeysPage(model: PasskeySettingsModel, identity: AccountIdentity?, actions: AccountSecurityActions?,
    confirmations: AccountConfirmations, compact: Boolean = false) {
    LaunchedEffect(model) { model.load() }
    PasskeysContent(model, compact)
    if (actions != null) AccountConfirmationDialogs(confirmations, identity?.security?.totpEnabled == true, model.passkeyOnly,
        model.security?.passkeys?.size ?: 0, actions)
}

@Composable
internal fun PasskeysContent(model: PasskeySettingsModel, compact: Boolean, nowMillis: Long = epochMillis()) {
    SecureWindow()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(settingsPanePadding(compact)).pageBottomClearance(),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (!compact) SettingsPaneTitle("Passkeys")
        Text(PasskeyCopy.lead, fontSize = 14.sp, lineHeight = 20.sp, color = Palette.secondary)
        val security = model.security
        when {
            model.unsupported -> Text(passkeyUnsupportedMessage, color = Palette.secondary)
            security == null && model.loadFailed -> {
                Text(PasskeyCopy.loadFailed, color = Palette.danger)
                TextButton(model::load, enabled = !model.loading) { Text("Retry") }
            }
            security == null -> repeat(2) {
                Box(Modifier.fillMaxWidth().height(68.dp).clip(RoundedCornerShape(14.dp)).background(Palette.text.copy(alpha = .05f)))
            }
            else -> {
                if (security.passkeys.isEmpty()) Text(PasskeyCopy.empty, color = Palette.secondary)
                else Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Palette.text.copy(alpha = .05f))) {
                    security.passkeys.forEachIndexed { index, passkey ->
                        PasskeyRow(passkey, model, compact, nowMillis)
                        if (index != security.passkeys.lastIndex) HorizontalDivider(color = Palette.text.copy(alpha = .08f))
                    }
                }
                model.error?.let { Text(it, color = Palette.danger, fontSize = 14.sp) }
                when {
                    !model.canCreate -> Text(PasskeyCopy.addElsewhere, color = Palette.secondary, fontSize = 14.sp)
                    else -> {
                        val adding = model.pending == "add"
                        Button(model::add, Modifier.widthIn(min = 200.dp).height(40.dp), enabled = !model.atLimit && (model.pending == null || adding),
                            shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 18.dp)) {
                            Text(if (adding) "Adding…" else "Add a passkey", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                        if (model.atLimit) Text(PasskeyCopy.limit(security.maxPasskeys), color = Palette.secondary, fontSize = 13.sp)
                    }
                }
            }
        }
    }
    PasskeyDialogs(model)
}

internal fun passkeyNote(passkey: AccountPasskey, nowMillis: Long): String {
    val added = historyDayLabel(passkey.created_at * 1000L).let { if (it == "Today" || it == "Yesterday") it.lowercase() else it }
    val used = passkey.last_used_at?.let { "Last used ${passkeyUsedAge(it * 1000L, nowMillis)}" } ?: "Never used"
    return "Added $added · $used" + if (passkey.backed_up) " · Synced" else ""
}

internal fun passkeyUsedAge(atMillis: Long, nowMillis: Long): String {
    val minutes = (nowMillis - atMillis).coerceAtLeast(0) / 60_000
    return when {
        minutes < 1 -> "now"
        minutes < 60 -> "$minutes min ago"
        minutes < 24 * 60 -> "${minutes / 60}h ago"
        else -> historyDayLabel(atMillis).let { if (it == "Yesterday") "yesterday" else it }
    }
}

@Composable
private fun PasskeyRow(passkey: AccountPasskey, model: PasskeySettingsModel, compact: Boolean, nowMillis: Long) {
    val blocked = model.removeBlockedReason(passkey)
    val actions: @Composable () -> Unit = {
        val idle = model.pending == null
        AccountSignOutButton("Rename", !idle, compact) { model.openRename(passkey) }
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides if (compact) 44.dp else 0.dp) {
            TextButton({ model.openRemove(passkey) }, Modifier.height(if (compact) 40.dp else 32.dp), enabled = idle && blocked == null,
                contentPadding = PaddingValues(horizontal = 12.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = Palette.danger)) {
                Text(if (model.pending == "remove:${passkey.id}") "Removing…" else "Remove", fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(40.dp).background(Palette.text.copy(alpha = .08f), RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                Icon(Lucide.KeyRound, null, Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(passkey.name, fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(passkeyNote(passkey, nowMillis), fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, color = Palette.secondary)
                blocked?.let { Text(it, fontSize = 13.sp, lineHeight = 18.sp, color = Palette.tertiary) }
            }
            if (!compact) actions()
        }
        if (compact) Row(Modifier.padding(start = 54.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
    }
}

@Composable
internal fun PasskeyOnlyRow(model: PasskeySettingsModel) {
    val on = model.passkeyOnly
    val blocked = model.switchBlockedReason()
    val note = blocked ?: if (on) PasskeyCopy.onlyOnNote else PasskeyCopy.onlyOffNote
    val enabled = blocked == null && model.pending == null
    Row(Modifier.fillMaxWidth().pointerToggleable(on, enabled = enabled, role = Role.Switch, onValueChange = { model.requestSwitch() })
        .heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 10.dp)
        .semantics(mergeDescendants = true) { stateDescription = if (on) "On" else "Off" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Passkey-only sign-in", fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(note, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, color = Palette.secondary)
        }
        if (model.pending == "passkey-only") CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Switch(on, null, enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = Palette.accent, checkedThumbColor = Palette.background))
    }
}

@Composable
internal fun PasskeyDialogs(model: PasskeySettingsModel, makeRecoveryCode: (() -> Unit)? = null) {
    model.naming?.let { passkey ->
        PasskeyNameDialog("Name this passkey", passkey, model, confirm = "Save", dismiss = "Skip")
    }
    model.renaming?.let { passkey ->
        PasskeyNameDialog("Rename passkey", passkey, model, confirm = "Save", dismiss = "Cancel")
    }
    model.removing?.let { passkey ->
        val removing = model.pending == "remove:${passkey.id}"
        InputAlertDialog(onDismissRequest = model::closeRemove, containerColor = Palette.surface,
            title = { Text("Remove ${passkey.name}?") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(PasskeyCopy.removeBody)
                model.dialogError?.let { Text(it, color = Palette.danger) }
            } },
            dismissButton = { TextButton(model::closeRemove, enabled = !removing) { Text("Cancel") } },
            confirmButton = { TextButton({ model.remove(passkey) }, enabled = !removing,
                colors = ButtonDefaults.textButtonColors(contentColor = Palette.danger)) { Text(if (removing) "Removing…" else "Remove") } })
    }
    if (model.turningOn) {
        var saved by remember { mutableStateOf(false) }
        val busy = model.pending == "passkey-only"
        InputAlertDialog(onDismissRequest = model::closeSwitch, containerColor = Palette.surface,
            title = { Text("Turn on passkey-only sign-in?") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(PasskeyCopy.turnOnBody)
                CheckboxRow(saved, { saved = it }, Modifier.fillMaxWidth(), enabled = !busy,
                    boxModifier = Modifier.minimumInteractiveComponentSize()) {
                    Text("I have my recovery code saved")
                }
                if (makeRecoveryCode != null) TextButton({ if (model.leaveTurnOnForRecovery()) makeRecoveryCode() }, enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp)) {
                    Text(PasskeyCopy.makeNewRecoveryCode, color = Palette.accent, fontWeight = FontWeight.SemiBold)
                }
                model.dialogError?.let { Text(it, color = Palette.danger) }
            } },
            dismissButton = { TextButton(model::closeSwitch, enabled = !busy) { Text("Cancel") } },
            confirmButton = { TextButton(model::turnOnPasskeyOnly, enabled = saved && !busy) { Text(if (busy) "Turning on…" else "Turn on") } })
    }
    if (model.turningOff) {
        SecureWindow(dialog = true)
        var password by remember { mutableStateOf("") }
        var confirmation by remember { mutableStateOf("") }
        val busy = model.pending == "passkey-only"
        val tooLong = password.length > 256
        val mismatch = confirmation.isNotEmpty() && confirmation != password
        val valid = password.length in 12..256 && confirmation == password
        InputAlertDialog(onDismissRequest = model::closeSwitch, containerColor = Palette.surface,
            title = { Text("Turn password sign-in back on") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(PasskeyCopy.passwordBackBody)
                AppTextField(password, { password = it }, Modifier.fillMaxWidth(), enabled = !busy, label = "New password",
                    visualTransformation = PasswordVisualTransformation(), autocomplete = "new-password",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), isError = tooLong,
                    supportingText = { Text(if (tooLong) "Use at most 256 characters." else "At least 12 characters.") },
                    onEscape = model::closeSwitch)
                AppTextField(confirmation, { confirmation = it }, Modifier.fillMaxWidth(), enabled = !busy, label = "Confirm new password",
                    visualTransformation = PasswordVisualTransformation(), autocomplete = "new-password",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), isError = mismatch,
                    supportingText = if (mismatch) ({ Text("Passwords do not match.") }) else null,
                    onEscape = model::closeSwitch)
                model.dialogError?.let { Text(it, color = Palette.danger) }
            } },
            dismissButton = { TextButton(model::closeSwitch, enabled = !busy) { Text("Cancel") } },
            confirmButton = { TextButton({ model.turnOnPassword(password) }, enabled = valid && !busy) {
                Text(if (busy) "Turning on…" else "Turn on password sign-in") } })
    }
}

@Composable
private fun PasskeyNameDialog(title: String, passkey: AccountPasskey, model: PasskeySettingsModel, confirm: String, dismiss: String) {
    var name by remember(passkey.id) { mutableStateOf(passkey.name) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val busy = model.pending == "rename:${passkey.id}"
    val rule = validPasskeyName(name)
    InputAlertDialog(onDismissRequest = model::closeNaming, containerColor = Palette.surface,
        title = { Text(title) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AppTextField(name, { name = it }, Modifier.fillMaxWidth().focusRequester(focus), enabled = !busy, label = "Name",
                isError = rule != null && name.isNotEmpty(), supportingText = rule?.let { message -> { Text(message) } },
                onEscape = model::closeNaming)
            model.dialogError?.let { Text(it, color = Palette.danger) }
        } },
        dismissButton = { TextButton(model::closeNaming, enabled = !busy) { Text(dismiss) } },
        confirmButton = { TextButton({ model.rename(passkey, name) }, enabled = rule == null && !busy) { Text(if (busy) "Saving…" else confirm) } })
}
