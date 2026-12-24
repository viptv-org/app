package org.viptv.app.features.entry

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.TvPlacedPage
import org.viptv.app.connection.DEVICE_PAIRING_EXPIRED_MESSAGE
import org.viptv.app.theme.Palette

internal data class TvPairingSession(val qrUrl: String, val browserAddress: String, val code: String, val expiryLabel: String)

@Composable
internal fun TvPairingSignIn(scale: Float, session: TvPairingSession? = null, refresh: (() -> Unit)? = null,
    busy: Boolean = false, error: String? = null) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    TvPlacedPage(scale) {
        Text("Sign in to VIPTV", Modifier.at(96), fontSize = (56 * scale).sp,
            lineHeight = (64.4f * scale).sp, letterSpacing = (-1.12f * scale).sp, fontWeight = FontWeight.Bold)
        TvPairingQr(session, scale, Modifier.at(250), busy)
        TvOrDivider(scale, Modifier.at(250, x = 930))
        TvPairingBrowser(session, scale, first, Modifier.at(250, x = 1064), busy, refresh,
            failed = session == null && error == DEVICE_PAIRING_EXPIRED_MESSAGE)
        Row(Modifier.at(900), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp * scale)) {
            if (session != null) Box(Modifier.size(12.dp * scale).background(Palette.accent, CircleShape))
            Text(error ?: if (session == null) { if (busy) "Creating your sign-in code…" else "Request a sign-in code to continue." } else "Waiting for you to sign in…", fontSize = (24 * scale).sp,
                modifier = Modifier.width(860.dp * scale),
                lineHeight = (35 * scale).sp, color = if (error == null) Palette.secondary else Palette.danger)
        }
    }
}

@Composable
internal fun TvOrDivider(scale: Float, modifier: Modifier) {
    Box(modifier.size(60.dp * scale, 560.dp * scale), contentAlignment = Alignment.Center) {
        Box(Modifier.size(2.dp * scale, 560.dp * scale).background(Color.White.copy(alpha = .12f)))
        Box(Modifier.size(60.dp * scale).background(Palette.background, CircleShape)
            .border(2.dp * scale, Color.White.copy(alpha = .12f), CircleShape), contentAlignment = Alignment.Center) {
            Text("or", fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp, color = Palette.secondary)
        }
    }
}
