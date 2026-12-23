package org.viptv.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.tvBackdropBlur
import org.viptv.app.theme.Palette

internal const val playerNoticeMillis = 4_000L
internal const val PlayerNoticeTag = "player-notice"

@Composable
internal fun BoxScope.PlayerNoticePill(text: String, television: Boolean, scale: Float = 1f) {
    if (television) {
        val shape = RoundedCornerShape(32.dp * scale)
        Row(Modifier.align(Alignment.TopCenter).padding(top = 150.dp * scale).height(64.dp * scale)
            .widthIn(max = 1100.dp * scale).clip(shape).tvBackdropBlur(16.dp * scale)
            .background(Color(0xFF161618).copy(alpha = .92f)).border(2.dp * scale, Color.White.copy(alpha = .1f), shape)
            .padding(horizontal = 30.dp * scale).testTag(PlayerNoticeTag)
            .semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
            Text(text, color = Palette.text, fontSize = (24 * scale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    } else {
        val shape = RoundedCornerShape(20.dp)
        Row(Modifier.align(Alignment.TopCenter).padding(top = 160.dp, start = 16.dp, end = 16.dp).height(40.dp)
            .clip(shape).background(Color(0xFF161618).copy(alpha = .90f)).border(1.dp, Color.White.copy(alpha = .07f), shape)
            .padding(horizontal = 16.dp).testTag(PlayerNoticeTag)
            .semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
            Text(text, color = Palette.text, fontSize = 13.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}
