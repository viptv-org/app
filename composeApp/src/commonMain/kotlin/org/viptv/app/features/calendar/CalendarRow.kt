package org.viptv.app.features.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.material3.Icon
import com.composables.icons.lucide.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.CardPicture
import org.viptv.app.components.PictureFrame
import org.viptv.app.components.textColumnWidth
import org.viptv.app.theme.Palette
import org.viptv.app.components.TextButton
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.allowsTruncation
import org.viptv.app.components.ClampedText
import org.viptv.app.connection.calendarClock

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CalendarRow(entry: CalendarEntry, phone: Boolean, television: Boolean, scale: Float,
    focus: () -> Unit, open: () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false,
    watch: ((CalendarEntry) -> Unit)? = null, nowMillis: Long = calendarClock().millis) {
    var focused by remember { mutableStateOf(false) }
    val status = entry.statusAt(nowMillis)
    val color = if ((focused || selected) && television) Palette.background else Palette.text
    val shape = RoundedCornerShape(if (phone) 16.dp else 18.dp * scale)
    Column(modifier.fillMaxWidth().clip(shape)
        .background(if ((focused || selected) && television) Palette.text else Palette.surface)
        .onFocusChanged { focused = it.isFocused; if (focused) focus() }.pointerClickable(onClick = open, shape = shape)
        .heightIn(min = if (phone) 100.dp else 0.dp)
        .padding(horizontal = if (phone) 12.dp else 28.dp * scale, vertical = if (phone) 10.dp else 12.dp * scale)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (phone) 12.dp else 28.dp * scale)) {
            Text(entry.time, Modifier.width(textColumnWidth(if (phone) 62.dp else 132.dp * scale)), fontSize = (if (phone) 12f else 26 * scale).sp,
                fontWeight = FontWeight.SemiBold, color = color)
            if ((entry.card.poster ?: entry.card.landscape) != null) CardPicture(entry.card, entry.card.title,
                Modifier.width(if (phone) 36.dp else 72.dp * scale).aspectRatio(2f / 3).clip(RoundedCornerShape(6.dp * scale)),
                PictureFrame.PosterThumbnail)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (phone) 4.dp else 8.dp * scale)) {
                Text(entry.card.title, Modifier.allowsTruncation("calendar show title in fixed-width row"), fontSize = (if (phone) 14f else 28 * scale).sp, fontWeight = FontWeight.SemiBold, color = color,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                entry.subtitle?.let { ClampedText(it, Modifier.allowsTruncation("calendar episode metadata in fixed-width row"), fontSize = (if (phone) 12f else 24 * scale).sp, color = color.copy(alpha = 0.7f), maxLines = 1) }
                if (phone && (status != null || entry.library || entry.watched)) FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    status?.let { status ->
                        Surface(shape = RoundedCornerShape(6.dp), color = if (entry.aired) Palette.raised else Palette.accent.copy(alpha = 0.14f)) {
                            Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(if (entry.aired) Lucide.Check else Lucide.Timer, null, Modifier.size(12.dp), tint = if (entry.aired) Palette.text else Palette.accent)
                                Text(status, fontSize = 11.sp, lineHeight = 14.sp, color = if (entry.aired) Palette.text else Palette.accent)
                            }
                        }
                    }
                    if (entry.watched) CalendarWatched(11f, CalendarWatchedTint)
                    if (entry.library) CalendarYourShow(11f, Palette.accent)
                } else if (!phone && (entry.library || entry.watched)) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp * scale)) {
                    if (entry.library) CalendarYourShow(20 * scale, if ((focused || selected) && television) color else Palette.accent)
                    if (entry.watched) CalendarWatched(20 * scale, if ((focused || selected) && television) color else CalendarWatchedTint)
                }
            }
            if (!phone) status?.let { Text(it, fontSize = (24 * scale).sp,
                color = if (entry.aired) color.copy(alpha = 0.7f) else Palette.accent) }
        }
        watch?.let { action -> entry.actionLabel()?.let { label ->
            TextButton(onClick = { action(entry) }, contentPadding = PaddingValues(vertical = 4.dp)) { Text(label) }
        } }
    }
}
