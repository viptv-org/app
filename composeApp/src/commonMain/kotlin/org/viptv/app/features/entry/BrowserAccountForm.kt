package org.viptv.app.features.entry

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.viptv.app.components.Brand
import org.viptv.app.components.CredentialFields
import org.viptv.app.components.CredentialForm
import org.viptv.app.components.CredentialRules
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.TextButton
import org.viptv.app.connection.USERNAME_TAKEN
import org.viptv.app.theme.Palette

@Composable
internal fun BrowserAccountForm(recovering: Boolean, busy: Boolean, error: String?, back: () -> Unit,
    register: (String, String, String) -> Unit, recover: (String, String, String) -> Unit, initialUsername: String = "") {
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 420.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Brand()
            Text(if (recovering) "Recover your account" else "Create your account", style = MaterialTheme.typography.headlineLarge)
            AccountForm(recovering, busy, error, register, recover, initialUsername)
            TextButton(back, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Back to sign in") }
        }
    }
}

@Composable
internal fun AccountForm(recovering: Boolean, busy: Boolean, error: String?,
    register: (String, String, String) -> Unit, recover: (String, String, String) -> Unit = { _, _, _ -> }, initialUsername: String = "") {
    SecureWindow()
    var username by remember(recovering) { mutableStateOf(if (recovering) initialUsername else "") }
    var name by remember(recovering) { mutableStateOf("") }
    var code by remember(recovering) { mutableStateOf("") }
    var password by remember(recovering) { mutableStateOf("") }
    var confirmation by remember(recovering) { mutableStateOf("") }
    var submitted by remember(recovering) { mutableStateOf<String?>(null) }
    val taken = !recovering && error == USERNAME_TAKEN && submitted == username.trim()
    val valid = CredentialRules.username(username).valid && CredentialRules.password(password).valid &&
        CredentialRules.confirmation(password, confirmation).valid && !taken &&
        if (recovering) CredentialRules.recoveryCode(code).valid else CredentialRules.displayName(name).valid
    Text(if (recovering) "Use the recovery code you saved when creating your account. This changes your password and signs out existing devices."
        else "Create an account on this server. You’ll receive a recovery code to keep somewhere safe.", color = Palette.secondary)
    key(recovering) {
        CredentialForm(
            fields = if (recovering) CredentialFields.recover(username, code, password, confirmation)
                else CredentialFields.register(username, name, password, confirmation).mapIndexed { index, field ->
                    if (index == 0 && taken) field.copy(errorText = USERNAME_TAKEN, hintBelow = null) else field
                },
            submitLabel = if (recovering) "Recover account" else "Create account",
            valid = valid,
            busy = busy,
            error = error.takeUnless { taken || error == USERNAME_TAKEN },
            onChange = { index, value ->
                if (recovering) when (index) {
                    0 -> username = value
                    1 -> code = value
                    2 -> password = value
                    else -> confirmation = value
                } else when (index) {
                    0 -> username = value
                    1 -> name = value
                    2 -> password = value
                    else -> confirmation = value
                }
            },
            onSubmit = {
                submitted = username.trim()
                if (recovering) recover(username, code, password) else register(username, name, password)
            },
            showProgress = true,
            storePasswordOnSuccess = !recovering,
            focusField = 0.takeIf { taken },
        )
    }
}
