package org.viptv.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import kotlin.math.ceil
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.pointerSelectable
import org.viptv.app.components.insetFocusOutline
import org.viptv.app.theme.Palette

@Composable
internal fun trackRowPadding(minimumHeight: Dp, title: TextUnit, detail: TextUnit, least: Dp = 0.dp): Dp = with(LocalDensity.current) {
    ((minimumHeight.roundToPx() - ceil(title.toPx()).toInt() - ceil(detail.toPx()).toInt()) / 2).toDp().coerceAtLeast(least)
}

@Composable
internal fun PlaybackTrackRow(primary: String, secondary: String?, selected: Boolean, modifier: Modifier = Modifier,
    pending: Boolean = false, error: String? = null, retry: (() -> Unit)? = null, action: Boolean = false, enabled: Boolean = true, minimumHeight: Dp = 48.dp, expanded: Boolean? = null,
    choose: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val highlighted = selected
    Row(modifier.fillMaxWidth().heightIn(min = minimumHeight).onFocusChanged { focused = it.isFocused }
        .insetFocusOutline(focused, 8.dp, width = 2.dp)
        .background(if (highlighted) Color.White.copy(alpha = .1f) else Color.Transparent, RoundedCornerShape(8.dp))
        .then(if (!enabled) Modifier.semantics { disabled() }
            else if (action) Modifier.pointerClickable(role = Role.Button, onClick = choose, shape = RoundedCornerShape(8.dp))
            else Modifier.pointerSelectable(highlighted, role = Role.RadioButton, onClick = choose, shape = RoundedCornerShape(8.dp)))
        .then(if (expanded == null) Modifier else Modifier.semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" })
        .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(24.dp), contentAlignment = Alignment.CenterStart) {
            when {
                pending -> CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Palette.text)
                selected -> Icon(Lucide.Check, null, Modifier.size(16.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(vertical = trackRowPadding(minimumHeight, 18.sp, 16.sp, least = 6.dp)), verticalArrangement = Arrangement.Center) {
            Text(primary, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (enabled) Palette.text else Palette.tertiary,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
            if (secondary != null) {
                Text(secondary, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = Palette.secondary)
            }
            if (error != null) Text(error, fontSize = 12.sp, lineHeight = 16.sp, color = Palette.danger)
        }
        if (expanded != null) Icon(if (expanded) Lucide.ChevronDown else Lucide.ChevronRight, null, Modifier.size(18.dp), tint = Palette.secondary)
        if (error != null && retry != null) {
            Spacer(Modifier.width(12.dp))
            Text("Try again", Modifier.heightIn(min = 44.dp).wrapContentHeight().pointerClickable(role = Role.Button, onClick = retry, shape = RoundedCornerShape(4.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp), fontSize = 12.sp, lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold, color = Palette.accent)
        }
    }
}
