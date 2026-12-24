package org.viptv.app.features.entry

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.TextButton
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
        "Your downloads stay on $here.".takeIf { downloads }).joinToString(" ")
}

@Composable
internal fun ChangeServerButton(changeServer: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(changeServer, modifier.heightIn(min = 44.dp)) {
        Text(CHANGE_SERVER, color = Palette.secondary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}
