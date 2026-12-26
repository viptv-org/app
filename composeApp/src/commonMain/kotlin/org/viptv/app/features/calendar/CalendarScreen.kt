package org.viptv.app.features.calendar

import org.viptv.app.components.CardPicture
import org.viptv.app.components.withFrameTimeoutOrNull
import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.connection.CalendarClock
import org.viptv.app.connection.calendarClock
import org.viptv.app.connection.calendarMonthWindow
import org.viptv.app.connection.calendarWindow
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import org.viptv.app.components.Button
import org.viptv.app.components.buttonHeight
import org.viptv.app.components.bleedHorizontally
import org.viptv.app.components.ListPageState
import org.viptv.app.components.PageRestore
import org.viptv.app.components.ReleaseRowSkeleton
import org.viptv.app.components.pageBottomMargin
import org.viptv.app.components.pageAnchor
import org.viptv.app.components.rememberPageRestore
import org.viptv.app.components.LocalReducedMotion
import org.viptv.app.components.pageGutter
import org.viptv.app.components.listItemEntrance
import org.viptv.app.components.listPageState
import org.viptv.app.components.pageStateLayout
import org.viptv.app.components.LocalBottomClearance
import org.viptv.app.components.LocalBottomInset
import org.viptv.app.components.ScrollAwayHeader
import org.viptv.app.components.bodyMessage
import org.viptv.app.components.rememberListEntrance
import org.viptv.app.components.TextLineSkeleton

