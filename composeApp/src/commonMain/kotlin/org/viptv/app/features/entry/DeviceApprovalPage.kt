package org.viptv.app.features.entry

import org.viptv.app.components.CredentialForm
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.CredentialFields
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.ScanQrCode
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.Copy
import org.viptv.app.connection.DeviceApproval
import org.viptv.app.connection.DeviceApprovalApi
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.browserOrigin
import org.viptv.app.connection.openAccountAuthorization
import org.viptv.app.connection.ParentAuthorizationRequired
import org.viptv.app.features.settings.ParentPinDialog
import org.viptv.app.state.DeviceApprovalController
import org.viptv.app.theme.Palette
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.Button
import org.viptv.app.components.TextButton

private enum class DeviceApprovalStep { Restore, SignIn, TwoFactor, Code, Confirm, Done, Denied, Create, Recovery }

@Composable
internal fun DeviceApprovalPage(
    compact: Boolean,
    controller: DeviceApprovalController,
    initialCode: String = "",
    openApp: ((String) -> Unit)? = null,
    create: Boolean = false,
) {
    var step by remember { mutableStateOf(DeviceApprovalStep.Restore) }
    var code by remember { mutableStateOf(initialCode.filter(Char::isDigit).take(8)) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var parentAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var parentError by remember { mutableStateOf<String?>(null) }
    var device by remember { mutableStateOf<DeviceApproval?>(null) }
    var codeAttempt by remember { mutableStateOf(0) }
    var lastUsername by remember { mutableStateOf("") }
    var kit by remember { mutableStateOf<org.viptv.app.connection.RecoveryKit?>(null) }

    LaunchedEffect(controller) {
        controller.reset()
        controller.restore {
            step = when {
                create -> DeviceApprovalStep.Create
                controller.username == null -> DeviceApprovalStep.SignIn
                else -> DeviceApprovalStep.Code
            }
        }
    }

    fun message(failure: Throwable): String = when (failure) {
        is RemoteFailure -> DeviceApprovalApi.message(failure.status)
        else -> "Could not reach your server. Try again."
    }

    fun handleFailure(failure: Throwable, retry: () -> Unit) {
        if (failure is ParentAuthorizationRequired) { parentAction = retry; parentError = null; error = null }
        else error = message(failure)
    }

    fun lookup() {
        if (code.length != 8 || busy) return
        busy = true; error = null
        controller.lookup(code) { result ->
            busy = false
            result.fold(onSuccess = { device = it; step = DeviceApprovalStep.Confirm },
                onFailure = { handleFailure(it) { lookup() } })
        }
    }

    fun decide(approve: Boolean) {
        if (busy) return
        busy = true; error = null
        val done: (Result<Unit>) -> Unit = { result ->
            busy = false
            result.fold(onSuccess = { step = if (approve) DeviceApprovalStep.Done else DeviceApprovalStep.Denied },
                onFailure = { handleFailure(it) { decide(approve) } })
        }
        if (approve) controller.approve(code, done) else controller.deny(code, done)
    }

    fun signIn(username: String, password: String) {
        if (busy) return
        busy = true; error = null; lastUsername = username
        controller.signIn(username, password, onCode = { busy = false; codeAttempt = 0; step = DeviceApprovalStep.TwoFactor }) { message ->
            busy = false
            if (message == null) step = DeviceApprovalStep.Code else error = message
        }
    }

    fun verifySignInCode(value: String) {
        if (busy) return
        busy = true; error = null
        controller.verifyCode(value) { failure ->
            busy = false
            when {
                failure == null -> step = DeviceApprovalStep.Code
                failure.ended -> { error = failure.message; step = DeviceApprovalStep.SignIn }
                else -> { error = failure.message; codeAttempt++ }
            }
        }
    }

    fun cancelSignInCode() {
        if (busy) return
        controller.cancelCode()
        error = null
        step = DeviceApprovalStep.SignIn
    }

    fun register(username: String, name: String, password: String) {
        if (busy) return
        busy = true; error = null
        controller.register(username, name, password) { result ->
            busy = false
            result.fold(onSuccess = { kit = it; step = DeviceApprovalStep.Recovery },
                onFailure = { failure -> error = when {
                    failure is RemoteFailure && failure.status == 409 -> org.viptv.app.connection.USERNAME_TAKEN
                    failure is RemoteFailure -> org.viptv.app.components.ServerMessages.human(failure.message, org.viptv.app.components.ServerMessages.GENERIC)
                    else -> "Could not reach your server. Try again."
                } })
        }
    }

    fun approveCreated() {
        if (busy) return
        kit = null
        if (code.length != 8) { step = DeviceApprovalStep.Code; return }
        busy = true; error = null
        controller.approve(code) { result ->
            busy = false
            result.fold(onSuccess = { step = DeviceApprovalStep.Done },
                onFailure = { step = DeviceApprovalStep.Code; handleFailure(it) { lookup() } })
        }
    }

    val passkeys = org.viptv.app.connection.LocalPasskeyAuthenticator.current
    var passkeyWaiting by remember { mutableStateOf(false) }

    fun signInWithPasskey() {
        if (busy) return
        busy = true; passkeyWaiting = true; error = null
        controller.signInWithPasskey(passkeys) { signedIn, message ->
            busy = false; passkeyWaiting = false
            if (signedIn) step = DeviceApprovalStep.Code else error = message
        }
    }

    fun notYou() {
        if (busy) return
        busy = true; error = null
        controller.signOut(onFailure = { failure -> busy = false; handleFailure(failure) { notYou() } }) {
            busy = false
            code = ""
            step = DeviceApprovalStep.SignIn
        }
    }

    fun startOver() { code = ""; device = null; error = null; step = DeviceApprovalStep.Code }

    DeviceCard(compact) {
        if (openApp != null && code.length == 8 && step in setOf(DeviceApprovalStep.Restore, DeviceApprovalStep.SignIn, DeviceApprovalStep.Code)) {
            DeviceSecondaryButton("Open VIPTV app") { openApp(code) }
        }
        when (step) {
            DeviceApprovalStep.Restore -> {
                DeviceTile()
                DeviceSubtitle("Checking your session...", compact)
            }
            DeviceApprovalStep.SignIn -> DeviceSignInCard(busy, error, { username, password -> signIn(username, password) }, lastUsername,
                passkey = if (passkeys.available) ({ signInWithPasskey() }) else null, passkeyWaiting = passkeyWaiting)
            DeviceApprovalStep.TwoFactor -> SignInCodeStep(SignInCodeChallenge(controller.pendingCodeUsername ?: lastUsername, busy, error,
                codeAttempt, { verifySignInCode(it) }, { cancelSignInCode() }, recover = { browserOrigin()?.let { runCatching { openAccountAuthorization(it) } } }),
                SignInCodeMetrics.Desktop)
            DeviceApprovalStep.Code -> {
                DeviceTile()
                DeviceTitle("Enter the code on your TV", compact)
                DeviceSubtitle("You'll find it on your TV under Sign in.", compact)
                DeviceCodeInput(
                    code = code,
                    changed = { code = it; error = null },
                    submit = { lookup() },
                    error = error != null,
                    enabled = !busy,
                    compact = compact,
                )
                error?.let { DeviceError(it) }
                DevicePrimaryButton("Continue", code.length == 8 && !busy, busy) { lookup() }
                val signedInAs = controller.username
                if (compact && signedInAs != null) DeviceSessionFootnote(signedInAs) { notYou() }
                else TextButton(
                    onClick = { code = ""; error = null },
                    colors = ButtonDefaults.textButtonColors(contentColor = Palette.tertiary),
                ) { Text("Enter a different code", fontSize = 13.sp) }
            }
            DeviceApprovalStep.Confirm -> {
                val info = device
                if (info == null) DeviceTitle("Enter the code on your TV")
                else {
                    DeviceTitle("Sign in to this TV?", compact)
                    DeviceSubtitle("Only continue if the code matches the one on your TV.", compact)
                    DeviceConfirmCard(info, code)
                    DevicePrimaryButton("Sign in the TV", true, busy) { decide(true) }
                    DeviceSecondaryButton("Deny") { decide(false) }
                    error?.let { DeviceError(it) }
                }
            }
            DeviceApprovalStep.Create -> {
                DeviceTitle(CREATE_ACCOUNT_HEADING, compact)
                AccountForm(false, busy, error, register = { username, name, password -> register(username, name, password) })
                DeviceSecondaryButton("Back to sign in") {
                    if (!busy) { error = null; step = if (controller.username == null) DeviceApprovalStep.SignIn else DeviceApprovalStep.Code }
                }
            }
            DeviceApprovalStep.Recovery -> {
                DeviceTitle("Save your recovery code", compact)
                DeviceRecoveryCode(kit, busy) { approveCreated() }
            }
            DeviceApprovalStep.Done -> {
                DeviceCheckTile()
                DeviceTitle("Device signed in", compact)
                DeviceSubtitle("It can now pick its profile.", compact)
                DevicePrimaryButton("Add another device", true, false) { startOver() }
            }
            DeviceApprovalStep.Denied -> {
                DeviceTitle("Denied", compact)
                DeviceSubtitle("That device will not be signed in.", compact)
                DevicePrimaryButton("Add another device", true, false) { startOver() }
            }
        }
    }
    if (parentAction != null) ParentPinDialog("unlock", configured = true, busy = busy, failure = parentError,
        dismiss = { if (!busy) { parentAction = null; parentError = null } }, submit = { pin, _ ->
            busy = true; parentError = null
            controller.unlockParent(pin) { result ->
                busy = false
                result.fold(onSuccess = {
                    val retry = parentAction; parentAction = null; retry?.invoke()
                }, onFailure = { failure -> parentError = when {
                    failure is RemoteFailure && failure.status == 403 -> "That parent PIN was not accepted. Try again."
                    failure is RemoteFailure && failure.status == 429 -> "Too many PIN attempts. Wait before trying again."
                    else -> "Could not unlock parental controls. Try again."
                } })
            }
        })
}

@Composable
internal fun DeviceError(text: String) {
    Text(text, color = Palette.danger, fontSize = 13.sp, textAlign = TextAlign.Center)
}

@Composable
internal fun DevicePrimaryButton(label: String, enabled: Boolean, busy: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Palette.text,
            contentColor = Color(0xFF111113),
            disabledContainerColor = Color(0x33F4F2EE),
            disabledContentColor = Color(0xFF111113),
        ),
        modifier = Modifier.fillMaxWidth().height(50.dp),
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = Color(0xFF111113), strokeWidth = 2.dp)
        else Text(label, fontWeight = FontWeight.Bold, fontSize = 16.sp)
    }
}

