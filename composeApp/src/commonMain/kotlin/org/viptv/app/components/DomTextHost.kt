package org.viptv.app.components

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.TextUnit

internal class DomTextSpec(
    val value: String,
    val onValueChange: (String) -> Unit,
    val label: String,
    val placeholder: String?,
    val enabled: Boolean,
    val secret: Boolean,
    val autocomplete: String,
    val keyboardType: KeyboardType,
    val onEnter: (() -> Unit)?,
    val onEscape: (() -> Unit)?,
    val textColor: Color,
    val fontSize: TextUnit,
    val interactionSource: MutableInteractionSource?,
    val name: String? = null,
    val enterKeyHint: String? = null,
    val fill: Color = Color.Unspecified,
)

internal fun enterKeyHint(action: ImeAction): String? = when (action) {
    ImeAction.Next -> "next"
    ImeAction.Previous -> "previous"
    ImeAction.Go -> "go"
    ImeAction.Search -> "search"
    ImeAction.Send -> "send"
    ImeAction.Done -> "done"
    else -> null
}

internal interface DomTextHost {
    @Composable
    fun Field(spec: DomTextSpec, modifier: Modifier, decoration: @Composable (input: @Composable (Modifier) -> Unit) -> Unit)
}

internal val LocalDomTextHost = staticCompositionLocalOf<DomTextHost?> { null }
