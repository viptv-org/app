package org.viptv.app.features.entry

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal enum class TvSignInStep { Welcome, Choice, Phone, Browser, Password, CreateChoice, CreatePhone, CreateRemote }

@Composable
internal fun TvSignIn(origin: String, busy: Boolean, error: String?, local: (() -> Unit)?, connect: (String, String, String) -> Unit,
    backChanged: ((() -> Unit)?) -> Unit, initialStep: TvSignInStep = TvSignInStep.Welcome, pairing: TvPairingSession? = null,
    remotePairing: org.viptv.app.connection.DevicePairingDisplay? = null, startPairing: ((String) -> Unit)? = null,
    cancelPairing: () -> Unit = {}, retry: (() -> Unit)? = null,
    registerNative: ((String, String, String, String) -> Unit)? = null, registrationEnabled: Boolean = true,
    errorCode: String? = null, code: SignInCodeChallenge? = null, kept: ServerReturn? = null, canCreateAccount: Boolean = true) {
    val shownError = signInErrorFor(error, errorCode, television = true, passkeys = false)
    val passkeyOnly = isPasskeyOnlyRefusal(shownError, errorCode, television = true)
    val serverError = serverSignInError(shownError, errorCode)
    var step by remember { mutableStateOf(if (kept != null) TvSignInStep.Choice else initialStep) }
    var server by remember(origin) { mutableStateOf(origin) }
    var username by remember { mutableStateOf("") }
    SideEffect { code?.let { username = it.username } }
    val back = {
        if (code != null) code.cancel()
        else if (step == TvSignInStep.Choice && kept != null) kept.back()
        else step = when (step) {
            TvSignInStep.Choice -> TvSignInStep.Welcome
            TvSignInStep.CreatePhone, TvSignInStep.CreateRemote -> TvSignInStep.CreateChoice
            else -> TvSignInStep.Choice
        }
    }
    DisposableEffect(step, code != null, kept) {
        backChanged(if (step == TvSignInStep.Welcome) null else back)
        onDispose { backChanged(null) }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = maxWidth / 1920.dp
        when (step) {
            TvSignInStep.Welcome -> TvWelcome(scale, { step = TvSignInStep.Choice }, local, shownError, retry)
            TvSignInStep.Choice -> TvSignInChoice(scale, local, canCreateAccount = registrationEnabled && canCreateAccount, kept = kept, error = shownError) { step = it }
            TvSignInStep.Password -> if (code != null) TvSignInCodePanel(code, scale)
                else TvPasswordPanel(server, busy, serverError, scale, connect, serverChanged = { server = it }, initialUsername = username,
                    usePhone = { step = TvSignInStep.Phone }.takeIf { passkeyOnly })
            TvSignInStep.Phone, TvSignInStep.Browser -> if (startPairing == null) TvPairingSignIn(scale, pairing)
                else TvRemotePairing(server, remotePairing, busy, serverError.takeUnless { passkeyOnly }, scale, { server = it }, startPairing, cancelPairing, back)
            TvSignInStep.CreateChoice -> TvCreateAccountChoice(scale,
                usePhone = { step = TvSignInStep.CreatePhone },
                useRemote = { step = TvSignInStep.CreateRemote })
            TvSignInStep.CreatePhone -> TvCreateAccountPhone(server, remotePairing, busy, serverSignInError(error, errorCode), scale,
                serverChanged = { server = it }, start = startPairing, cancel = cancelPairing, back = back,
                useRemote = { step = TvSignInStep.CreateRemote }, previewSession = pairing)
            TvSignInStep.CreateRemote -> TvCreateAccountRemote(server, busy, serverSignInError(error, errorCode), scale,
                register = { s, u, n, p -> registerNative?.invoke(s, u, n, p) },
                serverChanged = { server = it },
                usePhone = { step = TvSignInStep.CreatePhone })
        }
    }
}
