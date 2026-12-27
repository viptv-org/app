package org.viptv.app.features.entry

import com.composables.icons.lucide.*

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.Font
import org.viptv.app.resources.Res
import org.viptv.app.resources.bricolage
import org.viptv.app.theme.Palette
import org.viptv.app.components.BrandMark
import org.viptv.app.components.insetFocusOutline
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.TextButton
import org.viptv.app.connection.openAccountAuthorization

internal const val OPEN_WEB_SIGN_IN = "Open your server’s web sign-in page"
internal const val CREATE_ACCOUNT_HEADING = "Create your account"

internal enum class SignInStep { Choice, Password, Browser, Device, Account }

@Composable
internal fun DesktopSignIn(
    origin: String,
    busy: Boolean,
    error: String?,
    local: (() -> Unit)?,
    connect: (String, String, String) -> Unit,
    pairing: org.viptv.app.connection.DevicePairingDisplay? = null,
    startPairing: ((String) -> Unit)? = null,
    cancelPairing: () -> Unit = {},
    backChanged: ((() -> Unit)?) -> Unit = {},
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
    Box(Modifier.fillMaxSize()) {
        DesktopSignInBackdrop()
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val minContentHeight = (maxHeight - 48.dp).coerceAtLeast(0.dp)
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.fillMaxWidth().heightIn(min = minContentHeight), contentAlignment = Alignment.Center) {
                    when (step) {
                        SignInStep.Choice -> SignInPanel(480.dp) {
                            SignInBrand()
                            Spacer(Modifier.height(16.dp))
                            Text(if (kept != null) ANOTHER_SERVER_HEADING else "Sign in to VIPTV", color = Palette.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(9.dp))
                            Text(kept?.message ?: "Pick whichever is easiest. They all reach the same account.", color = Palette.secondary, fontSize = 14.sp)
                            shownError?.let {
                                Spacer(Modifier.height(12.dp))
                                Text(it, color = Palette.danger, fontSize = 14.sp, lineHeight = 20.sp)
                            }
                            if (retry != null) TextButton(retry, modifier = Modifier.fillMaxWidth(), enabled = !busy) { Text("Try again") }
                            Spacer(Modifier.height(16.dp))
                            SignInChoice(SignInMethod.Browser, "Continue in browser", "Approve this sign-in through your server") { step = SignInStep.Browser }
                            if (passkey != null) SignInChoice(SignInMethod.Passkey, passkey.label, waiting = passkey.waiting) { passkeyFromChoice() }
                            SignInChoice(SignInMethod.Password, "Use a password") { step = SignInStep.Password }
                            SignInChoice(SignInMethod.Device, "Use another device", "Scan a code and approve this sign-in") { step = SignInStep.Device }
                            if (canCreateAccount) SignInChoice(SignInMethod.Account, "Create account", OPEN_WEB_SIGN_IN.takeIf { registerNative == null }) {
                                if (server.isBlank()) serverFor = SignInMethod.Account
                                else if (registerNative != null) step = SignInStep.Account
                                else runCatching { openRegister(server) }
                            }
                            if (local != null) SignInChoice(SignInMethod.Local, "Use without an account", "Everything stays on this device", last = kept == null, activate = local)
                            if (kept != null) SignInChoice(SignInMethod.Return, kept.label, last = true, activate = kept.back)
                            EntryUpdate(Modifier.padding(top = 12.dp))
                        }
                        SignInStep.Password -> if (code != null) SignInPanel(440.dp, verticalPadding = 24.dp) {
                            SignInCodeStep(code.withRecovery { runCatching { openRegister(server) } }, SignInCodeMetrics.Desktop)
                        } else DesktopPasswordPanel(server, busy, serverError, back,
                            connect, serverChanged = { server = it }, initialUsername = username, allSignInOptions = back.takeIf { passkeyOnly && passkey == null }, passkey = passkey, passkeyOnly = passkeyOnly,
                            autoFocus = keyboardFocus)
                        SignInStep.Browser, SignInStep.Device -> if (startPairing != null)
                            NativeDevicePairing(server, pairing, busy, serverError.takeUnless { passkeyOnly }, false, step == SignInStep.Browser,
                                { server = it }, startPairing, cancelPairing, back)
                            else SignInPanel(480.dp) {
                                Text("Device sign-in requires a server connection.", color = Palette.secondary)
                                TextButton(back) { Text("All sign-in options") }
                            }
                        SignInStep.Account -> SignInPanel(480.dp) {
                            SignInBrand()
                            Spacer(Modifier.height(16.dp))
                            Text(CREATE_ACCOUNT_HEADING, color = Palette.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(12.dp))
                            AccountForm(false, busy, serverSignInError(error, errorCode), register = { u, n, p -> registerNative?.invoke(server, u, n, p) })
                            Spacer(Modifier.height(8.dp))
                            TextButton(back, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Back to sign in") }
                        }
                    }
                }
            }
        }
    }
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
internal fun SignInPanel(width: Dp, verticalPadding: Dp = 32.dp, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.widthIn(max = width).fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        color = Color(0xFF151518), border = BorderStroke(1.dp, Color(0xFF2A2A2E))) {
        Column(Modifier.padding(horizontal = 32.dp, vertical = verticalPadding), content = content)
    }
}

@Composable
private fun SignInBrand() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        BrandMark(28.dp)
        Text("VIPTV", color = Palette.text, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold,
            fontFamily = FontFamily(Font(Res.font.bricolage, FontWeight.ExtraBold)))
    }
}

@Composable
private fun SignInChoice(icon: SignInMethod, title: String, subtitle: String? = null, last: Boolean = false, waiting: Boolean = false, activate: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(bottom = if (last) 0.dp else 8.dp).heightIn(min = 52.dp)
        .onFocusChanged { focused = it.isFocused }
        .insetFocusOutline(focused, 12.dp, width = 2.dp)
        .clip(RoundedCornerShape(12.dp)).background(Color(0xFF222224)).pointerClickable(enabled = !waiting, onClick = activate, shape = RoundedCornerShape(12.dp))
        .padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        SignInMethodIcon(icon, Modifier.width(30.dp).height(18.dp), waiting)
        Column(Modifier.weight(1f)) {
            Text(title, color = Palette.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, lineHeight = 18.sp)
            subtitle?.let { Text(it, color = Palette.secondary, fontSize = 12.sp, lineHeight = 16.sp) }
        }
        androidx.compose.material3.Icon(Lucide.ChevronRight, null, Modifier.size(17.dp), tint = Palette.secondary)
    }
}
