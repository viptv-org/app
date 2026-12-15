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
import org.viptv.app.components.Checkbox
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.Switch
import org.viptv.app.components.TextButton
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.connection.AccountPasskey
import org.viptv.app.connection.LocalPasskeyAuthenticator
import org.viptv.app.connection.PasskeyAccount
import org.viptv.app.connection.epochMillis
import org.viptv.app.connection.historyDayLabel
import org.viptv.app.connection.validPasskeyName
import org.viptv.app.theme.Palette

@Composable
internal fun PasskeysScreen(api: PasskeyAccount, compact: Boolean = false) {
    val authenticator = LocalPasskeyAuthenticator.current
    val scope = rememberCoroutineScope()
    val model = remember(api, authenticator) { PasskeySettingsModel(api, authenticator, scope) }
    LaunchedEffect(model) { model.load() }
    PasskeysContent(model, compact)
}

@Composable
internal fun PasskeysContent(model: PasskeySettingsModel, compact: Boolean, nowMillis: Long = epochMillis()) {
    SecureWindow()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(settingsPanePadding(compact)).pageBottomClearance(),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (!compact) SettingsPaneTitle("Passkeys")
        Text(PasskeyCopy.lead, fontSize = 14.sp, lineHeight = 20.sp, color = Palette.secondary)
        model.notice?.let { Text(it, color = Palette.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
        val security = model.security
        when {
            model.unsupported -> Text("This server doesn't support passkeys yet.", color = Palette.secondary)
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
                Spacer(Modifier.height(8.dp))
                PasskeyOnlyRow(model)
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
private fun PasskeyOnlyRow(model: PasskeySettingsModel) {
    val on = model.passkeyOnly
    val blocked = model.switchBlockedReason()
    val note = blocked ?: if (on) PasskeyCopy.onlyOnNote else PasskeyCopy.onlyOffNote
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Palette.text.copy(alpha = .05f))
        .padding(horizontal = 16.dp, vertical = 14.dp).semantics(mergeDescendants = true) { stateDescription = if (on) "On" else "Off" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Passkey-only sign-in", fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(note, fontSize = 13.sp, lineHeight = 18.sp, color = Palette.secondary)
        }
        if (model.pending == "passkey-only") CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Switch(on, { model.requestSwitch() }, enabled = blocked == null && model.pending == null,
            colors = SwitchDefaults.colors(checkedTrackColor = Palette.accent, checkedThumbColor = Palette.background))
    }
}

@Composable
private fun PasskeyDialogs(model: PasskeySettingsModel) {
    model.naming?.let { passkey ->
        PasskeyNameDialog("Name this passkey", passkey, model, confirm = "Save", dismiss = "Skip")
    }
    model.renaming?.let { passkey ->
        PasskeyNameDialog("Rename passkey", passkey, model, confirm = "Save", dismiss = "Cancel")
    }
    model.removing?.let { passkey ->
        val removing = model.pending == "remove:${passkey.id}"
        AlertDialog(onDismissRequest = model::closeRemove, containerColor = Palette.surface,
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
        AlertDialog(onDismissRequest = model::closeSwitch, containerColor = Palette.surface,
            title = { Text("Turn on passkey-only sign-in?") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(PasskeyCopy.turnOnBody)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(saved, { saved = it }, enabled = !busy)
                    Text("I have my recovery code saved")
                }
                model.dialogError?.let { Text(it, color = Palette.danger) }
            } },
            dismissButton = { TextButton(model::closeSwitch, enabled = !busy) { Text("Cancel") } },
            confirmButton = { TextButton(model::turnOnPasskeyOnly, enabled = saved && !busy) { Text(if (busy) "Turning on…" else "Turn on") } })
    }
    if (model.turningOff) {
        var password by remember { mutableStateOf("") }
        var confirmation by remember { mutableStateOf("") }
        val busy = model.pending == "passkey-only"
        val tooLong = password.length > 256
        val mismatch = confirmation.isNotEmpty() && confirmation != password
        val valid = password.length in 12..256 && confirmation == password
        AlertDialog(onDismissRequest = model::closeSwitch, containerColor = Palette.surface,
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
    model.stepUp?.let { request -> StepUpDialog(model, request) }
}

@Composable
private fun PasskeyNameDialog(title: String, passkey: AccountPasskey, model: PasskeySettingsModel, confirm: String, dismiss: String) {
    var name by remember(passkey.id) { mutableStateOf(passkey.name) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val busy = model.pending == "rename:${passkey.id}"
    val rule = validPasskeyName(name)
    AlertDialog(onDismissRequest = model::closeNaming, containerColor = Palette.surface,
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

@Composable
private fun StepUpDialog(model: PasskeySettingsModel, request: StepUpRequest) {
    var password by remember { mutableStateOf("") }
    LaunchedEffect(model.stepUpError) { if (model.stepUpError == PasskeyCopy.wrongPassword) password = "" }
    val passkeyOnly = request.passkeyOnly
    val usePasskey = model.canCreate && (model.security?.passkeys?.isNotEmpty() == true)
    val pending = model.stepUpPending
    AlertDialog(onDismissRequest = model::cancelStepUp, containerColor = Palette.surface,
        title = { Text("Confirm it's you") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (passkeyOnly) PasskeyCopy.stepUpPasskeyBody else PasskeyCopy.stepUpPasswordBody)
            if (!passkeyOnly) AppTextField(password, { password = it }, Modifier.fillMaxWidth(), enabled = pending == null, label = "Password",
                visualTransformation = PasswordVisualTransformation(), autocomplete = "current-password",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), isError = model.stepUpError == PasskeyCopy.wrongPassword,
                onEscape = model::cancelStepUp)
            model.stepUpError?.let { Text(it, color = Palette.danger) }
            if (!passkeyOnly && usePasskey) TextButton(model::confirmWithPasskey, enabled = pending == null) {
                Text(if (pending == "passkey") passkeyWaitingText else "Use a passkey instead")
            }
        } },
        dismissButton = { TextButton(model::cancelStepUp, enabled = pending == null) { Text("Cancel") } },
        confirmButton = {
            if (passkeyOnly) TextButton(model::confirmWithPasskey, enabled = pending == null && usePasskey) {
                Text(if (pending == "passkey") passkeyWaitingText else "Use a passkey")
            } else TextButton({ model.confirmWithPassword(password) }, enabled = pending == null && password.isNotEmpty()) {
                Text(if (pending == "password") "Checking…" else "Continue")
            }
        })
}

private const val passkeyWaitingText = "Waiting for passkey…"
