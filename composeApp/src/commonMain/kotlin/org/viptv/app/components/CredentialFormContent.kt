package org.viptv.app.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.theme.Palette

internal const val credentialProgressTag = "credential-progress"

private val submitImeActions = setOf(ImeAction.Go, ImeAction.Done, ImeAction.Send, ImeAction.Search)

@Composable
internal fun CredentialFormContent(
    fields: List<CredentialField>,
    submitLabel: String,
    valid: Boolean,
    busy: Boolean,
    error: String?,
    onChange: (Int, String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
    showProgress: Boolean = true,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    val focus = remember(fields.size) { List(fields.size) { FocusRequester() } }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        fields.forEachIndexed { index, field ->
            val next = focus.getOrNull(index + 1)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AppTextField(
                    value = field.value,
                    onValueChange = { onChange(index, it) },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus[index]),
                    enabled = !busy,
                    label = field.label,
                    isError = field.errorText != null,
                    visualTransformation = if (field.secret) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (field.secret) KeyboardType.Password else KeyboardType.Text,
                        imeAction = field.imeAction,
                        autoCorrectEnabled = !field.secret,
                    ),
                    keyboardActions = if (field.imeAction == ImeAction.Next) {
                        KeyboardActions(onNext = { next?.requestFocus() ?: onSubmit() })
                    } else if (field.imeAction in submitImeActions) {
                        KeyboardActions(onDone = { onSubmit() }, onGo = { onSubmit() }, onSend = { onSubmit() }, onSearch = { onSubmit() })
                    } else KeyboardActions.Default,
                    autocomplete = field.autocomplete,
                    name = field.name,
                )
                field.errorText?.let { Text(it, color = Palette.danger) }
                if (field.errorText == null) field.hintBelow?.let { Text(it, fontSize = 13.sp, lineHeight = 17.sp, color = Palette.secondary) }
            }
        }
        error?.let { Text(it, color = Palette.danger) }
        if (busy && showProgress) LinearProgressIndicator(Modifier.fillMaxWidth().testTag(credentialProgressTag))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onSubmit, enabled = valid && !busy) { Text(submitLabel) }
            if (secondaryLabel != null && onSecondary != null) TextButton(onSecondary, enabled = !busy) { Text(secondaryLabel) }
        }
    }
}
