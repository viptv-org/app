package org.viptv.app.features.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.ChevronLeft
import com.composables.icons.lucide.ChevronRight
import com.composables.icons.lucide.Lucide
import org.viptv.app.components.AccessibleIconButton
import org.viptv.app.components.edgeToEdgeScroll
import org.viptv.app.components.pointerSelectable
import org.viptv.app.theme.Palette

private val MonthWeekdays = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

@Composable
internal fun CalendarDates(days: List<CalendarDay>, entries: List<CalendarEntry>, selected: String?, phone: Boolean,
    scale: Float, gutter: Dp = 0.dp, showAll: (() -> Unit)? = null, choose: (String) -> Unit) {
    val releaseDays = remember(entries) { entries.map { it.day }.toSet() }
    if (phone || days.size > 7) {
        val scroll = rememberScrollState()
        val density = LocalDensity.current
        LaunchedEffect(days, selected) {
            val targetId = selected ?: days.firstOrNull { it.label == CALENDAR_TODAY }?.id
            val index = days.indexOfFirst { it.id == targetId }
            if (index > 2) {
                val stepPx = with(density) { 52.dp.roundToPx() }
                scroll.scrollTo(((index - 2) * stepPx).coerceIn(0, scroll.maxValue))
            } else if (index >= 0) {
                scroll.scrollTo(0)
            }
        }
        org.viptv.app.components.TvFocusScroll(horizontal = true) {
            Row(Modifier.fillMaxWidth().edgeToEdgeScroll(scroll, gutter), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (!phone && showAll != null) {
                    val allActive = selected == null
                    val shape = RoundedCornerShape(16.dp)
                    Box(Modifier.height(64.dp).background(if (allActive) Palette.text else Palette.surface, shape)
                        .pointerSelectable(allActive, role = Role.Tab, shape = shape, onClick = showAll)
                        .padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                        Text("All month", fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                            color = if (allActive) Palette.background else Palette.text, maxLines = 1)
                    }
                }
                days.forEach { day ->
                    val active = selected == day.id
                    val isToday = day.label == CALENDAR_TODAY
                    val hasEntries = day.id in releaseDays
                    val shape = RoundedCornerShape(16.dp)
                    val fill = when {
                        active -> Palette.text
                        isToday -> Palette.accent.copy(alpha = 0.14f)
                        else -> Color.Transparent
                    }
                    val border = if (isToday && !active) Modifier.border(1.5.dp, Palette.accent, shape) else Modifier
                    Column(Modifier.width(44.dp).background(fill, shape).then(border)
                        .pointerSelectable(active, role = Role.Tab, shape = shape) { choose(day.id) }
                        .padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(day.weekday, fontSize = 10.sp, lineHeight = 12.sp,
                            fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                            color = when {
                                active -> Palette.background
                                isToday -> Palette.accent
                                else -> Palette.secondary
                            })
                        Text(day.number, fontSize = 15.sp, lineHeight = 18.sp,
                            fontWeight = if (active || isToday) FontWeight.Bold else FontWeight.Normal,
                            color = if (active) Palette.background else Palette.text)
                        Text(if (hasEntries) "•" else " ", fontSize = 12.sp, lineHeight = 10.sp,
                            color = when {
                                active && isToday -> Palette.accent
                                active -> Palette.background
                                hasEntries -> Palette.accent
                                else -> Palette.secondary
                            })
                    }
                }
            }
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val style = LocalTextStyle.current.merge(TextStyle(fontSize = (24 * scale).sp, lineHeight = (32 * scale).sp))
        val column = maxWidth / days.size
        val columnPx = with(density) { column.roundToPx() }
        val padPx = with(density) { (24.dp * scale).roundToPx() * 2 }
        Row(Modifier.fillMaxWidth()) {
            days.forEach { day ->
                val active = selected == day.id
                val isToday = day.label == CALENDAR_TODAY
                val label = if (measurer.measure(day.label, style, maxLines = 1, softWrap = false).size.width + padPx <= columnPx)
                    day.label else day.weekday
                val shape = RoundedCornerShape(30.dp * scale)
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(label, Modifier.background(if (active) Palette.text else if (isToday) Palette.accent.copy(alpha = 0.14f) else Color.Transparent, shape)
                        .pointerSelectable(active, role = Role.Tab, shape = shape) { choose(day.id) }.padding(horizontal = 24.dp * scale, vertical = 16.dp * scale),
                        fontSize = (24 * scale).sp, lineHeight = (32 * scale).sp,
                        color = if (active) Palette.background else if (isToday) Palette.accent else Palette.secondary)
                }
            }
        }
    }
}

