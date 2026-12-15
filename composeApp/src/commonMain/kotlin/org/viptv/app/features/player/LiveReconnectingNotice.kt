package org.viptv.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.TvLoadingIndicator
import org.viptv.app.theme.Palette

internal fun liveReconnectingLabel(channelName: String?): String {
    val clean = channelName?.trim().orEmpty()
    return if (clean.isEmpty()) "Reconnecting…" else "Reconnecting to $clean…"
}

@Composable
internal fun LiveReconnectingNotice(label: String, modifier: Modifier = Modifier) {
    Row(
        modifier
            .widthIn(max = 460.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.Black.copy(alpha = 0.72f))
            .padding(horizontal = 20.dp, vertical = 14.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator(Modifier.size(22.dp), color = Palette.text, strokeWidth = 2.5.dp)
        Text(
            label,
            color = Palette.text,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun BoxScope.TvLiveReconnecting(label: String, scale: Float, cancelHint: Boolean = false) {
    Column(
        Modifier
            .align(Alignment.Center)
            .widthIn(max = 1100.dp * scale)
            .clip(RoundedCornerShape(16.dp * scale))
            .background(Color.Black.copy(alpha = 0.72f))
            .padding(horizontal = 32.dp * scale, vertical = 22.dp * scale)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp * scale),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp * scale),
        ) {
            TvLoadingIndicator(Modifier.size(44.dp * scale), scale)
            Text(
                label,
                color = Palette.text,
                fontSize = (28 * scale).sp,
                lineHeight = (38 * scale).sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (cancelHint) {
            Text(
                CancelHint,
                color = Palette.tertiary,
                fontSize = (22 * scale).sp,
                lineHeight = (30 * scale).sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}
