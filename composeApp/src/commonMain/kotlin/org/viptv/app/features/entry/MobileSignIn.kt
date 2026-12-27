package org.viptv.app.features.entry

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.theme.Palette
import org.viptv.app.components.TextButton
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.BackControl
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.connection.openAccountAuthorization

@Composable
internal fun MobileSignIn(origin: String, busy: Boolean, error: String?, local: (() -> Unit)?,
    connect: (String, String, String) -> Unit, pairing: org.viptv.app.connection.DevicePairingDisplay? = null,
    startPairing: ((String) -> Unit)? = null, cancelPairing: () -> Unit = {}, backChanged: ((() -> Unit)?) -> Unit = {},
    retry: (() -> Unit)? = null, openRegister: (String) -> Unit = { address -> if (address.isNotBlank()) runCatching { openAccountAuthorization(address) } },
    registerNative: ((String, String, String, String) -> Unit)? = null,
    code: SignInCodeChallenge? = null,
    errorCode: String? = null,
    passkey: NativePasskeySignIn? = null,
    kept: ServerReturn? = null, canCreateAccount: Boolean = true,
) {
    val shownError = signInErrorFor(error, errorCode, television = false, passkeys = passkey != null)
    val passkeyOnly = isPasskeyOnlyRefusal(shownError, errorCode, television = false)
    val keyboardFocus = LocalSignInKeyboardFocus.current
    val serverError = serverSignInError(shownError, errorCode)
    var step by remember { mutableStateOf(if (keyboardFocus) SignInStep.Password else SignInStep.Choice) }
    var server by remember(origin) { mutableStateOf(origin) }
    var username by remember { mutableStateOf("") }
    SideEffect { code?.let { username = it.username } }
    var serverFor by remember { mutableStateOf<SignInMethod?>(null) }
    val passkeyFromChoice = { if (server.isBlank()) serverFor = SignInMethod.Passkey else passkey?.signIn?.invoke(server) }
    val back = { if (code != null) code.cancel() else step = SignInStep.Choice }
    DisposableEffect(step, code != null, kept) {
        backChanged(if (step == SignInStep.Choice && code == null) kept?.back else back)
        onDispose { backChanged(null) }
    }
    org.viptv.app.components.TvFocusScroll(horizontal = false) { Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).pageBottomClearance().padding(horizontal = 16.dp)) {
        if (step == SignInStep.Choice) Spacer(Modifier.height(24.dp))
        else SignInBackBar(back)
        when (step) {
            SignInStep.Choice -> {
                Spacer(Modifier.height(12.dp))
                Text(if (kept != null) ANOTHER_SERVER_HEADING else "Sign in to VIPTV", color = Palette.text, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(14.dp))
                Text(kept?.message ?: "Pick whichever is easiest. They all reach the same account.", color = Palette.secondary, fontSize = 15.sp, lineHeight = 22.sp)
                shownError?.let {
                    Spacer(Modifier.height(12.dp))
                    Text(it, color = Palette.danger, fontSize = 15.sp, lineHeight = 20.sp)
                }
                if (retry != null) {
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = retry, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Try again") }
                }
                Spacer(Modifier.height(18.dp))
                MobileSignInChoice(SignInMethod.Browser, "Continue in browser", "Approve this sign-in through your server") { step = SignInStep.Browser }
                if (passkey != null) MobileSignInChoice(SignInMethod.Passkey, passkey.label, waiting = passkey.waiting) { passkeyFromChoice() }
                MobileSignInChoice(SignInMethod.Password, "Use a password") { step = SignInStep.Password }
                MobileSignInChoice(SignInMethod.Device, "Use another device", "Scan a code and approve this sign-in") { step = SignInStep.Device }
                if (canCreateAccount) MobileSignInChoice(SignInMethod.Account, "Create account", OPEN_WEB_SIGN_IN.takeIf { registerNative == null }) {
                    if (server.isBlank()) serverFor = SignInMethod.Account
                    else if (registerNative != null) step = SignInStep.Account
                    else runCatching { openRegister(server) }
                }
                if (local != null) MobileSignInChoice(SignInMethod.Local, "Use without an account", "Everything stays on this device", activate = local)
                if (kept != null) MobileSignInChoice(SignInMethod.Return, kept.label, activate = kept.back)
                EntryUpdate(Modifier.padding(top = 8.dp))
            }
            SignInStep.Password -> if (code != null) {
                Spacer(Modifier.height(16.dp))
                SignInCodeStep(code.withRecovery { runCatching { openRegister(server) } }, SignInCodeMetrics.Phone)
            } else MobilePasswordPanel(server, busy, serverError, connect, serverChanged = { server = it }, initialUsername = username,
                allSignInOptions = back.takeIf { passkeyOnly && passkey == null }, passkey = passkey, passkeyOnly = passkeyOnly,
                autoFocus = keyboardFocus)
            SignInStep.Account -> {
                Spacer(Modifier.height(12.dp))
                Text(CREATE_ACCOUNT_HEADING, color = Palette.text, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(16.dp))
                AccountForm(false, busy, serverSignInError(error, errorCode), register = { u, n, p -> registerNative?.invoke(server, u, n, p) })
                Spacer(Modifier.height(8.dp))
                TextButton(back, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Back to sign in") }
            }
            SignInStep.Browser, SignInStep.Device -> if (startPairing != null)
                NativeDevicePairing(server, pairing, busy, serverError.takeUnless { passkeyOnly }, true, step == SignInStep.Browser,
                    { server = it }, startPairing, cancelPairing, back)
                else MobileSignInUnavailable(step, { step = SignInStep.Password })
        }
        Spacer(Modifier.height(24.dp))
    } }
    serverFor?.let { method -> ServerAddressDialog(server,
        onConfirm = {
            server = it
            serverFor = null
            when {
                method == SignInMethod.Passkey -> passkey?.signIn?.invoke(it)
                registerNative != null -> step = SignInStep.Account
                else -> runCatching { openRegister(it) }
            }
        },
        onDismiss = { serverFor = null }) }
}

@Composable
internal fun SignInBackBar(back: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(56.dp), contentAlignment = Alignment.CenterStart) {
        BackControl(back)
    }
}

@Composable
private fun MobileSignInChoice(method: SignInMethod, title: String, subtitle: String? = null, waiting: Boolean = false, activate: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp).heightIn(min = 58.dp)
        .clip(RoundedCornerShape(12.dp)).background(Color(0xFF191919)).pointerClickable(enabled = !waiting, onClick = activate, shape = RoundedCornerShape(12.dp))
        .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        SignInMethodIcon(method, Modifier.size(20.dp), waiting)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Palette.text, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold)
            subtitle?.let { Text(it, color = Palette.secondary, fontSize = 13.sp, lineHeight = 18.sp) }
        }
        Spacer(Modifier.width(12.dp))
        Icon(Lucide.ChevronRight, null, Modifier.size(16.dp), tint = Palette.secondary)
    }
}
