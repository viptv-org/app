package org.viptv.app.features.live

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.components.allowsTruncation
import org.viptv.app.components.OwnFocusTreatment
import org.viptv.app.theme.Palette
import org.viptv.app.components.pointerClickable

@Composable
internal fun LiveProgramCell(program: LiveProgram, modifier: Modifier, focus: () -> Unit, activate: () -> Unit, selected: Boolean = false) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    val foreground = if (focused) Palette.background else Palette.text
    // The fill is the cell's focus treatment; Material's focus layer would double it.
    OwnFocusTreatment { Box(modifier.clip(shape)
        .background(if (focused) Palette.text else if (selected) Palette.surface3 else Palette.raised)
        .then(if (selected && !focused) Modifier.border(1.5.dp, Palette.accent, shape) else Modifier)
        .onFocusChanged { focused = it.isFocused; if (it.isFocused) focus() }.pointerClickable(onClick = activate, shape = shape)) {
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 12.dp), verticalArrangement = Arrangement.Center) {
            Text(program.title, Modifier.allowsTruncation("EPG programme title clamped to time slot"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                color = foreground, maxLines = 1, overflow = TextOverflow.Ellipsis, lineHeight = 16.sp)
            Text(liveTime(program.start), fontSize = 10.sp, lineHeight = 14.sp, color = if (focused) Palette.background.copy(alpha = 0.72f) else Palette.secondary)
        }
    } }
}
