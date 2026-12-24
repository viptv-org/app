package org.viptv.app.features.calendar

import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.ReleaseRowSkeleton
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.FocusScrollRow
import org.viptv.app.components.ListPageState
import org.viptv.app.components.LocalTvScale
import org.viptv.app.components.PageRestore
import org.viptv.app.components.PageStateLayout
import org.viptv.app.components.PageRestoreState
import org.viptv.app.components.TvAction
import org.viptv.app.components.pageAnchor
import org.viptv.app.components.rememberPageRestore
import org.viptv.app.components.rememberTvTabPage
import org.viptv.app.components.tvTabPage
import org.viptv.app.state.Screen
import org.viptv.app.components.listPageState
import org.viptv.app.components.tvRingReach
import org.viptv.app.components.tvRingRoom
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

internal data class TvCalendarAction(val label: String, val target: Card, val providerLabel: String? = null)

@Composable
internal fun TvCalendarScreen(days: List<CalendarDay>, entries: List<CalendarEntry>, open: (Card) -> Unit,
    manage: () -> Unit, actions: Map<String, TvCalendarAction> = emptyMap(), watch: (Card) -> Unit = open, available: Boolean = true, busy: Boolean = false, error: String? = null,
    type: String = CALENDAR_DEFAULT_TYPE, week: Int = 0, controls: Boolean = false,
    categoryChanged: (String) -> Unit = {}, weekChanged: (Int) -> Unit = {}, watchRelease: ((CalendarEntry) -> Unit)? = null,
    filter: CalendarFilter? = null, filterChanged: (CalendarFilter) -> Unit = {}, openEntry: ((CalendarEntry) -> Unit)? = null,
    notice: String? = null, restore: PageRestoreState = rememberPageRestore("calendar"), retry: () -> Unit = {},
    nowMillis: Long = rememberCalendarClock().millis, month: Int = 0, monthLabel: String? = null,
    monthChanged: ((Int) -> Unit)? = null) {
    val monthly = monthChanged != null && monthLabel != null
    val choose = calendarOpener(open, openEntry)
    val byDay = remember(entries) { entries.groupBy { it.day } }
    val todayDay = remember(days) { days.firstOrNull { it.label == CALENDAR_TODAY } }
    var chosen by rememberSaveable(days) { mutableStateOf<String?>(null) }
    val activeDay = chosen?.takeIf { id -> days.any { it.id == id } }
        ?: todayDay?.id
        ?: (if (monthly) days.firstOrNull { byDay[it.id]?.isNotEmpty() == true }?.id else null)
        ?: days.firstOrNull()?.id
    val visible = byDay[activeDay].orEmpty()
    val pageState = listPageState(visible.size, busy, error)
    val byId = remember(visible) { visible.associateBy { it.id } }
    val date = remember { FocusRequester() }; val preview = remember { FocusRequester() }; val typeChip = remember { FocusRequester() }
    val rows = rememberPageListState()
    val returning = remember { restore.lastKey != null }
    val tabPage = rememberTvTabPage(Screen.Calendar, if (controls) typeChip else date)
    val noticeRow = if (notice != null) 1 else 0
    val anchored = restore.landing(visible.size) { visible[it].id }
    var focusedId by remember { mutableStateOf<String?>(null) }
    var landing by remember { mutableStateOf(returning) }
    val focused = anchored?.takeIf { landing }?.let(visible::get) ?: byId[focusedId] ?: visible.firstOrNull()
    val focusRow: (String?) -> Unit = { focusedId = it; landing = false }
    val rowFocus = remember(activeDay) { mutableMapOf<String, FocusRequester>() }
    val selectedRow = focused?.let { rowFocus.getOrPut(it.id) { FocusRequester() } }
    val shiftMonth: ((Int) -> Unit)? = if (!monthly) null else monthChanged?.let { onMonth ->
        { change ->
            if (change == 0 && month == 0) {
                todayDay?.id?.let { chosen = it; focusRow(null); rows.requestScrollToItem(0) }
            } else {
                onMonth(change)
            }
        }
    }
    PageRestore(rows, restore, claimOnEntry = returning, stayOnNav = tabPage.enteredFromNav, target = { restore.landing(visible.size) { visible[it].id }?.plus(noticeRow) })
    BoxWithConstraints(Modifier.fillMaxSize().tvTabPage(tabPage, restore) { focusRow(null); rows.scrollToItem(0) }) {
        val scale = maxWidth / 1920.dp
        val pageHeight = maxHeight
        if(controls)Box(Modifier.offset(96.dp*scale,8.dp*scale).width(1728.dp*scale).then(tabPage.topControls()).focusGroup()){
            CompositionLocalProvider(LocalTvScale provides scale) {
                CalendarControls(type,week,true,scale,categoryChanged,weekChanged,
                    range = days.takeIf{it.isNotEmpty()}?.let{"${it.first().fullDate} – ${it.last().fullDate}"},
                    filter = filter, filterChanged = filterChanged, entry = typeChip, down = date,
                    month = month, monthLabel = monthLabel, monthChanged = shiftMonth,
                    todayAway = month != 0 || activeDay != todayDay?.id)
            }
        }
        // onEnter also catches the restore's focus request; only a first visit sends it to the day rail.
        Box(Modifier.fillMaxSize().focusProperties { onEnter = { if (!returning) { if (days.isNotEmpty()) date.requestFocus() else if (controls) typeChip.requestFocus() } } }.focusGroup()) {
        val railY=if(controls)90.dp*scale else 8.dp*scale
        val contentY=if(controls)200.dp*scale else 118.dp*scale
        val dayScroll = rememberScrollState()
        val density = LocalDensity.current
        if (monthly) {
            LaunchedEffect(days, activeDay) {
                val index = days.indexOfFirst { it.id == activeDay }
                if (index > 2) {
                    val stepPx = with(density) { (150.dp * scale).roundToPx() }
                    dayScroll.scrollTo(((index - 2) * stepPx).coerceIn(0, dayScroll.maxValue))
                } else if (index >= 0) {
                    dayScroll.scrollTo(0)
                }
            }
        }
        val railModifier = Modifier.offset(96.dp * scale, railY)
            .then(if (monthly) Modifier.width(1728.dp * scale) else Modifier)
            .then(if (controls) Modifier else tabPage.topControls())
            .focusProperties { onEnter = { date.requestFocus() } }.focusGroup()
        val dayChips: @Composable RowScope.() -> Unit = {
            days.forEach { day ->
                val isToday = day.label == CALENDAR_TODAY
                val hasEntries = byDay[day.id]?.isNotEmpty() == true
                val chipLabel = if (isToday) CALENDAR_TODAY else if (monthly) "${day.weekday} ${day.number}" else day.label
                TvAction(Modifier.heightIn(min = 64.dp * scale).focusProperties { if (selectedRow != null) down = selectedRow; if(controls)up=typeChip }, scale,
                    primary = activeDay == day.id, requester = if (activeDay == day.id) date else null,
                    selected = activeDay == day.id,
                    activate = { chosen = day.id; focusRow(null); rows.requestScrollToItem(0) }, cornerRadius = 32.dp * scale,
                    background = when {
                        activeDay == day.id -> Palette.raised
                        isToday -> Palette.accent.copy(alpha = 0.16f)
                        else -> androidx.compose.ui.graphics.Color.Transparent
                    }, contentPadding = PaddingValues(horizontal = 26.dp * scale)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp * scale)) {
                        Text(chipLabel, color = if (it == Palette.background) it else if (isToday) Palette.accent else Palette.secondary,
                            fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                        if (monthly && hasEntries) {
                            Box(Modifier.size(8.dp * scale).clip(CircleShape)
                                .background(if (it == Palette.background) it else Palette.accent))
                        }
                    }
                }
            }
        }
        val dayGap = Arrangement.spacedBy(10.dp * scale)
        if (monthly) FocusScrollRow(dayScroll, railModifier, dayGap, tvScale = scale, content = dayChips)
        else Row(railModifier, dayGap, content = dayChips)
        val pageFocus = remember { FocusRequester() }
        if (pageState == ListPageState.Empty && entries.isEmpty())
            CalendarStatus(available, manage, Modifier.fillMaxSize(), PageStateLayout.Tv, scale, pageFocus, enabled = !busy)
        else LazyColumn(Modifier.offset(96.dp * scale, contentY).width(1100.dp * scale)
            .height((pageHeight - contentY).coerceAtLeast(0.dp)).tvRingRoom(tvRingReach(scale), horizontal = false), state = rows,
            contentPadding = PaddingValues(vertical = tvRingReach(scale)), verticalArrangement = Arrangement.spacedBy(18.dp * scale)) {
            notice?.let { message -> item(key = "notice") { Text(message, color = Palette.secondary, fontSize = (24 * scale).sp) } }
            itemsIndexed(visible, key = { _, entry -> entry.id }) { index, entry ->
                TvCalendarRow(entry, scale, focused?.id == entry.id, rowFocus.getOrPut(entry.id) { FocusRequester() },
                    if (index == 0) date else null, preview, { focusRow(entry.id) }, { restore.mark(entry.id, index); choose(entry) },
                    modifier = Modifier.pageAnchor(restore, entry.id, index, target = anchored == index), nowMillis = nowMillis)
            }
            if (pageState == ListPageState.Loading) item(key = "loading") { ReleaseRowSkeleton(false, scale = scale) }
            else if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.accent) }
            error?.let { message ->
                item {
                    if (pageState == ListPageState.Failed) TvCalendarFailure(message, retry, scale)
                    else Text(message, color = Palette.danger)
                }
            }
            if (pageState == ListPageState.Empty) item(key = "empty") {
                Text(calendarEmptyDay(filter.takeIf { notice == null }), color = Palette.secondary,
                    fontSize = (24 * scale).sp, lineHeight = (32 * scale).sp)
            }
        }
        focused?.let { entry ->
            val releaseAction=if(watchRelease!=null)entry.actionLabel()?.let{TvCalendarAction(it,entry.card,null)}else null
            TvCalendarPreview(entry, actions[entry.id] ?: releaseAction, scale, preview, selectedRow, date, { choose(entry) },
                if(releaseAction!=null&&watchRelease!=null){{ _: Card -> watchRelease(entry) }}else watch,contentY)
        }
        }
    }
}

@Composable
private fun TvCalendarFailure(reason: String, retry: () -> Unit, scale: Float) {
    Column(verticalArrangement = Arrangement.spacedBy(24.dp * scale)) {
        Text(CALENDAR_FAILED_TITLE, fontSize = (32 * scale).sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        Text(reason, color = Palette.secondary, fontSize = (24 * scale).sp, lineHeight = (32 * scale).sp)
        TvAction(Modifier.heightIn(min = 64.dp * scale).width(280.dp * scale), scale, primary = true, activate = retry,
            contentPadding = PaddingValues(horizontal = 24.dp * scale)) {
            Text(CALENDAR_RETRY, color = it, fontSize = (24 * scale).sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        }
    }
}
