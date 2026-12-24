package org.viptv.app.features.entry

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.LocalScreenCovers
import org.viptv.app.components.TextButton
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvBannerFocus
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.state.CHANGE_SERVER
import org.viptv.app.state.KeptServer
import org.viptv.app.theme.Palette

internal const val ANOTHER_SERVER_HEADING = "Sign in to another server"

class ServerReturn(kept: KeptServer, downloads: Boolean, television: Boolean, val back: () -> Unit) {
    private val here = if (television) "this TV" else "this device"
    internal val createAccount = !kept.restricted
    internal val label = when {
        kept.device -> "Back to $here"
        kept.name != null -> "Back to ${kept.name}"
        else -> "Back to your server"
    }
    internal val message = listOfNotNull(
        if (kept.device) "Your profiles and progress stay on $here. Nothing changes until another server has signed you in."
        else "You stay signed in to ${kept.name ?: "your server"} until another server has signed you in.",
        "Your downloads stay on $here for when you come back.".takeIf { downloads }).joinToString(" ")
}

@Composable
internal fun ChangeServerButton(changeServer: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(changeServer, modifier.heightIn(min = 44.dp)) {
        Text(CHANGE_SERVER, color = Palette.secondary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun AboveChangeServer(changeServer: (() -> Unit)?, television: Boolean, focus: TvBannerFocus, page: @Composable () -> Unit) {
    if (television) BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = maxWidth / 1920.dp
        if (changeServer != null && LocalScreenCovers.current?.covered != true)
            TvAction(Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp * scale).heightIn(min = 72.dp * scale)
                .onFocusChanged { focus.focused.value = it.hasFocus }, scale,
                contentPadding = PaddingValues(horizontal = 34.dp * scale), activate = changeServer) {
                Text(CHANGE_SERVER, color = it, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
            }
        page()
    } else Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f)) { page() }
        changeServer?.let { ChangeServerButton(it, Modifier.pageBottomClearance().padding(vertical = 12.dp)) }
    }
}
