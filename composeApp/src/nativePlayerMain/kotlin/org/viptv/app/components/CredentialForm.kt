package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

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
) = CredentialFormContent(fields, submitLabel, valid, busy, error, onChange, onSubmit, modifier, showProgress, secondaryLabel, onSecondary)
