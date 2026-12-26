package org.viptv.app.features.settings

import org.viptv.app.components.DangerConfirmButton
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.theme.Palette
import org.viptv.app.components.TextButton

@Composable
internal fun SettingsLeaveDialog(local: Boolean, compact: Boolean, busy: Boolean, error: String?, dismiss: () -> Unit, confirm: () -> Unit) {
    InputAlertDialog(onDismissRequest = { if (!busy) dismiss() }, containerColor = Palette.surface, shape = RoundedCornerShape(24.dp),
        title = { Text(if (local) changeConnectionTitle else if (compact) "Sign out of VIPTV on this phone?" else "Sign out of VIPTV on this device?",
            fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (local) changeConnectionBody(television = false) else "Your profiles and progress stay on your account.")
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, color = Palette.danger) }
        } },
        confirmButton = { DangerConfirmButton(if (local) changeConnectionAction else "Sign out", onClick = confirm, enabled = !busy) },
        dismissButton = { TextButton(onClick = dismiss, enabled = !busy) { Text("Cancel") } })
}
