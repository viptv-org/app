package org.viptv.app.features.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import io.github.alexzhirkevich.qrose.rememberQrCodePainter
import org.viptv.app.components.AppTextField
import org.viptv.app.components.AuthCodeField
import org.viptv.app.components.AuthCodeInput
import org.viptv.app.components.Button
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.TextButton
import org.viptv.app.components.autocompleteCurrentPassword
import org.viptv.app.components.frameDelay
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.components.pointerClickable
import org.viptv.app.theme.Palette

@Composable
internal fun TwoFactorGroup(state: TwoFactorState) {
    if (!state.available) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("TWO-FACTOR AUTHENTICATION", color = Palette.tertiary, fontSize = 12.sp, lineHeight = 17.sp,
            letterSpacing = 0.08.em, fontWeight = FontWeight.Bold)
        val enabled = state.enabled
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .pointerClickable(enabled = enabled != null && !state.busy, shape = RoundedCornerShape(12.dp), onClick = state::open)
            .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Lucide.ShieldCheck, null, Modifier.size(20.dp), tint = Palette.text)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Authenticator app", fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
                Text(if (enabled == true) "Codes from your authenticator app." else "Ask for a code from an app after your password.",
                    fontSize = 13.sp, lineHeight = 17.sp, color = Palette.secondary)
            }
            when {
                state.busy && state.dialog == null -> CircularProgressIndicator(Modifier.size(16.dp), color = Palette.secondary, strokeWidth = 2.dp)
                enabled != null -> SettingsRowValue(if (enabled) "On" else "Off")
                state.loadFailed -> TextButton(state::load) { Text("Retry") }
            }
            if (enabled != null) Icon(Lucide.ChevronRight, null, Modifier.size(17.dp), tint = Palette.tertiary)
        }
        state.notice?.let { Text(it, color = Palette.secondary, fontSize = 14.sp) }
        state.error?.let { Text(it, color = Palette.danger, fontSize = 14.sp) }
    }
    TwoFactorDialogs(state)
}

@Composable
internal fun TwoFactorSetupPage(state: TwoFactorState, view: TwoFactorSetupView, compact: Boolean) {
    SecureWindow()
    val input = remember { AuthCodeInput() }
    var showKey by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current
    LaunchedEffect(view.attempt) { if (view.attempt > 0) input.clear() }
    LaunchedEffect(copied) { if (copied) { frameDelay(2000); copied = false } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(settingsPanePadding(compact)).pageBottomClearance(),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (!compact) SettingsPaneTitle("Set up an authenticator app")
        else Text("Set up an authenticator app", fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
        Text("1  Add VIPTV to your app", fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
        Text("Scan this code with an authenticator app such as Google Authenticator, Microsoft Authenticator, 1Password or Aegis.",
            color = Palette.secondary, fontSize = 14.sp, lineHeight = 20.sp)
        if (compact) Button({ runCatching { uriHandler.openUri(view.setup.uri) } }, Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Palette.background)) {
            Text("Open in authenticator app", fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
        val qrSize = if (compact) 200.dp else 180.dp
        Box(Modifier.size(qrSize).background(Color.White, RoundedCornerShape(12.dp)).padding(12.dp), contentAlignment = Alignment.Center) {
            Image(rememberQrCodePainter(view.setup.uri), "QR code for your authenticator app", Modifier.fillMaxSize())
        }
        TextButton({ showKey = !showKey }) { Text("Can't scan it? Enter this key", color = Palette.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
        if (showKey) {
            val grouped = view.setup.secret.chunked(4).joinToString(" ")
            SelectionContainer {
                Text(grouped, Modifier.fillMaxWidth().background(Palette.surface, RoundedCornerShape(12.dp)).padding(16.dp)
                    .semantics { contentDescription = view.setup.secret.toList().joinToString(" ") },
                    color = Palette.text, fontFamily = FontFamily.Monospace, fontSize = 16.sp, lineHeight = 24.sp)
            }
            TextButton({ clipboard.setText(AnnotatedString(view.setup.secret)); copied = true }) {
                Text(if (copied) "Copied" else "Copy key", color = Palette.text, fontSize = 14.sp)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text("2  Enter the code it shows", fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
        Text("Authentication code", color = Palette.secondary, fontSize = 13.sp)
        AuthCodeField(input, view.busy || view.expired, state::verify, Modifier.widthIn(max = 360.dp),
            height = if (compact) 54.dp else 48.dp, invalid = view.error != null, autofocus = false, onEscape = state::cancelSetup)
        view.error?.let { Text(it, color = Palette.danger, fontSize = 14.sp, lineHeight = 20.sp) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (view.expired) Button(state::startSetup, enabled = !state.busy) { Text(if (state.busy) "Starting…" else "Start again") }
            else Button({ input.submit(view.busy, state::verify) }, enabled = !view.busy && input.complete) {
                Text(if (view.busy) "Checking…" else "Turn on")
            }
            TextButton(state::cancelSetup, enabled = !view.busy) { Text("Cancel") }
        }
    }
    TwoFactorDialogs(state)
}

@Composable
private fun TwoFactorDialogs(state: TwoFactorState) {
    when (state.dialog) {
        TwoFactorDialog.TurnOff -> AlertDialog(onDismissRequest = state::dismissDialog, containerColor = Palette.surface,
            title = { Text("Turn off two-factor authentication?") },
            text = { Text("Signing in with your password will no longer ask for a code.") },
            confirmButton = { TextButton(state::turnOff, enabled = !state.busy) { Text("Turn off", color = Palette.danger) } },
            dismissButton = { TextButton(state::dismissDialog) { Text("Cancel") } })
        TwoFactorDialog.StepUp -> StepUpDialog(state)
        TwoFactorDialog.ParentPin -> ParentPinDialog("unlock", configured = true, busy = state.busy, failure = state.parentError,
            dismiss = state::dismissDialog, submit = { pin, _ -> state.unlockParent(pin) })
        null -> Unit
    }
}

@Composable
private fun StepUpDialog(state: TwoFactorState) {
    SecureWindow(dialog = true)
    var password by remember { mutableStateOf("") }
    val code = remember { AuthCodeInput() }
    LaunchedEffect(state.stepUpAttempt) {
        if (state.stepUpAttempt == 0) return@LaunchedEffect
        if (state.stepUpError == passwordIncorrectMessage) password = "" else code.clear()
    }
    val needsCode = state.stepUpNeedsCode
    val valid = password.isNotEmpty() && (!needsCode || code.complete)
    val submit = { if (valid && !state.busy) state.stepUp(password, if (needsCode) code.value else null) }
    AlertDialog(onDismissRequest = state::dismissDialog, containerColor = Palette.surface,
        title = { Text("Confirm it's you") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Enter your password to continue.", color = Palette.secondary)
                AppTextField(password, { password = it }, Modifier.fillMaxWidth(), enabled = !state.busy, label = "Password",
                    visualTransformation = PasswordVisualTransformation(), autocomplete = autocompleteCurrentPassword,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), onEscape = state::dismissDialog)
                if (needsCode) {
                    Text("Authentication code", color = Palette.secondary, fontSize = 13.sp)
                    AuthCodeField(code, state.busy, { submit() }, autofocus = password.isNotEmpty(), onEscape = state::dismissDialog)
                }
                state.stepUpError?.let { Text(it, color = Palette.danger, fontSize = 14.sp) }
            }
        },
        confirmButton = { TextButton(submit, enabled = valid && !state.busy) { Text(if (state.busy) "Checking…" else "Continue") } },
        dismissButton = { TextButton(state::dismissDialog, enabled = !state.busy) { Text("Cancel") } })
}
