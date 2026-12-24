package org.viptv.app.features.entry

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Server
import org.viptv.app.components.TvAction
import org.viptv.app.connection.DevicePairingDisplay

@Composable
internal fun TvRemotePairing(server: String, display: DevicePairingDisplay?, busy: Boolean, error: String?, scale: Float,
    serverChanged: (String) -> Unit, start: (String) -> Unit, cancel: () -> Unit, back: () -> Unit) {
    val session = display?.let {
        TvPairingSession(it.qrUri, it.verificationUri.removePrefix("https://"), it.userCode,
            "${it.remainingSeconds / 60}:${(it.remainingSeconds % 60).toString().padStart(2, '0')}")
    }
    DevicePairingRequest(server, serverChanged, start, cancel, back, television = true, scale = scale) { refresh, changeServer ->
      Box(Modifier.fillMaxSize()) {
        TvPairingSignIn(scale, session, refresh = refresh, busy = busy, error = error)
        TvAction(Modifier.align(Alignment.TopEnd).padding(top = 96.dp * scale, end = 96.dp * scale).widthIn(min = 420.dp * scale).heightIn(min = 72.dp * scale), scale,
            activate = changeServer) {
            Icon(Lucide.Server, null, Modifier.size(26.dp * scale), it)
            Spacer(Modifier.width(12.dp * scale))
            Text("Use another server", color = it, fontSize = (24 * scale).sp)
        }
      }
    }
}
