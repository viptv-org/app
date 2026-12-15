package org.viptv.app.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.viptv.app.theme.Palette

internal const val AUTH_CODE_LENGTH = 6
internal const val autocompleteOneTimeCode = "one-time-code"

internal fun sanitizeAuthCode(input: String): String? {
    val digits = input.filterNot { it == ' ' || it == '-' }
    if (digits.length > AUTH_CODE_LENGTH || digits.any { it !in '0'..'9' }) return null
    return digits
}

@Stable
internal class AuthCodeInput {
    var value by mutableStateOf("")
        private set
    private var submitted = false

    fun change(input: String, busy: Boolean, submit: (String) -> Unit) {
        val next = sanitizeAuthCode(input) ?: return
        if (next != value) submitted = false
        value = next
        if (next.length == AUTH_CODE_LENGTH && !busy && !submitted) { submitted = true; submit(next) }
    }

    fun submit(busy: Boolean, submit: (String) -> Unit) {
        if (value.length != AUTH_CODE_LENGTH || busy) return
        submitted = true
        submit(value)
    }

    fun clear() { value = ""; submitted = false }

    val complete: Boolean get() = value.length == AUTH_CODE_LENGTH
}

@Composable
internal fun AuthCodeField(
    input: AuthCodeInput,
    busy: Boolean,
    submit: (String) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 48.dp,
    fontSize: TextUnit = 18.sp,
    invalid: Boolean = false,
    requester: FocusRequester = remember { FocusRequester() },
    autofocus: Boolean = true,
    onEscape: (() -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(10.dp)
    val outline = when {
        invalid -> Palette.danger
        focused -> Palette.text
        else -> Color.White.copy(alpha = .14f)
    }
    LaunchedEffect(autofocus) { if (autofocus) runCatching { requester.requestFocus() } }
    AppBasicTextField(input.value, { input.change(it, busy, submit) },
        modifier.fillMaxWidth().height(height).focusRequester(requester)
            .semantics { contentType = ContentType.SmsOtpCode }
            .background(Color.White.copy(alpha = .06f), shape)
            .border(if (focused || invalid) 2.dp else 1.dp, outline, shape),
        label = "Authentication code", enabled = !busy, interactionSource = interaction,
        autocomplete = autocompleteOneTimeCode, onEscape = onEscape,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onDone = { input.submit(busy, submit) }),
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = Palette.text, fontSize = fontSize,
            fontFamily = FontFamily.Monospace, letterSpacing = 0.2.em),
        cursorBrush = SolidColor(Palette.text), decorationBox = { inner ->
            Row(Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    if (input.value.isEmpty()) Text("123456", color = Palette.secondary.copy(alpha = .6f), fontSize = fontSize,
                        fontFamily = FontFamily.Monospace, letterSpacing = 0.2.em)
                    inner()
                }
            }
        })
}