@Composable
fun CalendarScreen(days: List<CalendarDay>, entries: List<CalendarEntry>, television: Boolean,
    open: (Card) -> Unit, manage: () -> Unit, available: Boolean = true, busy: Boolean = false, error: String? = null,
    type: String = CALENDAR_DEFAULT_TYPE, week: Int = 0, filter: CalendarFilter = CALENDAR_DEFAULT_FILTER,
    filterChanged: (CalendarFilter) -> Unit = {}, controls: Boolean = false,
    categoryChanged: (String) -> Unit = {}, weekChanged: (Int) -> Unit = {}, watch: ((CalendarEntry) -> Unit)? = null,
    sources: Set<CalendarSource>? = null, openEntry: ((CalendarEntry) -> Unit)? = null, browser: Boolean = false,
    retry: () -> Unit = {}, now: CalendarClock = rememberCalendarClock(), dayChanged: () -> Unit = {},
    month: Int = 0, monthLabel: String? = null, monthChanged: ((Int) -> Unit)? = null) {
    val monthly = monthChanged != null && monthLabel != null
    val offered = calendarFilterOffered(entries, sources)
    val active = filter.takeIf { offered }
    val fallback = entries.fallsBackToAll(active)
    val shown = if (fallback) entries else entries.shown(filter, offered)
    val rows = remember(shown, now.millis) { shown.airedAsOf(now.millis) }
    LaunchedEffect(now.day, week, month, monthly, days) {
        val expected = if (monthly) calendarMonthWindow(month).days else calendarWindow(week * 7).days
        if (days.isNotEmpty() && days != expected) dayChanged()
    }
    val notice = if (fallback) CALENDAR_FALLBACK else null
    val emptyFilter = active.takeUnless { fallback }
    val restore = rememberPageRestore("calendar")
    if (television) { TvCalendarScreen(days, rows, open, manage, available = available, busy = busy, error = error, type = type, week = week, controls = controls, categoryChanged = categoryChanged, weekChanged = weekChanged, watchRelease = watch,
        filter = active, filterChanged = filterChanged, openEntry = openEntry, notice = notice, restore = restore, retry = retry,
        nowMillis = now.millis, month = month, monthLabel = monthLabel, monthChanged = monthChanged); return }
    val choose = calendarOpener(open, openEntry)
    val entrance = rememberListEntrance(rows.isNotEmpty())
    val todayDay = remember(days) { days.firstOrNull { it.label == CALENDAR_TODAY } }
    var selected by rememberSaveable(days, monthly) {
        mutableStateOf(todayDay?.id ?: if (monthly) null else days.firstOrNull()?.id)
    }
    val list = rememberPageListState()
    val scope = rememberCoroutineScope()
    val reduceMotion = LocalReducedMotion.current
    val header = rememberSaveable(saver = CollapsingHeaderSaver) { CollapsingHeader() }
    var focused by remember(rows) { mutableStateOf(rows.firstOrNull()) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val phone = maxWidth < 640.dp && !television
        val scale = if (television) maxWidth / 1920.dp else if (phone) 1f else 0.65f
        val hasMonthGrid = !phone && !television && monthly && monthLabel != null && days.isNotEmpty() && days.all { it.dayOfWeek in 1..7 }
        val sideBySideGrid = hasMonthGrid && maxWidth >= 880.dp
        val agendaMode = phone || (monthly && selected == null)
        val visible = if (agendaMode) rows else rows.filter { it.day == selected }
        val lineDays = remember(days, visible, selected, monthly, phone) {
            if (monthly) visible.agendaDays(days, if (phone) selected else null) else days
        }
        val lines = remember(lineDays, visible) { visible.dayLines(lineDays) }
        val markedLine = remember(lines, restore.lastKey) { lines.indexOfFirst { it.key() == restore.lastKey } }
        val markedEntry = remember(visible, restore.lastKey) { visible.indexOfFirst { it.id == restore.lastKey } }
        val anchored = restore.anchor(visible.size) { visible[it].id }
        val gutter = pageGutter(television, tablet = false, browser, maxWidth)
        val pageState = listPageState(entries.size, busy, error)
        var agendaTail by rememberSaveable(days) { mutableIntStateOf(0) }
        var pinnedDay by remember(days) { mutableStateOf<String?>(null) }
        val currentLines by rememberUpdatedState(lines)
        header.dragged = { pinnedDay = null }
        val showDay: suspend (String, Boolean) -> Unit = { dayId, animate ->
            val index = lines.indexOfFirst { it is CalendarLine.Day && it.day.id == dayId }
            if (index >= 0) {
                pinnedDay = null
                if (animate && !reduceMotion) list.animateScrollToItem(index) else list.scrollToItem(index)
                pinnedDay = dayId
            }
        }
        if (phone) LaunchedEffect(list, days) {
            snapshotFlow {
                val index = pinnedDay?.let { day -> currentLines.indexOfFirst { it is CalendarLine.Day && it.day.id == day } } ?: -1
                val offset = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.offset ?: 0
                if (index >= 0 && offset > 0 && !list.canScrollForward) index to offset else null
            }.filterNotNull().collect { (index, short) ->
                agendaTail += short
                withFrameTimeoutOrNull(1_000) { snapshotFlow { list.canScrollForward }.first { it } }
                list.requestScrollToItem(index)
            }
        }
        val shiftMonth: ((Int) -> Unit)? = if (!monthly) null else monthChanged?.let { onMonth ->
            { change ->
                if (change == 0 && month == 0) {
                    todayDay?.id?.let { todayId ->
                        selected = todayId
                        focused = rows.firstOrNull { it.day == todayId }
                        if (phone) scope.launch { showDay(todayId, true) }
                    }
                } else {
                    onMonth(change)
                }
            }
        }
        var opened by rememberSaveable { mutableStateOf<String?>(null) }
        if (phone && monthly && restore.lastKey == null) {
            LaunchedEffect(days, rows.isNotEmpty()) {
                val opening = "${days.firstOrNull()?.id}:${rows.isNotEmpty()}"
                if (opened == opening) return@LaunchedEffect
                todayDay?.let { showDay(it.id, false) }
                opened = opening
            }
        }
        val todayAway = month != 0 || (todayDay != null && selected != todayDay.id)
        val monthBar = phone && controls && shiftMonth != null && monthLabel != null
        val pickers: @Composable () -> Unit = {
            if (controls) CalendarControls(type, week, false, scale, categoryChanged, weekChanged,
                range = days.takeIf { it.isNotEmpty() }?.let { "${it.first().fullDate} – ${it.last().fullDate}" },
                filter = active, filterChanged = filterChanged, gutter = gutter, phone = phone,
                month = month, monthLabel = monthLabel, monthChanged = shiftMonth, todayAway = todayAway,
                period = !monthBar, monthArrows = !sideBySideGrid)
            if (days.isNotEmpty() && !sideBySideGrid) CalendarDates(days, rows, selected, phone, scale, gutter,
                showAll = if (monthly && !phone) ({ selected = null; focused = rows.firstOrNull() }) else null) { day ->
                selected = day; focused = rows.firstOrNull { it.day == day }
                if (phone) scope.launch { showDay(day, true) }
            }
        }
        val margin = if (phone) 8.dp else if (television) 8.dp * scale else 16.dp * scale
        val bottomMargin = pageBottomMargin(margin)
        val message = pageState == ListPageState.Failed || pageState == ListPageState.Empty
        val bars = LocalBottomClearance.current
        val inset = LocalBottomInset.current
        ScrollAwayHeader(modifier = Modifier.then(if (phone && !message) Modifier.nestedScroll(header) else Modifier).padding(bottom = bottomMargin.page), scrolls = message, header = {
        Column(Modifier.padding(start = gutter, top = margin, end = gutter), verticalArrangement = Arrangement.spacedBy(if (phone) 8.dp else 36.dp * scale)) {
            if (!phone && !television) Text("Calendar", fontSize = 28.sp, letterSpacing = (-0.56).sp, fontWeight = FontWeight.Bold)
            if (monthBar) CalendarMonthBar(month, requireNotNull(monthLabel), requireNotNull(shiftMonth), todayAway, gutter)
            if (phone) Column(Modifier.bleedHorizontally(gutter).then(if (message) Modifier else Modifier.collapsing(header)).padding(horizontal = gutter), verticalArrangement = Arrangement.spacedBy(8.dp)) { pickers() }
            else pickers()
            if (pageState != ListPageState.Failed) {
                error?.let { Text(it, color = Palette.danger) }
                notice?.let { Text(it, color = Palette.secondary, fontSize = if (phone) 13.sp else 14.sp) }
                if (busy && pageState != ListPageState.Loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.accent)
            }
            Spacer(Modifier)
        } }) {
        Box(Modifier.padding(horizontal = gutter), propagateMinConstraints = true) {
            if (pageState == ListPageState.Failed) Box(Modifier.bodyMessage(bars)) { CalendarFailure(error ?: "", retry) }
            else if (pageState == ListPageState.Empty) CalendarStatus(available, manage, Modifier.bodyMessage(bars, PaddingValues(bottom = inset)),
                pageStateLayout(television = false, compact = phone), enabled = !busy)
            else Row(horizontalArrangement = Arrangement.spacedBy(if (sideBySideGrid) 28.dp else 44.dp * scale)) {
                val dayHeading = days.firstOrNull { sideBySideGrid && it.id == selected }
                if (pageState != ListPageState.Loading) PageRestore(list, restore, target = {
                    if (agendaMode) markedLine.takeIf { it >= 0 } else markedEntry.takeIf { it >= 0 }?.plus(if (dayHeading != null) 1 else 0)
                })
                if (pageState == ListPageState.Loading) Column(Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(if (phone) 4.dp else 18.dp * scale)) {
                    if (agendaMode || dayHeading != null) CalendarDayHeading(if (agendaMode) todayDay.takeIf { phone } else dayHeading, phone)
                    ReleaseRowSkeleton(phone, scale = scale)
                } else LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(bottom = 24.dp + bottomMargin.list),
                    verticalArrangement = Arrangement.spacedBy(if (phone) 4.dp else 18.dp * scale)) {
                    if (agendaMode) itemsIndexed(lines, key = { _, line -> line.key() }) { index, line ->
                        when (line) {
                            is CalendarLine.Day -> CalendarDayHeading(line.day, phone)
                            is CalendarLine.Empty -> Text(calendarEmptyDay(emptyFilter), color = Palette.secondary, fontSize = if (phone) 13.sp else 14.sp)
                            is CalendarLine.Entry -> CalendarReleaseRow(line.entry, phone, scale, watch, { focused = line.entry },
                                { restore.mark(line.entry.id, index); choose(line.entry) }, Modifier.listItemEntrance(index, entrance.animate), now.millis)
                        }
                    }
                    if (agendaMode && phone) item(key = "agenda-tail") { Spacer(Modifier.height(with(LocalDensity.current) { agendaTail.toDp() })) }
                    if (!agendaMode) {
                        dayHeading?.let { activeDay ->
                            item(key = "selected-day:${activeDay.id}") { CalendarDayHeading(activeDay, phone = false) }
                        }
                        itemsIndexed(visible, key = { _, entry -> entry.id }) { index, entry ->
                            CalendarReleaseRow(entry, false, scale, watch, { focused = entry }, { restore.mark(entry.id, index); choose(entry) },
                                Modifier.pageAnchor(restore, entry.id, index, target = anchored == index).listItemEntrance(index, entrance.animate), now.millis)
                        }
                        if (visible.isEmpty() && !busy && error == null) item { Text(calendarEmptyDay(emptyFilter), color = Palette.secondary) }
                    }
                }
                if (sideBySideGrid && monthLabel != null) {
                    CalendarMonthGrid(
                        monthLabel = monthLabel,
                        days = days,
                        entries = rows,
                        selected = selected,
                        choose = { day -> selected = day; focused = rows.firstOrNull { it.day == day } },
                        showAll = { selected = null; focused = rows.firstOrNull() },
                        modifier = Modifier.width(324.dp),
                        month = month,
                        shift = shiftMonth,
                    )
                }
                if (television && focused != null) Column(Modifier.width(584.dp * scale), verticalArrangement = Arrangement.spacedBy(24.dp * scale)) {
                    val entry = requireNotNull(focused)
                    CardPicture(entry.card, entry.card.title, Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(RoundedCornerShape(16.dp * scale)))
                    Text(entry.card.title, fontSize = (36 * scale).sp, fontWeight = FontWeight.Bold)
                    entry.description?.ifBlank { null }?.let { Text(it, fontSize = (24 * scale).sp, color = Palette.body) }
                    Button(onClick = { choose(entry) }, shape = RoundedCornerShape(12.dp * scale), modifier = Modifier.height(72.dp * scale),
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.raised, contentColor = Palette.text)) { Text("View details", fontSize = (26 * scale).sp) }
                }
            }
        }
        }
    }
}

