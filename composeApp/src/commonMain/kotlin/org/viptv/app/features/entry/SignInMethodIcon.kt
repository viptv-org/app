package org.viptv.app.features.entry

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.*
import org.viptv.app.theme.Palette

internal enum class SignInMethod { Browser, Passkey, Password, Device, Local, Account, Return }

@Composable
internal fun SignInMethodIcon(method: SignInMethod, modifier: Modifier, waiting: Boolean = false) {
    if (waiting) {
        Box(modifier, contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(16.dp), color = Palette.text, strokeWidth = 2.dp) }
        return
    }
    val icon = when (method) {
        SignInMethod.Browser -> Lucide.ExternalLink
        SignInMethod.Passkey -> Lucide.FingerprintPattern
        SignInMethod.Password -> Lucide.KeyRound
        SignInMethod.Device -> Lucide.ScanQrCode
        SignInMethod.Local -> Lucide.UserRound
        SignInMethod.Account -> Lucide.UserPlus
        SignInMethod.Return -> Lucide.Undo2
    }
    Icon(icon, null, modifier, tint = Palette.text)
}
