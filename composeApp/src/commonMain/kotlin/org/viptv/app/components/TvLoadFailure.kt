package org.viptv.app.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.theme.Palette

internal const val LOAD_RETRY = "Try again"

@Composable
internal fun TvLoadFailure(message: String?, retry: (() -> Unit)?, scale: Float, modifier: Modifier = Modifier,
    title: String? = null, icon: ImageVector? = null, requester: FocusRequester? = null) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(20.dp * scale)) {
        icon?.let { Icon(it, null, Modifier.size(44.dp * scale), tint = Palette.secondary) }
        title?.let { Text(it, fontSize = (32 * scale).sp, lineHeight = (40 * scale).sp, fontWeight = FontWeight.Bold) }
        message?.let { TvFailureMessage(it, scale, color = if (title == null) Palette.danger else Palette.secondary) }
        retry?.let { TvFailureAction(LOAD_RETRY, scale, requester = requester, activate = it) }
    }
}

@Composable
internal fun TvFailureMessage(message: String, scale: Float, modifier: Modifier = Modifier, color: Color = Palette.danger,
    textAlign: TextAlign? = null) {
    Text(message, modifier, color = color, fontSize = (26 * scale).sp, lineHeight = (38 * scale).sp, textAlign = textAlign)
}

@Composable
internal fun TvFailureAction(label: String, scale: Float, modifier: Modifier = Modifier, requester: FocusRequester? = null,
    activate: () -> Unit) {
    TvAction(modifier.heightIn(min = 72.dp * scale).widthIn(min = 260.dp * scale), scale, requester = requester, activate = activate,
        contentPadding = PaddingValues(horizontal = 34.dp * scale)) { ink ->
        Text(label, color = ink, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
    }
}