@Composable
internal fun DeviceSecondaryButton(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        colors = ButtonDefaults.textButtonColors(contentColor = Palette.tertiary),
        modifier = Modifier.fillMaxWidth().height(50.dp),
    ) { Text(label, fontWeight = FontWeight.Medium, fontSize = 15.sp) }
}

@Composable
private fun DeviceSessionFootnote(username: String, notYou: () -> Unit) {
    Row {
        Text("Signed in as $username - ", color = Palette.tertiary, fontSize = 13.sp)
        Text("Not you?", color = Palette.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.pointerClickable(onClick = notYou))
    }
}

@Composable
internal fun DeviceScanButton(enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0x1FFFFFFF),
            contentColor = Palette.text,
            disabledContainerColor = Color(0x14FFFFFF),
            disabledContentColor = Palette.tertiary,
        ),
        modifier = Modifier.fillMaxWidth().height(50.dp),
    ) {
        Icon(Lucide.ScanQrCode, null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text("Scan the code on your TV", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

@Composable
internal fun DeviceConfirmCard(device: DeviceApproval, code: String) {
    Row(
        Modifier.fillMaxWidth().background(Color(0x0FFFFFFF), RoundedCornerShape(14.dp)).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(48.dp).background(Color(0x1AFFFFFF), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) { TvGlyph(Modifier.size(24.dp), Palette.body) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(device.deviceName, color = Palette.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(code.chunked(4).joinToString("-"), color = Palette.secondary, fontSize = 13.sp)
        }
        val pending = device.status == "pending"
        Box(
            Modifier.background(if (pending) Color(0x2934C979) else Color(0x14FFFFFF), RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (pending) Box(Modifier.size(8.dp).background(Color(0xFF34C979), RoundedCornerShape(4.dp)))
                if (pending) Spacer(Modifier.width(6.dp))
                Text(
                    if (pending) "Waiting for approval" else "Approved",
                    color = if (pending) Color(0xFF6ED598) else Palette.secondary,
                    fontSize = 12.sp, fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
private fun DeviceSignInCard(busy: Boolean, error: String?, signIn: (String, String) -> Unit, initialUsername: String = "",
    passkey: (() -> Unit)? = null, passkeyWaiting: Boolean = false) {
    SecureWindow()
    DeviceTitle("Sign in to continue")
    DeviceSubtitle("Approve the TV with your VIPTV account.")
    var username by remember { mutableStateOf(initialUsername) }
    var password by remember { mutableStateOf("") }
    val passkeyFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(error) { if (error == org.viptv.app.connection.passkeyOnlyMessage && passkey != null) runCatching { passkeyFocus.requestFocus() } }
    CredentialForm(
        fields = CredentialFields.signIn(username, password),
        submitLabel = if (busy && !passkeyWaiting) "Signing in…" else "Sign in",
        valid = username.isNotBlank() && password.isNotBlank(),
        busy = busy,
        error = error,
        onChange = { index, value -> if (index == 0) username = value else password = value },
        onSubmit = { if (!busy && username.isNotBlank() && password.isNotBlank()) signIn(username.trim(), password) },
        modifier = Modifier.fillMaxWidth(),
        storePasswordOnSuccess = true,
    )
    if (passkey != null) PasskeySignInSection(passkeyWaiting, !busy, passkeyFocus, onClick = passkey)
}

@Composable
internal fun DeviceCheckTile() {
    Box(
        Modifier.size(76.dp).background(Palette.text, RoundedCornerShape(38.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(34.dp)) {
            val w = size.width; val h = size.height
            val stroke = w / 10f
            val path = Path().apply {
                moveTo(w * 0.16f, h * 0.55f)
                lineTo(w * 0.42f, h * 0.80f)
                lineTo(w * 0.86f, h * 0.22f)
            }
            drawPath(path, Color(0xFF111113), style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
private fun DeviceRecoveryCode(kit: org.viptv.app.connection.RecoveryKit?, busy: Boolean, proceed: () -> Unit) {
    SecureWindow(readable = true)
    var saved by remember(kit) { mutableStateOf(false) }
    var copied by remember(kit) { mutableStateOf(false) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    DeviceSubtitle(NEW_ACCOUNT_RECOVERY)
    kit?.codes?.forEach { value ->
        Row(Modifier.fillMaxWidth().background(Color(0x0FFFFFFF), RoundedCornerShape(14.dp)).padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(value, Modifier.weight(1f), color = Palette.text, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
            TextButton({ clipboard.setText(androidx.compose.ui.text.AnnotatedString(kit.codes.joinToString("\n"))); copied = true }) {
                Icon(if (copied) com.composables.icons.lucide.Lucide.Check else com.composables.icons.lucide.Lucide.Copy, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Copy")
            }
        }
    }
    org.viptv.app.components.rememberRecoveryCodeSave(kit?.codes, org.viptv.app.connection.browserOrigin())
        ?.let { saveFile -> SaveRecoveryCodeFile(saveFile) }
    org.viptv.app.components.CheckboxRow(saved, { saved = it }, Modifier.fillMaxWidth(), enabled = !busy) {
        Text("I saved my recovery code", color = Palette.text)
    }
    DevicePrimaryButton("Continue", saved && !busy, busy, proceed)
}
