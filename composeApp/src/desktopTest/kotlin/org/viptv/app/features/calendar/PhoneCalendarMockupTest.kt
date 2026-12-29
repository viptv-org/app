package org.viptv.app.features.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.composables.icons.lucide.*
import org.junit.Rule
import org.viptv.app.DeterministicImageLoaderRule
import org.viptv.app.UiThreadRule
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.components.BottomNavigation
import org.viptv.app.components.LocalBottomClearance
import org.viptv.app.components.PhoneHeader
import org.viptv.app.components.SideNavigation
import org.viptv.app.components.TabletNavigation
import org.viptv.app.components.TopNavigation
import org.viptv.app.connection.CalendarClock
import org.viptv.app.preview.PreviewData
import org.viptv.app.resources.Res
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test

@OptIn(ExperimentalComposeUiApi::class)
@TestTimeout(600)
class PhoneCalendarMockupTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val out = System.getenv("VIPTV_CALENDAR_MOCKUP_DIR")

    @Test fun renderCurrentCalendarOnEveryPlatform() {
        val dir = out ?: return
        val shots = listOf(
            Shot("phone-390x844", 390, 844, 2f) { CurrentPhone() },
            Shot("phone-844x390", 844, 390, 2f) { CurrentPhoneLandscape() },
            Shot("tablet-1024x768", 1024, 768, 1.5f) { CurrentTablet() },
            Shot("desktop-1440x900", 1440, 900, 1f) { CurrentDesktop() },
            Shot("tv-1920x1080", 1920, 1080, 1f) { CurrentTv() },
        )
        shots.forEach { render(it, File(dir, "current/${it.name}.png")) }
    }

    @Test fun renderPhoneMockups() {
        val dir = out ?: return
        val sizes = listOf(390 to 844, 360 to 800)
        val states = listOf(
            "rest" to MockState(Today, collapsed = false, sheet = false),
            "selected" to MockState(19, collapsed = false, sheet = true),
            "today" to MockState(Today, collapsed = true, sheet = true),
            "empty" to MockState(EmptyDay, collapsed = false, sheet = true),
            "busy" to MockState(BusyDay, collapsed = false, sheet = true),
        )
        for ((w, h) in sizes) for ((state, s) in states) {
            render(Shot("current", w, h, 2f, tap = s.day.takeIf { state != "rest" && state != "today" }) { CurrentPhone() }, File(dir, "current/$state-${w}x$h.png"))
            render(Shot("A", w, h, 2f) { PhoneFrame { VariantA(s.day, collapsed = s.collapsed && state == "today") } }, File(dir, "A/$state-${w}x$h.png"))
            render(Shot("B", w, h, 2f) { PhoneFrame { VariantB(s.day) } }, File(dir, "B/$state-${w}x$h.png"))
            render(Shot("C", w, h, 2f) { PhoneFrame(nav = !(s.sheet && state != "rest")) { VariantC(s.day, sheet = s.sheet && state != "rest") } }, File(dir, "C/$state-${w}x$h.png"))
            render(Shot("D", w, h, 2f) { PhoneFrame { VariantD(s.day) } }, File(dir, "D/$state-${w}x$h.png"))
        }
        for ((state, s) in states) {
            render(Shot("A", 844, 390, 2f) { LandscapeFrame { VariantALandscape(s.day) } }, File(dir, "A/$state-844x390.png"))
            render(Shot("D", 844, 390, 2f) { LandscapeFrame { VariantDLandscape(s.day) } }, File(dir, "D/$state-844x390.png"))
        }
    }

    private class MockState(val day: Int, val collapsed: Boolean, val sheet: Boolean)
    private class Shot(val name: String, val w: Int, val h: Int, val density: Float, val tap: Int? = null, val content: @Composable () -> Unit)

    private fun render(shot: Shot, file: File) {
        val scene = ImageComposeScene((shot.w * shot.density).toInt(), (shot.h * shot.density).toInt(), Density(shot.density)) { shot.content() }
        try {
            var t = 0L
            repeat(40) { scene.render(t).close(); t += 16_666_667L }
            shot.tap?.let { n ->
                val tab = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }.first { node ->
                    node.config.getOrNull(SemanticsProperties.Role) == Role.Tab &&
                        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "$n" }
                }
                tab.config[SemanticsActions.OnClick].action!!.invoke()
                repeat(60) { scene.render(t).close(); t += 16_666_667L }
            }
            file.parentFile.mkdirs()
            scene.render(t).use { image -> image.encodeToData()!!.use { file.writeBytes(it.bytes) } }
        } finally { scene.close() }
    }

    private fun flatten(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::flatten)

    // ---------- current screen in its real chrome ----------

    @Composable private fun RealCalendar(television: Boolean, browser: Boolean = false) =
        CalendarScreen(Fixture.days, Fixture.entries, television, {}, {}, controls = true, watch = {},
            sources = setOf(CalendarSource.Library, CalendarSource.Public), browser = browser,
            now = CalendarClock(Fixture.day(Today).id, Fixture.now), month = 0, monthLabel = "December 2026", monthChanged = {})

    @Composable private fun CurrentPhone() = ViptvTheme(false) {
        Box(Modifier.fillMaxSize().background(Palette.background)) {
            Column(Modifier.fillMaxSize()) {
                PhoneHeader(Screen.Calendar, PreviewData.profile) {}
                Box(Modifier.weight(1f)) { CompositionLocalProvider(LocalBottomClearance provides 92.dp) { RealCalendar(false) } }
            }
            Box(Modifier.align(Alignment.BottomCenter)) { BottomNavigation(Screen.Calendar) {} }
        }
    }

    @Composable private fun CurrentPhoneLandscape() = ViptvTheme(false) {
        Column(Modifier.fillMaxSize().background(Palette.background)) {
            PhoneHeader(Screen.Calendar, PreviewData.profile) {}
            Row(Modifier.weight(1f)) { TabletNavigation(Screen.Calendar, PreviewData.profile) {}; Box(Modifier.weight(1f)) { RealCalendar(false) } }
        }
    }

    @Composable private fun CurrentTablet() = ViptvTheme(false) {
        Row(Modifier.fillMaxSize().background(Palette.background)) {
            TabletNavigation(Screen.Calendar, PreviewData.profile) {}
            Box(Modifier.weight(1f)) { RealCalendar(false) }
        }
    }

    @Composable private fun CurrentDesktop() = ViptvTheme(false, pointer = true) {
        Row(Modifier.fillMaxSize().background(Palette.background)) {
            SideNavigation(Screen.Calendar, profile = PreviewData.profile) {}
            Box(Modifier.weight(1f)) { RealCalendar(false) }
        }
    }

    @Composable private fun CurrentTv() = ViptvTheme(true) {
        Column(Modifier.fillMaxSize().background(Palette.background)) {
            TopNavigation(Screen.Calendar, true, {}, PreviewData.profile)
            Box(Modifier.weight(1f)) { RealCalendar(true) }
        }
    }

    // ---------- mockup chrome ----------

    @Composable private fun PhoneFrame(nav: Boolean = true, content: @Composable () -> Unit) = ViptvTheme(false) {
        Box(Modifier.fillMaxSize().background(Palette.background)) {
            Column(Modifier.fillMaxSize()) {
                PhoneHeader(Screen.Calendar, PreviewData.profile) {}
                Box(Modifier.weight(1f)) { content() }
            }
            if (nav) Box(Modifier.align(Alignment.BottomCenter)) { BottomNavigation(Screen.Calendar) {} }
        }
    }

    @Composable private fun LandscapeFrame(content: @Composable () -> Unit) = ViptvTheme(false) {
        Column(Modifier.fillMaxSize().background(Palette.background)) {
            PhoneHeader(Screen.Calendar, PreviewData.profile) {}
            Row(Modifier.weight(1f)) { TabletNavigation(Screen.Calendar, PreviewData.profile) {}; Box(Modifier.weight(1f)) { content() } }
        }
    }

    // ---------- shared mockup parts ----------

    @Composable private fun MonthBar(label: String, todayAway: Boolean, modifier: Modifier = Modifier) {
        Row(modifier.fillMaxWidth().height(52.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Palette.text, maxLines = 1)
            Icon(Lucide.ChevronDown, null, Modifier.padding(start = 4.dp).size(18.dp), tint = Palette.secondary)
            Spacer(Modifier.weight(1f))
            Pill("Today", filled = todayAway)
            IconTap(Lucide.ChevronLeft)
            IconTap(Lucide.ChevronRight)
        }
    }

    @Composable private fun IconTap(icon: ImageVector) = Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(Palette.surface), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(18.dp), tint = Palette.text)
        }
    }

    @Composable private fun Pill(label: String, filled: Boolean = false, icon: ImageVector? = null) =
        Box(Modifier.height(48.dp), contentAlignment = Alignment.Center) {
            Row(Modifier.height(34.dp).clip(RoundedCornerShape(50)).background(if (filled) Palette.text else Palette.surface)
                .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (filled) Palette.background else Palette.text, maxLines = 1)
                icon?.let { Icon(it, null, Modifier.size(14.dp), tint = if (filled) Palette.background else Palette.secondary) }
            }
        }

    @Composable private fun Poster(e: CalendarEntry, width: Dp, radius: Dp = 6.dp, modifier: Modifier = Modifier) =
        AsyncImage(e.card.poster ?: e.card.landscape, e.card.title, modifier.width(width).aspectRatio(2f / 3).clip(RoundedCornerShape(radius))
            .background(Palette.surface3), contentScale = ContentScale.Crop)

    @Composable private fun Thumbs(day: List<CalendarEntry>, size: Dp, max: Int = 3, dim: Boolean = false) {
        Row(Modifier.height(size).alpha(if (dim) 0.5f else 1f), horizontalArrangement = Arrangement.spacedBy((-size.value * 0.3f).dp), verticalAlignment = Alignment.CenterVertically) {
            day.ranked().take(max).forEach { e ->
                AsyncImage(e.card.poster, null, Modifier.size(size).clip(CircleShape).border(1.dp, Palette.background, CircleShape).background(Palette.surface3),
                    contentScale = ContentScale.Crop)
            }
        }
    }

    @Composable private fun Status(e: CalendarEntry) {
        val (label, color, icon) = when {
            e.watched -> Triple("Watched", Palette.secondary, Lucide.CircleCheck)
            e.aired -> Triple("Out now", Palette.text, Lucide.Check)
            else -> Triple(calendarCountdown(e.airMillis!! - Fixture.now), Palette.accent, Lucide.Timer)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Icon(icon, null, Modifier.size(12.dp), tint = color)
            Text(label, fontSize = 12.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, color = color, maxLines = 1)
        }
    }

    @Composable private fun Tag(label: String, strong: Boolean) =
        Text(label, Modifier.clip(RoundedCornerShape(5.dp)).background(if (strong) Palette.accent else Palette.raised).padding(horizontal = 6.dp, vertical = 2.dp),
            fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold, color = if (strong) Palette.background else Palette.body, maxLines = 1)

    @OptIn(ExperimentalLayoutApi::class)
    @Composable private fun Release(e: CalendarEntry, modifier: Modifier = Modifier, time: Boolean = true) {
        val shape = RoundedCornerShape(14.dp)
        Row(modifier.fillMaxWidth().heightIn(min = 84.dp).clip(shape).background(Palette.surface)
            .then(if (e.library) Modifier else Modifier.alpha(0.94f)).padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box {
                Poster(e, 48.dp)
                if (e.watched) Box(Modifier.align(Alignment.BottomEnd).padding(3.dp).size(16.dp).clip(CircleShape).background(Palette.text), contentAlignment = Alignment.Center) {
                    Icon(Lucide.Check, null, Modifier.size(11.dp), tint = Palette.background)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (time) Text(e.time, fontSize = 12.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold, color = Palette.text)
                    Status(e)
                }
                Text(e.card.title, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, color = Palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                e.subtitle?.let { Text(it, fontSize = 13.sp, lineHeight = 17.sp, color = Palette.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                val tags = Fixture.tags(e)
                if (tags.isNotEmpty() || e.library) FlowRow(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    tags.forEach { Tag(it, strong = it == "Premiere" || it == "Finale") }
                    if (e.library) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.padding(vertical = 2.dp)) {
                        Icon(Lucide.Bookmark, null, Modifier.size(11.dp), tint = Palette.accent)
                        Text("Your show", fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold, color = Palette.accent)
                    }
                }
            }
        }
    }

    @Composable private fun DayHeading(day: Int, filter: Boolean = true, modifier: Modifier = Modifier) {
        val d = Fixture.day(day)
        val count = Fixture.on(day).size
        Row(modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(Fixture.long(day), fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Palette.text, maxLines = 1)
                    if (day == Today) Tag("Today", strong = true)
                }
                Text(if (count == 0) "Nothing airing" else if (count == 1) "1 release" else "$count releases", fontSize = 12.sp, color = Palette.secondary)
            }
            if (filter) Pill("Shows: All", icon = Lucide.ChevronDown)
        }
        check(d.id.isNotEmpty())
    }

    @Composable private fun EmptyDay(day: Int, modifier: Modifier = Modifier) {
        val next = Fixture.entries.filter { it.day > Fixture.day(day).id }.minByOrNull { it.airMillis ?: 0 }
        Column(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Palette.surface).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Lucide.CalendarX2, null, Modifier.size(18.dp), tint = Palette.secondary)
                Text("Nothing airs on ${Fixture.long(day)}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Palette.text)
            }
            next?.let { n ->
                Text("Next up", fontSize = 12.sp, color = Palette.secondary)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Poster(n, 32.dp, 4.dp)
                    Column(Modifier.weight(1f)) {
                        Text(n.card.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Palette.text, maxLines = 2)
                        Text("${Fixture.short(n.day)} · ${n.time}", fontSize = 12.sp, color = Palette.secondary)
                    }
                }
            }
        }
    }

    // ---------- A: month grid + agenda, collapses to a week strip ----------

    @Composable private fun MonthCell(day: Int?, number: Int, selected: Boolean, modifier: Modifier, height: Dp = 52.dp) {
        val today = day == Today
        val past = day != null && day < Today
        Column(modifier.height(height), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            val circle = Modifier.size(30.dp).clip(CircleShape).then(when {
                selected && today -> Modifier.background(Palette.accent)
                selected -> Modifier.background(Palette.text)
                today -> Modifier.border(2.dp, Palette.accent, CircleShape)
                else -> Modifier
            })
            Box(circle, contentAlignment = Alignment.Center) {
                Text("$number", fontSize = 14.sp, fontWeight = if (selected || today) FontWeight.Bold else FontWeight.Medium,
                    color = when { day == null -> Palette.tertiary.copy(alpha = 0.5f); selected -> Palette.background; today -> Palette.accent; past -> Palette.secondary; else -> Palette.text })
            }
            Spacer(Modifier.height(3.dp))
            if (day != null) Thumbs(Fixture.on(day), 12.dp, dim = past) else Spacer(Modifier.height(12.dp))
        }
    }

    @Composable private fun Weekdays() = Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        listOf("M", "T", "W", "T", "F", "S", "S").forEach {
            Text(it, Modifier.weight(1f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Palette.tertiary, textAlign = TextAlign.Center)
        }
    }

    @Composable private fun MonthGridA(selected: Int, cellHeight: Dp = 52.dp) = Column(Modifier.padding(horizontal = 12.dp)) {
        Fixture.weeks.forEach { week ->
            Row(Modifier.fillMaxWidth()) {
                week.forEach { (day, n) -> MonthCell(day, n, day == selected, Modifier.weight(1f), cellHeight) }
            }
        }
    }

    @Composable private fun WeekStripA(selected: Int) = Column(Modifier.padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Fixture.weeks.first { w -> w.any { it.first == selected } }.forEach { (day, n) -> MonthCell(day, n, day == selected, Modifier.weight(1f)) }
        }
        Box(Modifier.fillMaxWidth().height(14.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(36.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Palette.surface3))
        }
    }

    @Composable private fun VariantA(selected: Int, collapsed: Boolean) {
        Column(Modifier.fillMaxSize()) {
            MonthBar("December 2026", todayAway = selected != Today)
            Weekdays()
            if (collapsed) WeekStripA(selected) else {
                MonthGridA(selected)
                Box(Modifier.fillMaxWidth().height(14.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(36.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Palette.surface3))
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.raised))
            Agenda(selected, Modifier.weight(1f), scrolled = collapsed)
        }
    }

    @Composable private fun Agenda(day: Int, modifier: Modifier, scrolled: Boolean = false) {
        val rows = Fixture.on(day).sortedBy { it.airMillis }
        LazyColumn(modifier.fillMaxWidth(), state = remember { LazyListState(if (scrolled) 1 else 0) },
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 110.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { DayHeading(day) }
            if (rows.isEmpty()) item { EmptyDay(day) }
            items(rows, key = { it.id }) { Release(it) }
        }
    }

    @Composable private fun VariantALandscape(selected: Int) = Row(Modifier.fillMaxSize()) {
        Column(Modifier.width(352.dp).fillMaxHeight()) {
            MonthBar("December 2026", todayAway = selected != Today)
            Weekdays()
            MonthGridA(selected, cellHeight = 48.dp)
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(Palette.raised))
        Agenda(selected, Modifier.weight(1f))
    }

    // ---------- B: week strip + hour timeline ----------

    @Composable private fun WeekStripB(selected: Int) = Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Fixture.weeks.first { w -> w.any { it.first == selected } }.forEachIndexed { i, (day, n) ->
            val active = day == selected
            val today = day == Today
            Column(Modifier.weight(1f).height(72.dp).padding(2.dp).clip(RoundedCornerShape(14.dp))
                .background(if (active) Palette.text else Color.Transparent)
                .then(if (today && !active) Modifier.border(2.dp, Palette.accent, RoundedCornerShape(14.dp)) else Modifier),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
                Text(WeekdayNames[i], fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = if (active) Palette.background else if (today) Palette.accent else Palette.tertiary)
                Text("$n", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = if (active) Palette.background else Palette.text)
                val count = day?.let { Fixture.on(it).size } ?: 0
                Text(if (count == 0) " " else "$count", fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.Bold,
                    color = if (active) Palette.background.copy(alpha = 0.7f) else Palette.secondary)
            }
        }
    }

    private val HourHeight = 76.dp
    private val MinBlock = 68.dp

    @Composable private fun VariantB(selected: Int) {
        val day = Fixture.on(selected)
        val allDay = day.filter { it.time == "All day" }
        val timed = day.filter { it.time != "All day" }.sortedBy { it.airMillis }
        Column(Modifier.fillMaxSize()) {
            MonthBar("December 2026", todayAway = selected != Today)
            WeekStripB(selected)
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(Fixture.long(selected), Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Palette.text)
                Pill("Shows: All", icon = Lucide.ChevronDown)
            }
            if (allDay.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("All day", Modifier.width(44.dp), fontSize = 11.sp, color = Palette.tertiary)
                allDay.forEach { e ->
                    Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp)).background(Palette.surface).padding(6.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Poster(e, 24.dp, 4.dp)
                        Column {
                            Text(e.card.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Palette.text, maxLines = 2, lineHeight = 16.sp)
                            Text(Fixture.tags(e).joinToString(" · ").ifEmpty { "Movie" }, fontSize = 11.sp, color = Palette.secondary, maxLines = 1)
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.raised))
            if (timed.isEmpty() && allDay.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(16.dp)) { EmptyDay(selected) }
                return@Column
            }
            val density = LocalDensity.current
            val zone = ZoneId.systemDefault()
            val first = timed.firstOrNull()?.let { LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(it.airMillis!!), zone).hour } ?: 18
            val nowHour = 18
            val startHour = ((if (selected == Today) nowHour - 1 else first - 1)).coerceIn(0, 23)
            val scroll = rememberScrollState(with(density) { (HourHeight * startHour).roundToPx() })
            BoxWithConstraints(Modifier.fillMaxSize().verticalScroll(scroll)) {
                val gutter = 56.dp
                val lane = maxWidth - gutter - 16.dp
                Box(Modifier.fillMaxWidth().height(HourHeight * 24 + 110.dp)) {
                    for (h in 0 until 24) {
                        Row(Modifier.offset(y = HourHeight * h).fillMaxWidth().padding(start = 8.dp, end = 16.dp)) {
                            Text(hourLabel(h), Modifier.width(gutter - 8.dp).offset(y = (-7).dp), fontSize = 11.sp, color = Palette.tertiary, textAlign = TextAlign.End)
                            Box(Modifier.padding(start = 8.dp).weight(1f).height(1.dp).background(Palette.raised))
                        }
                    }
                    val placed = layoutBlocks(timed)
                    placed.forEach { p ->
                        val w = lane / p.columns
                        TimelineBlock(p.entry, Modifier.offset(x = gutter + w * p.column + 2.dp, y = HourHeight * (p.startMin / 60f))
                            .width(w - 4.dp).height(maxOf(HourHeight * (Fixture.minutes(p.entry) / 60f), MinBlock) - 3.dp))
                    }
                    if (selected == Today) {
                        val y = HourHeight * (18.5f)
                        Box(Modifier.offset(x = gutter - 5.dp, y = y - 5.dp).size(10.dp).clip(CircleShape).background(Palette.accent))
                        Box(Modifier.offset(x = gutter, y = y - 1.dp).width(lane + 8.dp).height(2.dp).background(Palette.accent))
                    }
                }
            }
        }
    }

    private class Placed(val entry: CalendarEntry, val startMin: Int, val column: Int, var columns: Int)

    private fun layoutBlocks(timed: List<CalendarEntry>): List<Placed> {
        val zone = ZoneId.systemDefault()
        val minBlockMin = (MinBlock.value / HourHeight.value * 60).toInt()
        val result = mutableListOf<Placed>()
        var cluster = mutableListOf<Pair<Placed, Int>>()
        var clusterEnd = -1
        fun close() { val cols = (cluster.maxOfOrNull { it.first.column } ?: 0) + 1; cluster.forEach { it.first.columns = cols }; cluster = mutableListOf() }
        for (e in timed) {
            val t = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(e.airMillis!!), zone)
            val start = t.hour * 60 + t.minute
            val end = start + maxOf(Fixture.minutes(e), minBlockMin)
            if (start >= clusterEnd) { close(); clusterEnd = -1 }
            val used = cluster.filter { it.second > start }.map { it.first.column }.toSet()
            val col = generateSequence(0) { it + 1 }.first { it !in used }
            val p = Placed(e, start, col, 1)
            cluster += p to end
            result += p
            clusterEnd = maxOf(clusterEnd, end)
        }
        close()
        return result
    }

    private fun hourLabel(h: Int) = when { h == 0 -> "12 AM"; h < 12 -> "$h AM"; h == 12 -> "12 PM"; else -> "${h - 12} PM" }

    @Composable private fun TimelineBlock(e: CalendarEntry, modifier: Modifier) {
        val shape = RoundedCornerShape(10.dp)
        Row(modifier.clip(shape).background(if (e.library) Palette.raised else Palette.surface)) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(if (e.library) Palette.accent else Palette.surface3))
            Row(Modifier.padding(6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Poster(e, 30.dp, 4.dp)
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(e.card.title, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, color = Palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    e.subtitle?.let { Text(it, fontSize = 11.sp, lineHeight = 14.sp, color = Palette.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(e.time, fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold, color = Palette.body)
                        Fixture.tags(e).firstOrNull { it == "Premiere" || it == "Finale" }?.let { Tag(it, true) }
                    }
                }
            }
        }
    }

    // ---------- C: poster month wall + day sheet ----------

    @Composable private fun PosterCell(day: Int?, number: Int, selected: Boolean, modifier: Modifier) {
        val shape = RoundedCornerShape(8.dp)
        val today = day == Today
        val rows = day?.let { Fixture.on(it).ranked() }.orEmpty()
        val past = day != null && day < Today
        Box(modifier.aspectRatio(2f / 3).clip(shape).background(if (day == null) Color.Transparent else Palette.surface)
            .then(when { selected -> Modifier.border(2.dp, Palette.text, shape); today -> Modifier.border(2.dp, Palette.accent, shape); else -> Modifier })) {
            rows.firstOrNull()?.let { top ->
                AsyncImage(top.card.poster, top.card.title, Modifier.fillMaxSize().alpha(if (past) 0.45f else 1f), contentScale = ContentScale.Crop)
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.55f), 0.35f to Color.Transparent, 0.7f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.6f))))
            }
            Text("$number", Modifier.padding(4.dp).then(if (today) Modifier.clip(CircleShape).background(Palette.accent).padding(horizontal = 5.dp) else Modifier),
                fontSize = 12.sp, fontWeight = FontWeight.Bold,
                color = when { day == null -> Palette.tertiary.copy(alpha = 0.4f); today -> Palette.background; else -> Palette.text })
            if (rows.size > 1) Text("+${rows.size - 1}", Modifier.align(Alignment.BottomEnd).padding(3.dp).clip(RoundedCornerShape(4.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 4.dp),
                fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Palette.text)
        }
    }

    @Composable private fun PosterGrid(selected: Int?) = Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Fixture.weeks.forEach { week ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                week.forEach { (day, n) -> PosterCell(day, n, day == selected, Modifier.weight(1f)) }
            }
        }
    }

    @Composable private fun VariantC(selected: Int, sheet: Boolean) = Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            MonthBar("December 2026", todayAway = selected != Today)
            Weekdays()
            Spacer(Modifier.height(4.dp))
            PosterGrid(if (sheet) selected else Today)
            Spacer(Modifier.height(8.dp))
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Tonight", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Palette.text)
                Fixture.on(Today).filter { !it.aired }.sortedBy { it.airMillis }.take(2).forEach { Release(it) }
            }
        }
        if (sheet) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)))
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.66f)
                .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)).background(Palette.dialog)) {
                Box(Modifier.fillMaxWidth().height(20.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(36.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Palette.surface3))
                }
                Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { DayHeading(selected, filter = false) }
                    IconTap(Lucide.X)
                }
                val rows = Fixture.on(selected).sortedBy { it.airMillis }
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (rows.isEmpty()) item { EmptyDay(selected) }
                    items(rows, key = { it.id }) { Release(it) }
                }
            }
        }
    }

    // ---------- D: week ribbon with poster stacks + "Up next" + week agenda ----------

    @Composable private fun Ribbon(selected: Int) = Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
        Fixture.weeks.first { w -> w.any { it.first == selected } }.forEachIndexed { i, (day, n) ->
            val active = day == selected
            val today = day == Today
            val rows = day?.let { Fixture.on(it).ranked() }.orEmpty()
            val shape = RoundedCornerShape(14.dp)
            Column(Modifier.weight(1f).padding(horizontal = 2.dp).height(136.dp).clip(shape)
                .background(if (active) Palette.raised else Color.Transparent)
                .then(if (active) Modifier.border(1.5.dp, if (today) Palette.accent else Palette.text, shape) else if (today) Modifier.border(1.5.dp, Palette.accent.copy(alpha = 0.6f), shape) else Modifier)
                .padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(WeekdayNames[i], fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = if (today) Palette.accent else Palette.tertiary)
                Box(Modifier.size(28.dp).clip(CircleShape).background(if (today) Palette.accent else Color.Transparent), contentAlignment = Alignment.Center) {
                    Text("$n", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = if (today) Palette.background else Palette.text)
                }
                Box(Modifier.width(34.dp).height(70.dp)) {
                    rows.take(2).forEachIndexed { i, e ->
                        AsyncImage(e.card.poster, null, Modifier.offset(x = (i * 6).dp, y = (i * 18).dp).width(28.dp).aspectRatio(2f / 3)
                            .clip(RoundedCornerShape(4.dp)).border(1.dp, Palette.background, RoundedCornerShape(4.dp)).background(Palette.surface3)
                            .alpha(if (day != null && day < Today) 0.5f else 1f), contentScale = ContentScale.Crop)
                    }
                    if (rows.isEmpty()) Text("—", Modifier.align(Alignment.Center), fontSize = 12.sp, color = Palette.tertiary)
                }
                Text(if (rows.size > 2) "+${rows.size - 2}" else " ", fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.Bold, color = Palette.secondary)
            }
        }
    }

    @Composable private fun UpNext(e: CalendarEntry) {
        val shape = RoundedCornerShape(16.dp)
        Box(Modifier.fillMaxWidth().height(132.dp).clip(shape).background(Palette.surface)) {
            AsyncImage(e.card.poster, null, Modifier.fillMaxSize().alpha(0.35f), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Palette.background.copy(alpha = 0.2f), 1f to Palette.background.copy(alpha = 0.9f))))
            Row(Modifier.fillMaxSize().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Poster(e, 72.dp, 8.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("UP NEXT · ${e.time}", fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp, color = Palette.accent)
                    Text(e.card.title, fontSize = 18.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, color = Palette.text, maxLines = 2)
                    e.subtitle?.let { Text(it, fontSize = 13.sp, color = Palette.body, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Status(e); Fixture.tags(e).forEach { Tag(it, it == "Premiere" || it == "Finale") }
                    }
                }
            }
        }
    }

    @Composable private fun VariantD(selected: Int) {
        val weekDays = Fixture.weeks.first { w -> w.any { it.first == selected } }.mapNotNull { it.first }
        Column(Modifier.fillMaxSize()) {
            MonthBar("Dec 14 – 20", todayAway = selected != Today)
            Ribbon(selected)
            val lines = buildList<Any> {
                weekDays.forEach { d ->
                    add("day:$d")
                    if (d == Today) Fixture.on(d).filter { !it.aired }.minByOrNull { it.airMillis!! }?.let { add(UpNextLine(it)) }
                    val rows = Fixture.on(d).sortedBy { it.airMillis }.filterNot { d == Today && !it.aired && it == Fixture.on(d).filter { r -> !r.aired }.minByOrNull { r -> r.airMillis!! } }
                    if (rows.isEmpty() && Fixture.on(d).isEmpty()) add("empty:$d") else rows.forEach { add(it) }
                }
            }
            val start = lines.indexOf("day:$selected").coerceAtLeast(0)
            LazyColumn(Modifier.weight(1f), state = remember { LazyListState(start) }, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 110.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(lines) { line ->
                    when (line) {
                        is String -> if (line.startsWith("day:")) DayHeading(line.removePrefix("day:").toInt(), filter = line == "day:$selected")
                            else EmptyDay(line.removePrefix("empty:").toInt())
                        is UpNextLine -> UpNext(line.entry)
                        is CalendarEntry -> Release(line, time = true)
                    }
                }
            }
        }
    }

    private class UpNextLine(val entry: CalendarEntry)

    @Composable private fun VariantDLandscape(selected: Int) = Row(Modifier.fillMaxSize()) {
        Column(Modifier.width(360.dp)) { MonthBar("Dec 14 – 20", selected != Today); Ribbon(selected) }
        Agenda(selected, Modifier.weight(1f))
    }

    private fun List<CalendarEntry>.ranked() = sortedWith(compareBy<CalendarEntry>({ !it.library }, { Fixture.tags(it).isEmpty() }, { it.airMillis }))

    companion object {
        const val Today = 16
        const val EmptyDay = 15
        const val BusyDay = 18
        val WeekdayNames = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    }
}

