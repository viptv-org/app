package org.viptv.app.features.settings

import org.viptv.app.components.DangerConfirmButton
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import io.github.alexzhirkevich.qrose.rememberQrCodePainter
import org.viptv.app.components.AuthCodeField
import org.viptv.app.components.AuthCodeInput
import org.viptv.app.components.Button
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.TextButton
import org.viptv.app.components.frameDelay
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.theme.Palette

internal fun twoFactorNote(enabled: Boolean?): String =
    if (enabled == true) "Codes from your authenticator app." else "Ask for a code from an app after your password."

@Composable
internal fun TwoFactorSetupPage(state: TwoFactorState, view: TwoFactorSetupView, compact: Boolean) {
    SecureWindow(readable = true)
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
}

@Composable
internal fun TwoFactorTurnOffDialog(state: TwoFactorState) {
    if (!state.confirmingOff) return
    InputAlertDialog(onDismissRequest = state::keepOn, containerColor = Palette.surface, modifier = Modifier.widthIn(max = 460.dp),
        title = { Text("Turn off two-factor authentication?") },
        text = { Text("Signing in with your password will no longer ask for a code.") },
        confirmButton = { DangerConfirmButton("Turn off", onClick = state::turnOff, enabled = !state.busy) },
        dismissButton = { TextButton(state::keepOn) { Text("Cancel") } })
}
