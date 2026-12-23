package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

internal sealed interface FieldAutofill {
    data object Off : FieldAutofill
    data object Username : FieldAutofill
    data object Password : FieldAutofill
    data object NewPassword : FieldAutofill
    class Code(val fill: (String) -> Unit) : FieldAutofill
}

internal fun fieldAutofill(autocomplete: String): FieldAutofill = when (autocomplete) {
    autocompleteUsername, autocompleteUsernamePasskey -> FieldAutofill.Username
    autocompleteCurrentPassword -> FieldAutofill.Password
    autocompleteNewPassword -> FieldAutofill.NewPassword
    else -> FieldAutofill.Off
}

@Composable
internal expect fun Modifier.fieldAutofill(autofill: FieldAutofill): Modifier