private object Fixture {
    private val zone = ZoneId.systemDefault()
    val now: Long = LocalDateTime.of(2026, 12, 16, 18, 30).atZone(zone).toInstant().toEpochMilli()
    private fun art(name: String) = Res.getUri("files/ui-preview/$name")

    private class Show(val id: String, val title: String, val kind: String, val art: String, val library: Boolean)
    private val shows = listOf(
        Show("severance", "Severance", "series", "tv-movie-0.jpg", true),
        Show("lastofus", "The Last of Us", "series", "tv-movie-1.jpg", true),
        Show("frieren", "Frieren: Beyond Journey's End", "anime", "tv-movie-2.jpg", true),
        Show("rezero", "Re:Zero – Starting Life in Another World", "anime", "tv-movie-3.jpg", true),
        Show("muppets", "The Muppet Show", "series", "muppets.jpg", false),
        Show("ministry", "The Ministry", "series", "poster3.jpg", false),
        Show("slowhorses", "Slow Horses", "series", "tv-movie-4.jpg", true),
        Show("fallout", "Fallout", "series", "tv-movie-5.jpg", true),
        Show("hailmary", "Project Hail Mary", "movie", "poster6.jpg", false),
        Show("magic", "Practical Magic 2", "movie", "practical-magic.jpg", false),
        Show("monster", "Monster: The Ed Gein Story", "series", "tv-movie-6.jpg", false),
        Show("naruto", "Naruto Shippūden", "anime", "tv-movie-7.jpg", true),
        Show("dandadan", "Dan Da Dan", "anime", "tv-movie-8.jpg", false),
        Show("pluribus", "Pluribus", "series", "tv-movie-9.jpg", false),
        Show("stranger", "Stranger Things", "series", "tv-movie-10.jpg", true),
        Show("abbott", "Abbott Elementary", "series", "tv-movie-11.jpg", false),
        Show("snl", "Saturday Night Live", "series", "tv-movie-12.jpg", false),
        Show("landman", "Landman", "series", "tv-movie-13.jpg", true),
        Show("simpsons", "The Simpsons", "series", "tv3movie-0.jpg", false),
        Show("mandalorian", "The Mandalorian & Grogu", "movie", "mandalorian-grogu.jpg", true),
        Show("ministry2", "The Whisper Man", "movie", "poster1.jpg", false),
    ).associateBy { it.id }

