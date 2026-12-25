package org.viptv.app.components

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation

internal data class SearchText(val field: TextFieldValue, val value: String, val systemSearch: Long = 0, val unanswered: List<String> = emptyList()) {
    private fun core() = FieldText(field, value, unanswered)

    fun typed(next: TextFieldValue, limit: FieldLimit = FieldLimit.None): SearchText {
        val next = core().edit(next, limit)
        return copy(field = next.field, unanswered = next.typed)
    }

    fun following(value: String, systemSearch: Long): SearchText = when {
        systemSearch != 0L && systemSearch != this.systemSearch ->
            SearchText(TextFieldValue(value, TextRange(value.length)), value, systemSearch)
        else -> {
            val next = core().following(value)
            copy(field = next.field, value = next.value, systemSearch = systemSearch, unanswered = next.typed)
        }
    }
}

// A null systemSearch is a field no system search writes to; 0 means the text shown is the viewer's own.
@Composable
internal fun SearchTextField(
    value: String,
    onValueChange: (String) -> Unit,
    systemSearch: Long?,
    modifier: Modifier,
    label: String,
    enabled: Boolean = true,
    textStyle: TextStyle,
    cursorBrush: Brush,
    keyboardOptions: KeyboardOptions,
    keyboardActions: KeyboardActions,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    autocomplete: String = "off",
    onEscape: (() -> Unit)? = null,
    decorationBox: @Composable (innerTextField: @Composable () -> Unit) -> Unit,
    valueMayLag: Boolean = false,
    fieldLimit: FieldLimit = FieldLimit.None,
) {
    if (systemSearch == null || LocalDomTextHost.current != null) {
        AppBasicTextField(value, onValueChange, modifier, label = label, enabled = enabled, textStyle = textStyle,
            cursorBrush = cursorBrush, keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
            visualTransformation = visualTransformation, autocomplete = autocomplete, onEscape = onEscape,
            decorationBox = decorationBox, valueMayLag = valueMayLag || systemSearch != null, fieldLimit = fieldLimit)
        return
    }
    var text by remember { mutableStateOf(SearchText(TextFieldValue(value), value)) }
    text = text.following(value, systemSearch)
    BasicTextField(text.field, { next ->
        val before = text.field.text
        text = text.typed(next, fieldLimit)
        if (text.field.text != before) onValueChange(text.field.text)
    }, modifier.fieldAutofill(fieldAutofill(autocomplete)).fieldGetsFocusBack(), enabled, textStyle = textStyle, keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
        singleLine = true, visualTransformation = visualTransformation,
        cursorBrush = cursorBrush.asCaret(), decorationBox = decorationBox)
}
