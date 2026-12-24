package org.viptv.app.features.entry

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import org.viptv.app.connection.passkeyOnlyCode
import org.viptv.app.components.Brand
import org.viptv.app.components.CredentialFields
import org.viptv.app.components.CredentialForm
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.TextButton
import org.viptv.app.theme.Palette

@Composable
fun ConnectScreen(browser: Boolean, origin: String, busy: Boolean, error: String?, local: (() -> Unit)?, connect: (String, String, String) -> Unit, desktop: Boolean = false, phone: Boolean = false,
    television: Boolean = false, backChanged: ((() -> Unit)?) -> Unit = {},
    pairing: org.viptv.app.connection.DevicePairingDisplay? = null, startPairing: ((String) -> Unit)? = null,
    cancelPairing: () -> Unit = {},
    register: ((String, String, String) -> Unit)? = null, recover: ((String, String, String) -> Unit)? = null, retry: (() -> Unit)? = null,
    errorCode: String? = null, passkeys: PasskeySignInActions? = null,
    registerNative: ((String, String, String, String) -> Unit)? = null, registrationEnabled: Boolean = true,
    code: SignInCodeChallenge? = null, nativePasskey: NativePasskeySignIn? = null, kept: ServerReturn? = null, canCreateAccount: Boolean = true) {
    SecureWindow()
    val webPasskeys = passkeys.takeIf { browser && !television && !phone && !desktop }
    val shownError = signInErrorFor(error, errorCode, television, webPasskeys != null || nativePasskey != null)
    if (television) {
        TvSignIn(origin, busy, shownError, local, connect, backChanged, remotePairing = pairing, startPairing = startPairing,
            cancelPairing = cancelPairing, retry = retry, registerNative = registerNative, registrationEnabled = registrationEnabled,
            errorCode = errorCode, code = code, kept = kept, canCreateAccount = canCreateAccount)
        return
    }
    if (phone) {
        MobileSignIn(origin, busy, shownError, local, connect, pairing, startPairing, cancelPairing, backChanged, retry,
            registerNative = registerNative, errorCode = errorCode, code = code, passkey = nativePasskey, kept = kept, canCreateAccount = canCreateAccount)
        return
    }
    if (desktop || !browser && !phone) {
        DesktopSignIn(origin, busy, shownError, local, connect, pairing, startPairing, cancelPairing, backChanged, retry,
            registerNative = registerNative, errorCode = errorCode, code = code, passkey = nativePasskey, kept = kept, canCreateAccount = canCreateAccount)
        return
    }
    var accountMode by remember { mutableStateOf<String?>(null) }
    var recoveryUsername by remember { mutableStateOf("") }
    val formOpen = browser && accountMode != null && register != null && recover != null
    val codeOpen = code != null && !formOpen
    DisposableEffect(formOpen, codeOpen) {
        backChanged(when {
            formOpen -> ({ accountMode = null })
            codeOpen -> code?.cancel
            else -> null
        })
        onDispose { backChanged(null) }
    }
    if (formOpen) {
        BrowserAccountForm(accountMode == "recover", busy, error, { accountMode = null }, register, recover, recoveryUsername)
        return
    }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passkeyWaiting by remember { mutableStateOf(false) }
    val passkeyFocus = remember { FocusRequester() }
    LaunchedEffect(busy) { if (!busy) passkeyWaiting = false }
    if (webPasskeys != null) DisposableEffect(busy) {
        if (!busy) webPasskeys.offerAutofill()
        onDispose { webPasskeys.stopAutofill() }
    }
    LaunchedEffect(errorCode) { if (errorCode == passkeyOnlyCode && webPasskeys != null) runCatching { passkeyFocus.requestFocus() } }
    val valid = username.isNotBlank() && password.isNotEmpty()
    val signIn = { if (!busy && valid) { connect(origin, username, password); password = "" } }
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 420.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Brand()
            Spacer(Modifier.height(14.dp))
            if (code != null) {
                SignInCodeStep(SignInCodeChallenge(code.username, code.busy, code.error, code.attempt, code.verify, code.cancel,
                    recover = if (browser && register != null && recover != null) ({ name ->
                        recoveryUsername = name; code.cancel(); accountMode = "recover" }) else null), SignInCodeMetrics.Desktop)
                return@Column
            }
            Text("Welcome back", style = MaterialTheme.typography.headlineLarge)
            Text("Sign in to your VIPTV server.", color = Palette.secondary)
            CredentialForm(
                fields = CredentialFields.signIn(username, password, passkeyAutofill = webPasskeys != null),
                submitLabel = if (busy && !passkeyWaiting) "Signing in…" else "Sign in",
                valid = valid,
                busy = busy,
                error = shownError,
                onChange = { index, value -> if (index == 0) username = value else password = value },
                onSubmit = signIn,
                modifier = Modifier.fillMaxWidth(),
                showProgress = false,
                storePasswordOnSuccess = true,
            )
            if (webPasskeys != null) PasskeySignInSection(passkeyWaiting, !busy, passkeyFocus) {
                passkeyWaiting = true
                webPasskeys.signIn()
            }
            if (retry != null) TextButton(onClick = retry, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Try again") }
            if (browser && register != null && recover != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (registrationEnabled) TextButton({ accountMode = "register" }, enabled = !busy) { Text("Create account") } else Spacer(Modifier)
                TextButton({ accountMode = "recover" }, enabled = !busy) { Text("Use recovery code") }
            }
            if (local != null) TextButton(onClick = local, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Use this device without an account") }
        }
    }
}
