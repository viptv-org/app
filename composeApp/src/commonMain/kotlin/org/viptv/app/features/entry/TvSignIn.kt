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
    code: SignInCodeChallenge? = null) {
    var step by remember { mutableStateOf(initialStep) }
    var server by remember(origin) { mutableStateOf(origin) }
    var username by remember { mutableStateOf("") }
    SideEffect { code?.let { username = it.username } }
    val back = {
        if (code != null) code.cancel()
        else step = when (step) {
            TvSignInStep.Choice -> TvSignInStep.Welcome
            TvSignInStep.CreatePhone, TvSignInStep.CreateRemote -> TvSignInStep.CreateChoice
            else -> TvSignInStep.Choice
        }
    }
    DisposableEffect(step, code != null) {
        backChanged(if (step == TvSignInStep.Welcome) null else back)
        onDispose { backChanged(null) }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = maxWidth / 1920.dp
        when (step) {
            TvSignInStep.Welcome -> TvWelcome(scale, { step = TvSignInStep.Choice }, local, error, retry)
            TvSignInStep.Choice -> TvSignInChoice(scale, local, canCreateAccount = registrationEnabled) { step = it }
            TvSignInStep.Password -> if (code != null) TvSignInCodePanel(code, scale)
                else TvPasswordPanel(server, busy, error, scale, connect, serverChanged = { server = it }, initialUsername = username)
            TvSignInStep.Phone, TvSignInStep.Browser -> if (startPairing == null) TvPairingSignIn(scale, pairing)
                else TvRemotePairing(server, remotePairing, busy, error, scale, { server = it }, startPairing, cancelPairing, back)
            TvSignInStep.CreateChoice -> TvCreateAccountChoice(scale,
                usePhone = { step = TvSignInStep.CreatePhone },
                useRemote = { step = TvSignInStep.CreateRemote })
            TvSignInStep.CreatePhone -> TvCreateAccountPhone(server, remotePairing, busy, error, scale,
                serverChanged = { server = it }, start = startPairing, cancel = cancelPairing, back = back,
                useRemote = { step = TvSignInStep.CreateRemote }, previewSession = pairing)
            TvSignInStep.CreateRemote -> TvCreateAccountRemote(server, busy, error, scale,
                register = { s, u, n, p -> registerNative?.invoke(s, u, n, p) },
                serverChanged = { server = it },
                usePhone = { step = TvSignInStep.CreatePhone })
        }
    }
}
