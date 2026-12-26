package org.viptv.app.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.viptv.app.theme.Palette

internal val DisabledInk = Palette.secondary.copy(alpha = .38f)

internal fun dangerInk(enabled: Boolean, pending: Boolean = false, off: Color = DisabledInk): Color =
    if (enabled || pending) Palette.danger else off

@Composable
internal fun dangerButtonColors(pending: Boolean = false, filled: Boolean = false): ButtonColors {
    val fill = if (filled) Palette.danger.copy(alpha = .12f) else Color.Transparent
    return ButtonDefaults.textButtonColors(
        containerColor = fill,
        contentColor = dangerInk(enabled = true),
        disabledContainerColor = if (filled && !pending) Palette.text.copy(alpha = .08f) else fill,
        disabledContentColor = dangerInk(enabled = false, pending),
    )
}

@Composable
internal fun DangerConfirmButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    pending: Boolean = false,
    pendingLabel: String = label,
) {
    val active = enabled && !pending
    TextButton(
        onClick = { if (active) onClick() },
        modifier = modifier,
        enabled = active,
        colors = dangerButtonColors(pending),
    ) {
        if (pending) {
            MutationSpinner(16.dp, color = LocalContentColor.current)
            Spacer(Modifier.width(8.dp))
            Text(pendingLabel)
        } else Text(label)
    }
}
