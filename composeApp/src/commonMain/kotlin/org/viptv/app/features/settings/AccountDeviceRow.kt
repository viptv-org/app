package org.viptv.app.features.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Ellipsis
import com.composables.icons.lucide.Lucide
import org.viptv.app.components.AccessibleIconButton
import org.viptv.app.components.OutlinedButton
import org.viptv.app.components.TitleActionRow
import org.viptv.app.components.buttonHeight
import org.viptv.app.components.dangerButtonColors
import org.viptv.app.components.pageRow
import org.viptv.app.connection.AccountDevice
import org.viptv.app.theme.Palette

@Composable
internal fun DeviceIconTile(device: AccountDevice, size: Dp = 40.dp, tint: Color = Palette.text, fill: Color = Palette.text.copy(alpha = .08f)) {
    Box(Modifier.size(size).background(fill, RoundedCornerShape(size / 4)), contentAlignment = Alignment.Center) {
        Icon(device.platform().glyph.icon, null, Modifier.size(size / 2), tint)
    }
}

@Composable
internal fun AccountDeviceRow(device: AccountDevice, now: Long, clock24: Boolean, compact: Boolean, focus: FocusRequester,
    rename: (() -> Unit)?, signOut: (() -> Unit)?, more: () -> Unit) {
    val activity = device.activityLine(now, clock24)
    val body: @Composable (Modifier) -> Unit = { modifier ->
        Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            DeviceIconTile(device)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(device.displayName(), fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                Text(device.platformLine(), color = Palette.secondary, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (compact) FlowRow {
                    activity.forEachIndexed { index, part ->
                        Text(if (index < activity.lastIndex) "$part · " else part, color = Palette.tertiary, fontSize = 13.sp,
                            lineHeight = 18.sp, fontWeight = FontWeight.Medium)
                    }
                } else Text(activity.joinToString(" · "), color = Palette.tertiary, fontSize = 13.sp, lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    if (compact) {
        Row(Modifier.pageRow().fillMaxWidth().heightIn(min = 72.dp)
            .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            body(Modifier.weight(1f))
            if (rename != null || signOut != null)
                AccessibleIconButton(Lucide.Ellipsis, "More", more, Modifier.focusRequester(focus))
        }
    } else {
        TitleActionRow(
            title = { body(Modifier.fillMaxWidth()) },
            modifier = Modifier.pageRow().fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            spacing = 14.dp,
            titleMinWidth = 80.dp,
            actions = {
                rename?.let { DeviceInlineAction("Rename", Modifier.focusRequester(focus), click = it) }
                signOut?.let { DeviceInlineAction("Sign out", if (rename == null) Modifier.focusRequester(focus) else Modifier, danger = true, click = it) }
            },
        )
    }
}

private val InlineActionLineHeight = 20.sp

@Composable
internal fun DeviceInlineAction(label: String, modifier: Modifier = Modifier, danger: Boolean = false, enabled: Boolean = true,
    click: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val labelHeight = with(LocalDensity.current) { InlineActionLineHeight.toDp() }
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        OutlinedButton(click, modifier.buttonHeight(maxOf(32.dp, labelHeight)).onFocusChanged { focused = it.isFocused }, enabled = enabled,
            contentPadding = PaddingValues(horizontal = 14.dp), shape = RoundedCornerShape(10.dp),
            border = BorderStroke(if (focused) 2.dp else 1.dp, Palette.text.copy(alpha = if (focused) .9f else .14f)),
            colors = if (danger) dangerButtonColors() else ButtonDefaults.outlinedButtonColors(contentColor = Palette.text)) {
            Text(label, fontSize = 13.sp, lineHeight = InlineActionLineHeight, fontWeight = FontWeight.Bold)
        }
    }
}
