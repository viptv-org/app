package org.viptv.app.features.calendar

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Bookmark
import com.composables.icons.lucide.CircleCheck
import com.composables.icons.lucide.Lucide

internal val CalendarWatchedTint = Color(0xFF34C759)

@Composable
internal fun CalendarYourShow(size: Float, color: Color, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy((size * 0.3f).dp)) {
        Icon(Lucide.Bookmark, null, Modifier.size((size * 0.95f).dp), tint = color)
        Text("Your show", color = color, fontSize = size.sp, lineHeight = (size * 1.25f).sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
internal fun CalendarWatched(size: Float, color: Color, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy((size * 0.3f).dp)) {
        Icon(Lucide.CircleCheck, null, Modifier.size((size * 0.95f).dp), tint = color)
        Text("Watched", color = color, fontSize = size.sp, lineHeight = (size * 1.25f).sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
