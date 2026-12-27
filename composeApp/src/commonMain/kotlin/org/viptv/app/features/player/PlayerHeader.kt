package org.viptv.app.features.player

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.theme.Palette

internal val PlayerHeaderPadding = 24.dp
internal val PlayerHeaderSpacing = 12.dp
internal val PlayerHeaderHeight: Dp = PlayerHeaderPadding * 2 + 44.dp

@Composable
internal fun PlayerHeaderName(text: String) {
    Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
internal fun PlayerHeaderSubtitle(text: String) {
    Text(text, fontSize = 12.sp, color = Palette.secondary)
}