    private class Air(val show: String, val day: Int, val h: Int, val m: Int, val s: Long?, val ep: Long?, val title: String?,
        val tag: String? = null, val minutes: Int = 60, val watched: Boolean = false, val allDay: Boolean = false)

    private val airs = listOf(
        Air("frieren", 4, 11, 0, null, 9, "A Real Hero", "Simulcast", 30, watched = true),
        Air("slowhorses", 3, 6, 0, 5, 4, "Scars", watched = true),
        Air("landman", 7, 21, 0, 2, 4, "Sins of the Father", watched = true),
        Air("abbott", 2, 20, 30, 5, 7, "Field Trip", minutes = 30),
        Air("simpsons", 6, 20, 0, 38, 8, "Homer's Odyssey Redux", minutes = 30),
        Air("naruto", 9, 6, 0, null, 499, "The Unwavering Path", minutes = 30, watched = true),
        Air("frieren", 11, 11, 0, null, 10, "Grauzam the Red Mirage", "Simulcast", 30, watched = true),
        Air("slowhorses", 10, 6, 0, 5, 5, "Footprints"),
        Air("monster", 12, 3, 0, 2, 4, "The Butcher of Plainfield"),
        Air("landman", 14, 21, 0, 2, 5, "Dirt and Gold", watched = true),
        Air("monster", 14, 3, 0, 2, 5, "Mother"),
        Air("naruto", 16, 6, 0, null, 501, "The Eight Inner Gates", minutes = 30, watched = true),
        Air("ministry", 16, 15, 0, 2, 3, "Code Names"),
        Air("severance", 16, 21, 0, 3, 1, "Hello, Ms. Cobel", "Premiere"),
        Air("muppets", 16, 21, 0, 1, 3, "The Swedish Chef Strikes Back", minutes = 30),
        Air("rezero", 16, 23, 30, null, 16, "The Sanctuary and the Witch of Greed", "Simulcast", 30),
        Air("fallout", 17, 21, 0, 2, 1, "The Wasteland", "Premiere"),
        Air("pluribus", 17, 21, 0, 1, 8, "Charm Offensive"),
        Air("monster", 18, 3, 0, 2, 6, "The Farmhouse"),
        Air("slowhorses", 18, 6, 0, 5, 6, "Hello Goodbye", "Finale"),
        Air("frieren", 18, 11, 0, null, 12, "A Real Hero's Return", "Simulcast", 30),
        Air("dandadan", 18, 12, 30, null, 5, "Like a Spark Plug", "Simulcast", 30),
        Air("stranger", 18, 20, 0, 5, 8, "The Rightside Up", "Finale", 120),
        Air("abbott", 18, 20, 30, 5, 9, "Snow Day", minutes = 30),
        Air("lastofus", 18, 21, 0, 3, 2, "Through the Valley"),
        Air("hailmary", 18, 0, 0, null, null, null, "Digital", allDay = true),
        Air("magic", 19, 0, 0, null, null, null, "In theaters", allDay = true),
        Air("snl", 19, 23, 30, 51, 9, "Host: Pedro Pascal", minutes = 90),
        Air("simpsons", 20, 20, 0, 38, 10, "Treehouse of Holiday Horror", minutes = 30),
        Air("landman", 20, 21, 0, 2, 6, "The Crude Truth"),
        Air("rezero", 23, 23, 30, null, 17, "Echidna's Tea Party", "Simulcast", 30),
        Air("fallout", 24, 21, 0, 2, 2, "The Golden Rule"),
        Air("frieren", 25, 11, 0, null, 13, "The Snowfield", "Simulcast", 30),
        Air("mandalorian", 25, 0, 0, null, null, null, "In theaters", allDay = true),
        Air("lastofus", 25, 21, 0, 3, 3, "Seattle, Day Four"),
        Air("landman", 27, 21, 0, 2, 7, "Wildcat"),
        Air("ministry2", 30, 0, 0, null, null, null, "Digital", allDay = true),
        Air("rezero", 30, 23, 30, null, 18, "The Trial", "Simulcast", 30),
        Air("fallout", 31, 21, 0, 2, 3, "The Vault"),
    )

