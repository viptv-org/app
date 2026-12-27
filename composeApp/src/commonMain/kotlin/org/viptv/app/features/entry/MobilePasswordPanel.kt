package org.viptv.app.features.entry

import org.viptv.app.components.AppTextField
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.theme.Palette
import org.viptv.app.connection.openAccountAuthorization
import org.viptv.app.connection.SERVER_ADDRESS_ERROR
import org.viptv.app.connection.remoteOriginOrNull
import org.viptv.app.components.AccessibleIconButton
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.Button
import org.viptv.app.components.TextButton

@Composable
internal fun MobilePasswordPanel(origin: String, busy: Boolean, error: String?,
    connect: (String, String, String) -> Unit, serverChanged: (String) -> Unit = {},
    forgot: (String) -> Unit = { address -> if (address.isNotBlank()) runCatching { openAccountAuthorization(address) } },
    initialUsername: String = "",
    allSignInOptions: (() -> Unit)? = null, passkey: NativePasskeySignIn? = null, passkeyOnly: Boolean = false,
    autoFocus: Boolean = false) {
    SecureWindow()
    var server by remember { mutableStateOf(origin) }
    var email by remember { mutableStateOf(initialUsername) }
    var password by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var editServer by remember { mutableStateOf(origin.isBlank()) }
    var serverError by remember { mutableStateOf<String?>(null) }
    var sent by remember { mutableStateOf(false) }
    val passkeyFocus = remember { FocusRequester() }
    val usernameFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val waiting = passkey?.waiting == true
    val withServer = { act: (String) -> Unit ->
        val selected = remoteOriginOrNull(server)
        if (selected == null) { serverError = SERVER_ADDRESS_ERROR; editServer = true } else act(selected)
    }
    // The system saves the password from this field, so it stays filled until the server has answered.
    LaunchedEffect(busy) { if (!busy && sent) { sent = false; password = "" } }
    LaunchedEffect(passkeyOnly) { if (passkeyOnly && passkey != null) runCatching { passkeyFocus.requestFocus() } }
    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            withFrameNanos { }
            runCatching { usernameFocus.requestFocus() }
            keyboard?.show()
        }
    }
    Spacer(Modifier.height(16.dp))
    Text("Sign in with a password", color = Palette.text, fontSize = 25.sp, lineHeight = 31.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(18.dp))
    Text("Username", color = Palette.secondary, fontSize = 13.sp)
    Spacer(Modifier.height(6.dp))
    SignInInput(email, { email = it }, "username", height = 48.dp, modifier = Modifier.focusRequester(usernameFocus))
    Spacer(Modifier.height(18.dp))
    Text("Password", color = Palette.secondary, fontSize = 13.sp)
    Spacer(Modifier.height(6.dp))
    SignInInput(password, { password = it }, "Password", height = 48.dp, secret = true,
        transformation = if (visible) VisualTransformation.None else PasswordVisualTransformation()) {
        AccessibleIconButton(if (visible) Lucide.EyeOff else Lucide.Eye,
            if (visible) "Hide password" else "Show password",
            { visible = !visible }, iconSize = 20.dp, tint = Palette.secondary, wash = null)
    }
    error?.let { Text(it, Modifier.padding(top = 12.dp), color = Palette.danger, fontSize = 13.sp) }
    if (allSignInOptions != null) PasskeyOnlyAllOptionsButton(enabled = !busy, compact = true, onClick = allSignInOptions)
    Spacer(Modifier.height(16.dp))
    Button(onClick = { withServer { selected -> sent = true; connect(selected, email, password) } },
        enabled = !busy && server.isNotBlank() && email.isNotBlank() && password.isNotEmpty(),
        modifier = Modifier.fillMaxWidth().height(48.dp), shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Palette.background)) {
        Text(if (busy && !waiting) "Signing in…" else "Sign in", fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
    if (passkey != null) Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PasskeySignInSection(waiting, enabled = !busy && server.isNotBlank(), passkeyFocus, 48.dp, 12.dp) { withServer(passkey.signIn) }
    }
    if (server.isBlank()) {
        Text("Forgot password?", Modifier.padding(top = 8.dp), color = Palette.text.copy(alpha = 0.4f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text("Enter your server address first.", Modifier.padding(top = 2.dp), color = Palette.secondary, fontSize = 12.sp)
    } else TextButton(onClick = { withServer(forgot) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text("Forgot password?", color = Palette.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
    TextButton(onClick = { editServer = !editServer; serverError = null }, modifier = Modifier.fillMaxWidth()) {
        Text(if (editServer) "Hide server address" else "Use another server", color = Palette.secondary, fontSize = 12.sp)
    }
    if (editServer) AppTextField(server, { server = it; serverChanged(it); serverError = null }, Modifier.fillMaxWidth(),
        label = "HTTPS server address", isError = serverError != null, supportingText = { serverError?.let { Text(it) } },
        shape = RoundedCornerShape(12.dp))
}
