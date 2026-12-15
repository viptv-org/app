package org.viptv.app.features.entry

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.FingerprintPattern
import com.composables.icons.lucide.Lucide
import org.viptv.app.components.OutlinedButton
import org.viptv.app.connection.passkeyOnlyCode
import org.viptv.app.connection.passkeyOnlyMessage
import org.viptv.app.theme.Palette

internal const val passkeySignInLabel = "Sign in with a passkey"
internal const val passkeyWaitingLabel = "Waiting for passkey…"
internal const val passkeyOnlyAppMessage = "This account signs in with a passkey. Use Continue in browser or Use another device."
internal const val passkeyOnlyTvMessage = "This account signs in with a passkey. Sign in with your phone instead."

class PasskeySignInActions(val signIn: () -> Unit, val offerAutofill: () -> Unit = {}, val stopAutofill: () -> Unit = {})

internal fun signInErrorFor(error: String?, code: String?, television: Boolean, passkeys: Boolean): String? =
    if (code != passkeyOnlyCode) error
    else when {
        passkeys -> passkeyOnlyMessage
        television -> passkeyOnlyTvMessage
        else -> passkeyOnlyAppMessage
    }

@Composable
internal fun PasskeySignInSection(waiting: Boolean, enabled: Boolean, focus: FocusRequester, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        HorizontalDivider(Modifier.weight(1f), color = Palette.text.copy(alpha = .12f))
        Text("or", color = Palette.tertiary, fontSize = 13.sp)
        HorizontalDivider(Modifier.weight(1f), color = Palette.text.copy(alpha = .12f))
    }
    var focused by remember { mutableStateOf(false) }
    OutlinedButton(
        onClick = { if (!waiting) onClick() },
        enabled = enabled || waiting,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(if (focused) 2.dp else 1.dp, Palette.text.copy(alpha = if (focused) .9f else .18f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Palette.text),
        modifier = Modifier.fillMaxWidth().height(50.dp).focusRequester(focus).onFocusChanged { focused = it.isFocused },
    ) {
        if (waiting) CircularProgressIndicator(Modifier.size(16.dp), color = Palette.text, strokeWidth = 2.dp)
        else Icon(Lucide.FingerprintPattern, null, Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(if (waiting) passkeyWaitingLabel else passkeySignInLabel, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}
