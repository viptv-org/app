package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

private const val MaxTypedEchoes = 512

internal data class FieldLimit(val maxLength: Int? = null, val keep: (Char) -> Boolean = { true }) {
    fun apply(next: TextFieldValue): TextFieldValue {
        val limit = maxLength ?: Int.MAX_VALUE
        val source = next.text
        val out = StringBuilder(source.length)
        val offsets = IntArray(source.length + 1)
        for (index in source.indices) {
            offsets[index] = out.length
            val char = source[index]
            if (out.length < limit && keep(char)) out.append(char)
        }
        offsets[source.length] = out.length
        val text = out.toString()
        if (text == source) return next
        val selection = next.selection
        val composition = next.composition
        return next.copy(
            text = text,
            selection = TextRange(offsets[selection.min], offsets[selection.max]),
            composition = composition?.let { TextRange(offsets[it.min], offsets[it.max]) },
        )
    }

    companion object {
        val None = FieldLimit()
    }
}

internal data class FieldText(
    val field: TextFieldValue,
    val value: String,
    val typed: List<String> = emptyList(),
) {
    fun edit(next: TextFieldValue, limit: FieldLimit = FieldLimit.None): FieldText {
        val limited = limit.apply(next)
        return copy(field = limited, typed = if (limited.text == field.text) typed else (typed + limited.text).takeLast(MaxTypedEchoes))
    }

    fun edit(next: String, limit: FieldLimit = FieldLimit.None): FieldText =
        edit(TextFieldValue(next, TextRange(next.length)), limit)

    fun following(value: String): FieldText = when {
        value == this.value -> this
        value == field.text -> FieldText(field, value)
        value in typed -> copy(value = value, typed = typed.drop(typed.indexOf(value) + 1))
        else -> FieldText(field.copy(text = value), value)
    }
}

internal class FieldBinding(
    val field: TextFieldValue,
    val onFieldChange: (TextFieldValue) -> Unit,
    val text: String,
    val onTextChange: (String) -> Unit,
)

@Composable
private fun rememberFieldText(value: String): MutableState<FieldText> {
    val state = remember { mutableStateOf(FieldText(TextFieldValue(value), value)) }
    state.value = state.value.following(value)
    return state
}

@Composable
internal fun rememberFieldBinding(value: String, onValueChange: (String) -> Unit, valueMayLag: Boolean, limit: FieldLimit): FieldBinding {
    if (valueMayLag) {
        val state = rememberFieldText(value)
        val change: (TextFieldValue) -> Unit = { next ->
            val before = state.value.field.text
            state.value = state.value.edit(next, limit)
            val after = state.value.field.text
            if (after != before) onValueChange(after)
        }
        val field = state.value.field
        return FieldBinding(field, change, field.text) { next -> change(TextFieldValue(next, TextRange(next.length))) }
    }
    val state = remember { mutableStateOf(TextFieldValue(value)) }
    val seen = remember(value) { mutableStateOf(value) }
    val shown = state.value.copy(text = value)
    SideEffect {
        if (shown.selection != state.value.selection || shown.composition != state.value.composition) state.value = shown
    }
    val change: (TextFieldValue) -> Unit = { next ->
        state.value = next
        val changed = next.text != seen.value
        seen.value = next.text
        if (changed) onValueChange(next.text)
    }
    return FieldBinding(shown, change, value, onValueChange)
}
