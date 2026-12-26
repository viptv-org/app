package org.viptv.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.tvBackdropBlur
import org.viptv.app.state.AppNotice
import org.viptv.app.theme.Palette

internal const val playerNoticeMillis = 4_000L
internal const val PlayerNoticeTag = "player-notice"
internal val PhoneLandscapeNoticeTop = 76.dp
internal val PhoneNoticeTop = 160.dp
internal val PhoneNoticeMaxWidth = 358.dp

internal fun AppNotice.unlessInPanel(open: Boolean) = takeUnless { open && it.target != null }

@Composable
internal fun BoxScope.PlayerNoticePill(text: String, television: Boolean, phone: Boolean, topInset: Dp, scale: Float = 1f) {
    if (television) {
        val shape = RoundedCornerShape(32.dp * scale)
        val belowTitle = 150.dp * scale * LocalDensity.current.fontScale.coerceAtLeast(1f)
        Row(Modifier.align(Alignment.TopCenter).padding(top = belowTitle, start = 32.dp, end = 32.dp)
            .heightIn(min = 64.dp * scale).widthIn(max = 1100.dp * scale).clip(shape).tvBackdropBlur(16.dp * scale)
            .background(Color(0xFF161618).copy(alpha = .92f)).border(2.dp * scale, Color.White.copy(alpha = .1f), shape)
            .testTag(PlayerNoticeTag).semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 30.dp * scale, vertical = 12.dp * scale), verticalAlignment = Alignment.CenterVertically) {
            Text(text, color = Palette.text, fontSize = (24 * scale).sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
    } else {
        BoxWithConstraints(Modifier.align(Alignment.TopCenter).fillMaxWidth()) {
            val short = phone && maxHeight < 600.dp
            val shape = RoundedCornerShape(20.dp)
            Row(Modifier.align(Alignment.TopCenter)
                .padding(top = if (short) PhoneLandscapeNoticeTop + topInset else PhoneNoticeTop, start = 16.dp, end = 16.dp)
                .heightIn(min = 40.dp).widthIn(max = if (phone) PhoneNoticeMaxWidth else 560.dp)
                .clip(shape).background(Color(0xFF161618).copy(alpha = .90f))
                .border(1.dp, Color.White.copy(alpha = .07f), shape)
                .testTag(PlayerNoticeTag).semantics { liveRegion = LiveRegionMode.Polite }
                .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(text, color = Palette.text, fontSize = 13.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium,
                    maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