    val days: List<CalendarDay> = (1..31).map { day(it) }
    fun day(n: Int): CalendarDay {
        val d = LocalDate.of(2026, 12, n)
        val short = d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.US)
        val long = d.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.US)
        return CalendarDay(d.toString(), short, "$n", if (n == 16) CALENDAR_TODAY else long, "Dec $n, 2026", d.dayOfWeek.value)
    }
    fun long(n: Int) = LocalDate.of(2026, 12, n).let { "${it.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.US)}, Dec $n" }
    fun short(id: String) = long(LocalDate.parse(id).dayOfMonth)

    private val meta = mutableMapOf<String, Air>()
    val entries: List<CalendarEntry> = airs.map { a ->
        val show = shows.getValue(a.show)
        val at = LocalDateTime.of(2026, 12, a.day, a.h, a.m).atZone(zone).toInstant().toEpochMilli()
        val id = "${a.show}-${a.day}"
        meta[id] = a
        val code = when { a.s != null && a.ep != null -> "S${a.s} E${a.ep}"; a.ep != null -> "E${a.ep}"; else -> null }
        val time = if (a.allDay) "All day" else java.time.format.DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.US).format(LocalDateTime.of(2026, 12, a.day, a.h, a.m))
        CalendarEntry(id, LocalDate.of(2026, 12, a.day).toString(), time,
            Card(MediaIdentity(show.id, show.kind, emptyList()), provider_id = "preview", title = show.title, poster = art(show.art), badges = emptyList()),
            subtitle = listOfNotNull(code, a.title ?: a.tag).joinToString(" · ").ifBlank { null },
            aired = at <= now, season = a.s, episode = a.ep, source = if (show.library) CalendarSource.Library else CalendarSource.Public,
            airMillis = at, watched = a.watched, mediaType = show.kind,
            episodeCard = if (show.library && a.ep != null) Card(MediaIdentity("$id-ep", "episode", emptyList()), provider_id = "preview", title = show.title, badges = emptyList()) else null)
    }

    fun on(day: Int) = entries.filter { it.day == LocalDate.of(2026, 12, day).toString() }
    fun tags(e: CalendarEntry): List<String> = listOfNotNull(meta[e.id]?.tag)
    fun minutes(e: CalendarEntry) = meta[e.id]?.minutes ?: 60

    val weeks: List<List<Pair<Int?, Int>>> = run {
        val first = LocalDate.of(2026, 12, 1)
        val lead = first.dayOfWeek.value - 1
        val cells = (lead downTo 1).map { null to first.minusDays(it.toLong()).dayOfMonth } + (1..31).map { it to it }
        val padded = cells + (1..((7 - cells.size % 7) % 7)).map { null to it }
        padded.chunked(7)
    }
}
