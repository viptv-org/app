package org.viptv.app.features.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.OutlinedButton
import org.viptv.app.theme.Palette

@Composable
internal fun AccountSignOutButton(label: String, busy: Boolean, compact: Boolean, click: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides if (compact) 44.dp else 0.dp) {
        OutlinedButton(click, Modifier.height(if (compact) 40.dp else 32.dp).onFocusChanged { focused = it.isFocused }, enabled = !busy,
            contentPadding = PaddingValues(horizontal = 15.dp), shape = RoundedCornerShape(10.dp),
            border = BorderStroke(if (focused) 2.dp else 1.dp, Palette.text.copy(alpha = if (focused) .9f else .14f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Palette.text)) {
            Text(label, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
    }
}
