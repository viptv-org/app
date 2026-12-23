package org.viptv.app.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.em
import org.viptv.app.theme.Palette

internal const val authenticationCodeLength = 6

internal fun authenticationCodeInput(previous: String, typed: String): String {
    val kept = typed.filterNot { it == ' ' || it == '-' }
    if (kept.any { !it.isDigit() }) return previous
    return kept.take(authenticationCodeLength)
}

@Composable
internal fun AuthenticationCodeField(value: String, change: (String) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    error: String? = null, onEscape: (() -> Unit)? = null, fill: (String) -> Unit = change) {
    val filled by rememberUpdatedState { typed: String -> fill(authenticationCodeInput(value, typed)) }
    AppTextField(value, { change(authenticationCodeInput(value, it)) }, modifier, enabled = enabled,
        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, letterSpacing = .2.em),
        label = "Authentication code", isError = error != null,
        supportingText = error?.let { message -> { Text(message, color = Palette.danger) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), autocomplete = "one-time-code",
        autofill = remember { FieldAutofill.Code { filled(it) } }, onEscape = onEscape)
}