@Composable
private fun CalendarDayHeading(day: CalendarDay?, phone: Boolean) {
    val isToday = day?.label == CALENDAR_TODAY
    Row(Modifier.padding(top = if (phone) 12.dp else 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (day == null) {
            TextLineSkeleton(150.dp, if (phone) 16.sp else 18.sp)
            return@Row
        }
        if (isToday) {
            Box(Modifier.clip(RoundedCornerShape(999.dp)).background(Palette.accent.copy(alpha = 0.16f))
                .padding(horizontal = 10.dp, vertical = 3.dp)) {
                Text(day.label, fontSize = if (phone) 14.sp else 15.sp, fontWeight = FontWeight.Bold, color = Palette.accent)
            }
        } else {
            Text(day.label, fontSize = if (phone) 16.sp else 18.sp, fontWeight = FontWeight.Bold, color = Palette.text)
        }
        Text(day.fullDate, fontSize = if (phone) 12.sp else 13.sp, color = Palette.secondary)
    }
}

@Stable
private class CollapsingHeader : NestedScrollConnection {
    var extent by mutableFloatStateOf(0f)
    var offset by mutableFloatStateOf(0f)
    var dragged: () -> Unit = {}
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput) dragged()
        val next = (offset + available.y).coerceIn(-extent, 0f)
        val used = next - offset
        offset = next
        return Offset(0f, used)
    }
}

