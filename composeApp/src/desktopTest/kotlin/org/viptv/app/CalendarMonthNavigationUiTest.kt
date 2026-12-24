package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.features.calendar.CalendarDay
import org.viptv.app.features.calendar.CalendarEntry
import org.viptv.app.features.calendar.CalendarScreen
import org.viptv.app.preview.PreviewTvCalendar
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

@OptIn(ExperimentalComposeUiApi::class)
class CalendarMonthNavigationUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val weekdays = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    private val days = (1..31).map { n ->
        val weekday = (n + 2) % 7
        CalendarDay("2026-10-%02d".format(n), weekdays[weekday], "$n", if (n == 15) "Today" else "${weekdays[weekday]} $n",
            "October $n", dayOfWeek = weekday + 1)
    }
    private val card = PreviewTvCalendar.entries.first().card
    private val entries = (1..31 step 2).flatMap { n ->
        (1..2).map { k -> CalendarEntry("r$n-$k", days[n - 1].id, "${k + 6} PM", card.copy(title = "Show $n.$k"),
            subtitle = "S1 E$n · Episode $n", aired = n < 15) }
    }

    @Test fun phoneMonthBarStaysWhileFiltersAndDatesCollapseIntoTheList() {
        val month = mutableIntStateOf(0)
        val scene = scene(390, 844, month)
        try {
            frames(scene)
            capture(scene, "phone-390-month")
            val previous = described(scene, "Previous month")
            val next = described(scene, "Next month")
            val label = nodes(scene).single { text(it) == "October 2026" }
            val today = nodes(scene).single { text(it) == "Today" && it.config.contains(SemanticsActions.OnClick) && it.boundsInRoot.top < 80f }
            for (control in listOf(next, label, today)) near(previous.boundsInRoot.center.y, control.boundsInRoot.center.y, "the month bar is one row")
            assertTrue(previous.boundsInRoot.right <= label.boundsInRoot.left && label.boundsInRoot.right <= next.boundsInRoot.left,
                "< October 2026 > reads left to right")
            assertTrue(next.boundsInRoot.right <= today.boundsInRoot.left, "Today follows the month arrows")
            assertTrue(nodes(scene).none { text(it) == "Previous month" || text(it) == "Next month" }, "the arrows carry no visible text")

            assertTrue(headingGap(scene, "Today") <= OldHeadingGap, "Today follows the day strip: gap ${headingGap(scene, "Today")}")
            click(nodes(scene).single { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab && text(it).startsWith("Sat 31") })
            frames(scene, 60)
            capture(scene, "phone-390-month-end")
            assertTrue(headingGap(scene, "Sat 31") <= OldHeadingGap, "the month's last day still lands under the strip: gap ${headingGap(scene, "Sat 31")}")
            click(nodes(scene).single { text(it) == "Today" && it.config.contains(SemanticsActions.OnClick) && it.boundsInRoot.top < 80f }); frames(scene, 60)
            assertTrue(headingGap(scene, "Today") <= OldHeadingGap, "Today returns under the strip: gap ${headingGap(scene, "Today")}")

            val bar = previous.boundsInRoot
            val listTop = list(scene).boundsInRoot.top
            val type = nodes(scene).single { text(it) == "Type: All" }
            assertTrue(type.boundsInRoot.top >= bar.bottom, "filters sit under the month bar")
            drag(scene, from = Offset(195f, 760f), to = Offset(195f, 360f))
            frames(scene, 40)
            capture(scene, "phone-390-scrolled")
            samePlace(bar, described(scene, "Previous month").boundsInRoot, "the month bar stays put while the list scrolls")
            val collapsedTop = list(scene).boundsInRoot.top
            assertTrue(collapsedTop <= bar.bottom + 24f, "the list rises to the month bar; was $listTop, now $collapsedTop, bar ${bar.bottom}")
            assertTrue(listTop - collapsedTop >= 100f, "the filters and dates give their space to the list ($listTop -> $collapsedTop)")
            assertTrue(list(scene).boundsInRoot.height >= 844f - 120f, "the list fills the screen below the bar")

            drag(scene, from = Offset(195f, 300f), to = Offset(195f, 700f))
            frames(scene, 80)
            near(listTop, list(scene).boundsInRoot.top, "scrolling back brings the filters and dates back")
        } finally { scene.close() }
    }

    @Test fun phoneOpensWithTodayUnderTheDayStripWhenFewReleasesFollowIt() {
        val month = mutableIntStateOf(0)
        val scene = scene(390, 844, month, entries.filter { it.day <= days[14].id })
        try {
            frames(scene, 60)
            capture(scene, "phone-390-today-last")
            assertTrue(headingGap(scene, "Today") <= OldHeadingGap, "Today follows the day strip: gap ${headingGap(scene, "Today")}")
        } finally { scene.close() }
    }

    @Test fun phoneTodayFromAnotherMonthLandsOnTodayAgain() {
        val month = mutableIntStateOf(0)
        val next = days.map { it.copy(id = it.id.replace("-10-", "-11-"), label = "${it.weekday} ${it.number}") }
        val scene = scene(390, 844, month, entries + entries.map { it.copy(id = "next-${it.id}", day = it.day.replace("-10-", "-11-")) }, next)
        try {
            frames(scene, 60)
            click(described(scene, "Next month")); frames(scene, 60)
            assertTrue(nodes(scene).none { text(it) == "Today" && !it.config.contains(SemanticsActions.OnClick) }, "next month has no today")
            drag(scene, from = Offset(195f, 760f), to = Offset(195f, 360f)); frames(scene, 40)
            click(nodes(scene).first { text(it) == "Today" && it.config.getOrNull(SemanticsProperties.Role) == Role.Button }); frames(scene, 60)
            val top = list(scene).boundsInRoot.top
            val heading = nodes(scene).filter { text(it) == "Today" && !it.config.contains(SemanticsActions.OnClick) && it.boundsInRoot.top >= top }
            assertTrue(heading.any { it.boundsInRoot.top - top <= OldHeadingGap }, "Today is first in the list: $top, ${heading.map { it.boundsInRoot }}")
        } finally { scene.close() }
    }

    @Test fun monthArrowsDisableInPlaceAtTheBoundsAndTodayLightsUpAwayFromToday() {
        for ((name, width, height) in listOf(Triple("phone", 390, 844), Triple("desktop", 1440, 900))) {
            val month = mutableIntStateOf(0)
            val scene = scene(width, height, month)
            try {
                frames(scene)
                val previousAt = described(scene, "Previous month").boundsInRoot
                val nextAt = described(scene, "Next month").boundsInRoot
                click(described(scene, "Next month")); frames(scene)
                assertEquals(1, month.intValue, "$name: > moves one month forward")
                click(described(scene, "Previous month")); frames(scene)
                assertEquals(0, month.intValue, "$name: < moves one month back")
                month.intValue = 12; frames(scene)
                assertTrue(disabled(described(scene, "Next month")), "$name: > disables at +12")
                assertFalse(disabled(described(scene, "Previous month")), "$name: < stays enabled at +12")
                samePlace(nextAt, described(scene, "Next month").boundsInRoot, "$name: > keeps its place at +12")
                samePlace(previousAt, described(scene, "Previous month").boundsInRoot, "$name: < keeps its place at +12")
                capture(scene, "$name-upper-bound")
                month.intValue = -12; frames(scene)
                assertTrue(disabled(described(scene, "Previous month")), "$name: < disables at -12")
                assertFalse(disabled(described(scene, "Next month")), "$name: > stays enabled at -12")
                samePlace(previousAt, described(scene, "Previous month").boundsInRoot, "$name: < keeps its place at -12")
                val today = nodes(scene).first { text(it) == "Today" && it.config.getOrNull(SemanticsProperties.Role) == Role.Button }
                click(today); frames(scene)
                assertEquals(0, month.intValue, "$name: Today returns to the current month")
            } finally { scene.close() }
        }
    }

    @Test fun desktopMonthGridCarriesTheArrowsAndTheOnlyMonthLabel() {
        val month = mutableIntStateOf(0)
        val scene = scene(1440, 900, month)
        try {
            frames(scene)
            capture(scene, "desktop-1440-month")
            assertEquals(1, nodes(scene).count { text(it) == "October 2026" }, "one month label on the page")
            val label = nodes(scene).single { text(it) == "October 2026" }.boundsInRoot
            val all = nodes(scene).single { text(it) == "All month" }.boundsInRoot
            val previous = described(scene, "Previous month").boundsInRoot
            val next = described(scene, "Next month").boundsInRoot
            assertTrue(previous.right <= label.left && label.right <= next.left && next.right <= all.left, "< October 2026 > then All month")
            assertTrue(listOf(previous, next, all).all { kotlin.math.abs(it.center.y - label.center.y) <= 1f }, "the grid header is one row")
            assertTrue(nodes(scene).any { text(it) == "Type: All" }, "the filters stay in the control row")
            click(nodes(scene).single { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Sat 17, October 17") == true }); frames(scene)
            assertTrue(nodes(scene).any { text(it).contains("Show 17.1") }, "a grid day narrows the list")
            click(nodes(scene).single { text(it) == "All month" }); frames(scene)
            assertTrue(nodes(scene).any { text(it).contains("Show 1.1") }, "All month lists the whole month again")
        } finally { scene.close() }
    }

    private fun scene(width: Int, height: Int, month: androidx.compose.runtime.MutableIntState, shown: List<CalendarEntry> = entries,
        away: List<CalendarDay> = days) =
        ImageComposeScene(width, height, Density(1f)) {
            ViptvTheme(false) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    val shownDays = if (month.intValue == 0) days else away
                    CalendarScreen(shownDays, shown.filter { entry -> shownDays.any { it.id == entry.day } }, false, {}, {}, controls = true, month = month.intValue,
                        monthLabel = if (month.intValue == 0) "October 2026" else "Month ${month.intValue}",
                        monthChanged = { month.intValue = if (it == 0) 0 else (month.intValue + it).coerceIn(-12, 12) })
                }
            }
        }

    private val OldHeadingGap = 35f
    private fun headingGap(s: ImageComposeScene, label: String): Float {
        val strip = nodes(s).filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab }.maxOf { it.boundsInRoot.bottom }
        val heading = nodes(s).filter { text(it) == label && !it.config.contains(SemanticsActions.OnClick) && it.boundsInRoot.top >= strip }
            .minByOrNull { it.boundsInRoot.top } ?: fail("no $label heading under the day strip")
        return heading.boundsInRoot.top - strip
    }

    private var clock = 0L
    private fun frames(s: ImageComposeScene, count: Int = 20) = repeat(count) { s.render(clock++ * 16_666_667L).close() }
    private fun drag(s: ImageComposeScene, from: Offset, to: Offset) {
        var time = clock * 16L + 1_000L
        s.sendPointerEvent(PointerEventType.Press, from, type = PointerType.Touch, timeMillis = time)
        for (step in 1..20) {
            time += 16
            s.sendPointerEvent(PointerEventType.Move, from + (to - from) * (step / 20f), type = PointerType.Touch, timeMillis = time)
            s.render(clock++ * 16_666_667L).close()
        }
        time += 300
        s.sendPointerEvent(PointerEventType.Move, to, type = PointerType.Touch, timeMillis = time)
        s.sendPointerEvent(PointerEventType.Release, to, type = PointerType.Touch, timeMillis = time + 16)
    }
    private fun list(s: ImageComposeScene) = nodes(s).filter { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
        .maxBy { it.boundsInRoot.height }
    private fun described(s: ImageComposeScene, label: String) = nodes(s).singleOrNull {
        it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true && it.config.contains(SemanticsActions.OnClick)
    } ?: fail("no single control described as $label")
    private fun disabled(n: SemanticsNode) = n.config.contains(SemanticsProperties.Disabled)
    private fun click(n: SemanticsNode) = assertTrue(n.config[SemanticsActions.OnClick].action!!.invoke(), "clicked ${text(n)}")
    private fun nodes(s: ImageComposeScene) = s.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::flatten)
    private fun text(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
    private fun capture(s: ImageComposeScene, name: String) = System.getenv("VIPTV_CALENDAR_CAPTURE_DIR")?.let { path ->
        File(path).mkdirs()
        s.render(clock++ * 16_666_667L).use { image -> image.encodeToData()!!.use { File(path, "$name.png").writeBytes(it.bytes) } }
    }
    private fun near(expected: Float, actual: Float, message: String) =
        assertTrue(kotlin.math.abs(expected - actual) <= 1f, "$message: expected $expected, was $actual")
    private fun samePlace(expected: Rect, actual: Rect, message: String) = assertTrue(
        listOf(expected.left - actual.left, expected.top - actual.top, expected.right - actual.right, expected.bottom - actual.bottom)
            .all { kotlin.math.abs(it) <= 1f }, "$message: expected $expected, was $actual")
}
