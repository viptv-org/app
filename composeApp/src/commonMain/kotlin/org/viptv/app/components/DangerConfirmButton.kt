package org.viptv.app.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.viptv.app.theme.Palette

internal val dangerConfirmDisabledInk = Palette.danger.copy(alpha = .8f)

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
        colors = ButtonDefaults.textButtonColors(
            contentColor = Palette.danger,
            disabledContentColor = dangerConfirmDisabledInk,
        ),
    ) {
        if (pending) {
            MutationSpinner(16.dp, color = LocalContentColor.current)
            Spacer(Modifier.width(8.dp))
            Text(pendingLabel)
        } else Text(label)
    }
}