private val CollapsingHeaderSaver = Saver<CollapsingHeader, Float>(save = { it.offset }, restore = { CollapsingHeader().apply { offset = it } })

private fun Modifier.collapsing(header: CollapsingHeader) = clipToBounds().layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
    header.extent = placeable.height.toFloat()
    val shown = (placeable.height + header.offset.roundToInt()).coerceIn(0, placeable.height)
    layout(placeable.width, shown) { placeable.place(0, shown - placeable.height) }
}

private const val CALENDAR_TICK_MILLIS = 15_000L

@Composable
internal fun rememberCalendarClock(): CalendarClock {
    var now by remember { mutableStateOf(calendarClock()) }
    LaunchedEffect(Unit) { while (true) { delay(CALENDAR_TICK_MILLIS); now = calendarClock() } }
    return now
}

@Composable
private fun CalendarReleaseRow(entry: CalendarEntry, phone: Boolean, scale: Float, watch: ((CalendarEntry)->Unit)?, focus:()->Unit, open:()->Unit,
    modifier: Modifier = Modifier, nowMillis: Long) {
    CalendarRow(entry, phone, false, if(phone)1f else scale, focus, open, modifier, watch = watch, nowMillis = nowMillis)
}

@Composable
private fun CalendarFailure(reason: String, retry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 64.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(CALENDAR_FAILED_TITLE, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(reason, color = Palette.secondary, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center)
        Button(onClick = retry, shape = RoundedCornerShape(12.dp), modifier = Modifier.buttonHeight(46.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Palette.background)) { Text(CALENDAR_RETRY) }
    }
}
