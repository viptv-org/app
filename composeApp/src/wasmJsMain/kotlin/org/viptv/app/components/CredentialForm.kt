@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier

private var nextCredentialFormId = 0

private class PendingCredential(var value: Pair<String, String>? = null)

@Composable
internal actual fun CredentialForm(
    fields: List<CredentialField>,
    submitLabel: String,
    valid: Boolean,
    busy: Boolean,
    error: String?,
    onChange: (Int, String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier,
    showProgress: Boolean,
    secondaryLabel: String?,
    onSecondary: (() -> Unit)?,
    storePasswordOnSuccess: Boolean,
) {
    val latestFields by rememberUpdatedState(fields)
    val latestOnSubmit by rememberUpdatedState(onSubmit)
    val latestStore by rememberUpdatedState(storePasswordOnSuccess)
    val pending = remember { PendingCredential() }
    val formId = remember { "viptv-credential-form-${nextCredentialFormId++}" }
    val form = remember(formId) { createCredentialForm(formId) }
    DisposableEffect(form) {
        form.onsubmit = { event ->
            event.preventDefault()
            if (latestStore) {
                val username = latestFields.firstOrNull { it.autocomplete == autocompleteUsername }?.value
                val password = latestFields.firstOrNull { it.autocomplete == autocompleteCurrentPassword }?.value
                if (username != null && password != null) pending.value = username to password
            }
            latestOnSubmit()
            null
        }
        onDispose {
            form.onsubmit = null
            form.remove()
            pending.value?.let { (id, password) -> runCatching { browserStorePassword(id, password) } }
            pending.value = null
        }
    }
    SideEffect { if (error != null) pending.value = null }
    CompositionLocalProvider(LocalDomFormId provides formId) {
        CredentialFormContent(fields, submitLabel, valid, busy, error, onChange, { requestFormSubmit(form) }, modifier,
            showProgress, secondaryLabel, onSecondary)
    }
}