@Composable
internal fun CalendarMonthGrid(monthLabel: String, days: List<CalendarDay>, entries: List<CalendarEntry>,
    selected: String?, choose: (String) -> Unit, showAll: () -> Unit, modifier: Modifier = Modifier,
    month: Int = 0, shift: ((Int) -> Unit)? = null) {
    val releaseDays = remember(entries) { entries.map { it.day }.toSet() }
    val leading = ((days.firstOrNull()?.dayOfWeek ?: 1) - 1).coerceIn(0, 6)
    val cells = remember(days, leading) {
        val raw = List<CalendarDay?>(leading) { null } + days
        val remainder = raw.size % 7
        if (remainder == 0) raw else raw + List(7 - remainder) { null }
    }
    val weeks = remember(cells) { cells.chunked(7) }
    val containerShape = RoundedCornerShape(16.dp)
    Column(modifier.clip(containerShape).background(Palette.surface)
        .border(1.dp, Color.White.copy(alpha = 0.08f), containerShape).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (shift != null) MonthStep(Lucide.ChevronLeft, CALENDAR_PREVIOUS_MONTH, month > -CALENDAR_MONTH_LIMIT) { shift(-1) }
                Text(monthLabel, Modifier.widthIn(min = 112.dp), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Palette.text,
                    textAlign = TextAlign.Center, maxLines = 1)
                if (shift != null) MonthStep(Lucide.ChevronRight, CALENDAR_NEXT_MONTH, month < CALENDAR_MONTH_LIMIT) { shift(1) }
            }
            val allActive = selected == null
            val pillShape = RoundedCornerShape(999.dp)
            Box(Modifier.clip(pillShape).background(if (allActive) Palette.text else Palette.raised)
                .pointerSelectable(allActive, role = Role.Tab, shape = pillShape, onClick = showAll)
                .padding(horizontal = 10.dp, vertical = 5.dp)) {
                Text("All month", fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                    color = if (allActive) Palette.background else Palette.text, maxLines = 1)
            }
        }
        Row(Modifier.fillMaxWidth()) {
            MonthWeekdays.forEach { name ->
                Text(name, Modifier.weight(1f), fontSize = 11.sp, fontWeight = FontWeight.Medium,
                    color = Palette.secondary, textAlign = TextAlign.Center, maxLines = 1)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            weeks.forEach { week ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    week.forEach { day ->
                        if (day == null) {
                            Spacer(Modifier.weight(1f).height(40.dp))
                        } else {
                            val active = selected == day.id
                            val isToday = day.label == CALENDAR_TODAY
                            val hasReleases = day.id in releaseDays
                            val cellShape = RoundedCornerShape(10.dp)
                            val fill = when {
                                active -> Palette.text
                                isToday -> Palette.accent.copy(alpha = 0.16f)
                                else -> Color.Transparent
                            }
                            val border = if (isToday && !active) Modifier.border(1.5.dp, Palette.accent, cellShape) else Modifier
                            Column(Modifier.weight(1f).height(40.dp).clip(cellShape).background(fill).then(border)
                                .semantics { contentDescription = "${day.label}, ${day.fullDate}" }
                                .pointerSelectable(active, role = Role.Tab, shape = cellShape) { choose(day.id) },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center) {
                                Text(day.number, fontSize = 13.sp, lineHeight = 16.sp,
                                    fontWeight = if (active || isToday) FontWeight.Bold else FontWeight.Medium,
                                    color = when {
                                        active -> Palette.background
                                        isToday -> Palette.accent
                                        else -> Palette.text
                                    })
                                Spacer(Modifier.height(2.dp))
                                Box(Modifier.size(4.dp).clip(CircleShape).background(
                                    if (!hasReleases) Color.Transparent
                                    else if (active) Palette.background
                                    else Palette.accent
                                ))
                            }
                        }
                    }
                }
            }
        }
        val count = entries.size
        Text(if (count == 1) "1 release this month" else "$count releases this month",
            fontSize = 12.sp, color = Palette.secondary)
    }
}

@Composable
private fun MonthStep(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    AccessibleIconButton(icon, label, onClick, Modifier.size(40.dp), enabled = enabled, wash = null,
        tint = if (enabled) Palette.text else Palette.secondary.copy(alpha = .38f))
}
