package org.viptv.app.features.calendar

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import org.viptv.app.components.TvAction
import org.viptv.app.components.onFocusLook
import org.viptv.app.components.readsInFull
import org.viptv.app.components.textColumnWidth
import org.viptv.app.connection.calendarClock
import org.viptv.app.theme.Palette

@Composable
internal fun TvCalendarRow(entry: CalendarEntry, scale: Float, selected: Boolean, first: FocusRequester?, up: FocusRequester?, right: FocusRequester,
    focus: () -> Unit, open: () -> Unit, modifier: Modifier = Modifier, nowMillis: Long = calendarClock().millis) {
    var focused by remember { mutableStateOf(false) }
    TvAction(modifier.fillMaxWidth().heightIn(min = 132.dp * scale).onFocusLook { focused = it }.onFocusChanged { if (it.isFocused) focus() }
        .focusProperties { if (up != null) this.up = up; this.right = right }, scale, primary = selected, requester = first, activate = open,
        background = Color.White.copy(alpha = .06f), cornerRadius = 18.dp * scale, arrangement = Arrangement.Start,
        contentPadding = PaddingValues(horizontal = 28.dp * scale)) { color ->
        val secondary = if (color == Palette.background) Color(0xFF4A4945) else Palette.secondary
        Text(entry.time, Modifier.width(textColumnWidth(120.dp * scale)), color = color, fontSize = (28 * scale).sp, lineHeight = (34 * scale).sp,
            fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.width(28.dp * scale))
        AsyncImage(entry.card.poster ?: entry.card.landscape, entry.card.title, Modifier.size(72.dp * scale, 108.dp * scale)
            .clip(RoundedCornerShape(8.dp * scale)), contentScale = ContentScale.Crop)
        Spacer(Modifier.width(28.dp * scale))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp * scale)) {
            Text(entry.card.title, Modifier.readsInFull(focused), color = color, fontSize = (30 * scale).sp, lineHeight = (36 * scale).sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            entry.subtitle?.let { Text(it, Modifier.readsInFull(focused), color = secondary, fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis) }
            if (entry.library || entry.watched) Row(horizontalArrangement = Arrangement.spacedBy(18.dp * scale)) {
                if (entry.library) CalendarYourShow(20 * scale, if (color == Palette.background) color else Palette.accent)
                if (entry.watched) CalendarWatched(20 * scale, if (color == Palette.background) color else CalendarWatchedTint)
            }
        }
        entry.statusAt(nowMillis)?.let { Text(it, Modifier.padding(start = 16.dp * scale).widthIn(max = 220.dp * scale),
            color = if (entry.aired) secondary else Palette.accent, maxLines = 2, overflow = TextOverflow.Ellipsis,
            fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp, fontWeight = FontWeight.Bold) }
    }
}
