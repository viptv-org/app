package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

private const val MaxTypedEchoes = 512

internal data class FieldText(
    val field: TextFieldValue,
    val value: String,
    val typed: List<String> = emptyList(),
) {
    fun edit(next: TextFieldValue): FieldText =
        copy(field = next, typed = if (next.text == field.text) typed else (typed + next.text).takeLast(MaxTypedEchoes))

    fun edit(next: String): FieldText =
        edit(TextFieldValue(next, TextRange(next.length)))

    fun following(value: String): FieldText = when {
        value == this.value -> this
        value == field.text -> FieldText(field, value)
        value in typed -> copy(value = value, typed = typed.drop(typed.indexOf(value) + 1))
        else -> FieldText(field.copy(text = value), value)
    }
}

@Composable
internal fun rememberFieldText(value: String): MutableState<FieldText> {
    val state = remember { mutableStateOf(FieldText(TextFieldValue(value), value)) }
    state.value = state.value.following(value)
    return state
}
