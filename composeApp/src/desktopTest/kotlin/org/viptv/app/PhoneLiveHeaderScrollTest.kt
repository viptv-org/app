package org.viptv.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.cast.CastEvent
import org.viptv.app.features.live.PhoneGuideTimelineTag
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.LiveChannel
import org.viptv.engine.wire.LiveGuide
import org.viptv.engine.wire.LivePage
import org.viptv.engine.wire.LiveProgram
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestTimeout(300)
@RunWith(CaseRunner::class)
class PhoneLiveHeaderScrollTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val names = listOf("Harbour News", "Field Sports", "Orchard Kids", "Night Cinema", "Garden Plus", "River Music", "Summit Travel", "Lantern Drama",
        "Meadow Food", "Quarry History", "Tide Weather", "Forest Docs", "Bridge Comedy", "Coast Classics")
    private val channels = names.mapIndexed { index, name -> LiveChannel("c$index", "m3u:1",
        Card(MediaIdentity("c$index", "live", emptyList()), provider_id = "m3u:1", title = name, badges = emptyList()), number = 100L + index, display_name = name) }
    private val guides = System.currentTimeMillis().let { now -> channels.associate { channel -> channel.id to LiveGuide(channel.id, (0..9).map { slot ->
        LiveProgram("${channel.id}-$slot", "Programme ${slot + 1}", start_millis = now + (slot - 1) * HOUR, end_millis = now + slot * HOUR) }, Availability.AVAILABLE) } }

    private class Area(val top: Float, val bottom: Float) { val height get() = bottom - top }

    private fun NoticeStage.live(textSize: Float, casting: Boolean = false): Area {
        castMessageGone()
        open(Screen.Live, textSize)
        val page = LivePage(channels = channels, groups = emptyList(), connections = emptyList(), complete = true,
            availability = Availability.AVAILABLE)
        controller.mutable.value = controller.state.value.copy(livePage = page, liveGuides = guides)
        if (casting) { cast(true); castHears(CastEvent.FirstFrame(null)) }
        frames(40)
        return Area(searchTop(),
            castMiniBounds()?.top ?: layout.tabBar(Screen.Live)?.takeIf { keyboard == 0 }?.top ?: (layout.height - maxOf(layout.bottom, keyboard)).toFloat())
    }

    private fun SemanticsNode.says(): List<String> = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
        config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + children.flatMap { it.says() }
    private fun NoticeStage.pressable(label: String) = nodes()
        .firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null && it.says().any { said -> said == label || said.endsWith(" $label") } }
    private fun NoticeStage.button(label: String): Rect? = pressable(label)?.bounds
    private fun NoticeStage.press(label: String) { assertNotNull(pressable(label), label).config[SemanticsActions.OnClick].action!!.invoke() }
    private fun NoticeStage.rows(): Map<String, Rect> = nodes().mapNotNull { node ->
        val name = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().firstNotNullOfOrNull { said -> names.find(said::endsWith) }
        name?.takeIf { node.config.getOrNull(SemanticsActions.OnClick) != null }?.let { it to node.bounds }
    }.toMap()
    private fun NoticeStage.searchTop() = nodes().first { it.config.getOrNull(SemanticsActions.SetText) != null }.bounds.top
    private fun NoticeStage.timeline() = nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == PhoneGuideTimelineTag }
    private fun NoticeStage.rulerTop() = timeline().bounds.top
    private fun NoticeStage.scrollTimeline() {
        timeline().config[SemanticsActions.ScrollBy].action!!.invoke(400f, 0f)
        frames(40)
    }
    private fun NoticeStage.dragList(area: Area, by: Float) {
        val middle = (area.top + area.bottom) / 2
        drag(Offset(layout.width * 0.85f, middle - by / 2), by)
        frames(20)
    }
    private fun NoticeStage.untilItStops(area: Area, step: Float, look: () -> Unit = {}) {
        look()
        do {
            val before = rulerTop() to rows()
            dragList(area, step)
            look()
        } while (before != rulerTop() to rows())
    }
    private fun NoticeStage.wheelToTheEnd(area: Area) {
        do {
            val before = rulerTop() to rows()
            repeat(6) { scroll(5f, Offset(layout.width * 0.85f, area.bottom - 14)); frames(4) }
            frames(20)
        } while (before != rulerTop() to rows())
    }
    private fun NoticeStage.toTheEnd(area: Area) = untilItStops(area, -area.height * 0.9f)

    data class Shown(val phone: String, val textSize: Float, val casting: Boolean) {
        override fun toString() = "$phone at text $textSize${if (casting) " while casting" else ""}"
    }

    private val everyPhone = listOf("phone-390", "phone-360", "phone-landscape", "phone-landscape-small").flatMap { phone ->
        listOf(1f, 1.3f, 2f).flatMap { size -> listOf(false, true).map { Shown(phone, size, casting = it) } }
    }
    private val tallerPhone = NoticeLayout("phone-390-taller", 390, 876, NoticeLayout.Kind.Touch, listOf(2f), top = 40, bottom = 24)
    private val leftAndOpenedAgain = everyPhone.filter { !it.casting && it.textSize != 1.3f }

    private fun on(shown: Shown, check: NoticeStage.(textSize: Float, casting: Boolean, what: String) -> Unit) =
        NoticeStage(NoticeLayout.named(shown.phone), deterministicImages).use { stage -> stage.check(shown.textSize, shown.casting, "$shown") }

    @Test @Each("everyPhone") fun aWholeChannelRowAndThePanelsButtonsAreInReach(shown: Shown) = on(shown) { size, casting, what ->
        val area = live(size, casting)
        val rowHeight = rows().values.first().height
        val reached = mutableSetOf<String>()
        var best = 0f
        untilItStops(area, -area.height * 0.6f) {
            listOf("Watch", "Full guide").filterTo(reached) { label -> button(label)?.let { it.top >= area.top && it.bottom <= area.bottom } == true }
            val rowsFrom = maxOf(area.top, timeline().bounds.takeIf { it.top >= area.top - 1 }?.bottom ?: area.top)
            best = maxOf(best, rows().values.maxOfOrNull { minOf(it.bottom, area.bottom) - maxOf(it.top, rowsFrom) } ?: 0f)
        }
        assertEquals(setOf("Watch", "Full guide"), reached, "$what: the panel's buttons in the ${area.height} px above the bars")
        assertTrue(best >= minOf(rowHeight, area.height) - 1, "$what: $best of a $rowHeight px row shows in ${area.height} px")
    }

    @Test fun theHeaderStaysPutWhereTwoRowsFitBesideIt() {
        for (casting in listOf(false, true)) for (keys in listOf(0, 280)) NoticeStage(NoticeLayout.named("phone-390"), deterministicImages).use { stage ->
            with(stage) {
                keyboard = keys
                val area = live(1f, casting)
                val what = "casting $casting, keyboard $keys"
                val ruler = rulerTop(); val watch = button("Watch"); val first = rows().keys.first()
                toTheEnd(area)
                assertEquals(ruler, rulerTop(), "$what: the ruler")
                assertEquals(watch, button("Watch"), "$what: the panel")
                assertTrue(first !in rows() && names.last() in rows(), "$what: the list scrolled to ${rows().keys}")
            }
        }
    }

    @Test @Each("everyPhone") fun theLastRowScrollsClearOfJumpToNowAndStaysAboveTheBarsOnceItIsPressed(shown: Shown) = on(shown) { size, casting, what ->
        val area = live(size, casting)
        scrollTimeline()
        val before = assertNotNull(button("Jump to now"), "$what: jump to now shows")
        assertTrue(before.bottom <= area.bottom || before.top - timeline().bounds.bottom < 10, "$what: jump to now is at $before, the ruler at ${timeline().bounds}, the bars start at ${area.bottom}")
        toTheEnd(area)
        val pill = assertNotNull(button("Jump to now"))
        val last = assertNotNull(rows()[names.last()], "$what: the last row")
        assertTrue(last.bottom <= pill.top && pill.bottom <= area.bottom, "$what: the last row ends at ${last.bottom}, jump to now is at $pill, the bars start at ${area.bottom}")
        press("Jump to now")
        frames(90)
        assertEquals(0f, timeline().config[SemanticsProperties.HorizontalScrollAxisRange].value(), "$what: the timeline is back at now")
        assertNull(button("Jump to now"), "$what: jump to now is gone")
        assertTrue(assertNotNull(rows()[names.last()]).bottom <= area.bottom, "$what: the last row stays above the bars")
    }

    @Test @Each("leftAndOpenedAgain") fun backRestoresTheRowsWithTheHeaderAway(shown: Shown) = on(shown) { size, _, what ->
        val area = live(size)
        wheelToTheEnd(area)
        val live = controller.state.value
        val rows = rows(); val ruler = rulerTop()
        controller.mutable.value = live.copy(screen = Screen.Library)
        frames(30)
        assertTrue(rows().isEmpty(), "$what: Live is gone")
        controller.mutable.value = live
        frames(40)
        assertEquals(ruler, rulerTop(), "$what: the header")
        assertEquals(rows, rows(), "$what: the rows")
    }

    @Test fun aTallerPanelLeavesTheRowsWhereTheyAreWhileItIsAway() = NoticeStage(NoticeLayout.named("phone-390"), deterministicImages).use { stage ->
        with(stage) {
            val area = live(2f, casting = true)
            val tall = rulerTop()
            press("Field Sports"); frames(20)
            assertTrue(rulerTop() < tall, "the panel for Field Sports is the shorter one")
            val page = nodes().filter { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }.maxBy { it.size.height }.config
            page[SemanticsActions.ScrollBy].action!!.invoke(0f, page[SemanticsProperties.VerticalScrollAxisRange].maxValue())
            frames(60)
            val ruler = rulerTop(); val rows = rows()
            assertEquals(area.top, ruler, 13f, "the panel is away")
            press("Harbour News"); frames(20)
            assertEquals(ruler, rulerTop(), "the ruler")
            assertEquals(rows, rows(), "the rows")
        }
    }

    @Test fun aTallerPanelMovesTheScrolledRowsNoFurtherThanTheRuler() = NoticeStage(tallerPhone, deterministicImages).use { stage ->
        with(stage) {
            val area = live(2f)
            press("Field Sports"); frames(20)
            val short = rulerTop()
            wheelToTheEnd(area)
            assertEquals(short, rulerTop(), "two rows fit beside the shorter panel")
            val last = rows().getValue(names.last())
            press("Coast Classics"); frames(20)
            assertEquals(last.top + rulerTop() - short, rows().getValue(names.last()).top)
        }
    }

    @Test fun aDragOnTheHeaderCarriesOnIntoTheListAndBack() = NoticeStage(NoticeLayout.named("phone-390"), deterministicImages).use { stage ->
        with(stage) {
            val area = live(2f)
            val start = rulerTop(); val header = start - area.top
            val row = rows().keys.first(); val rowTop = rows().getValue(row).top; val underRuler = rowTop - start
            drag(Offset(layout.width * 0.6f, start - 20), -header * 0.7f)
            frames(20)
            val away = start - rulerTop()
            assertTrue(away in header * 0.5f..header * 0.7f, "the header moved $away of $header")
            drag(Offset(layout.width * 0.6f, area.top + 60), away - header - 100)
            frames(20)
            val moved = rowTop - (rows()[row]?.top ?: error("$row is gone"))
            assertTrue(moved > header + 20, "the row moved $moved, the header is $header high")
            repeat(4) { dragList(area, 400f) }
            assertEquals(area.top, searchTop(), "the header is back")
            assertEquals(underRuler, rows().getValue(row).top - rulerTop(), "the first row is back")
        }
    }

    @Test fun aFlingOnTheHeaderCarriesOnIntoTheList() = NoticeStage(NoticeLayout.named("phone-390"), deterministicImages).use { stage ->
        with(stage) {
            val area = live(2f)
            val row = rows().keys.first()
            drag(Offset(layout.width * 0.6f, rulerTop() - 20), -350f, letGo = true)
            frames(120)
            assertTrue(rulerTop() <= area.top && (rows()[row]?.top ?: Float.NEGATIVE_INFINITY) < timeline().bounds.bottom - 40, "the ruler is at ${rulerTop()} and $row at ${rows()[row]}")
        }
    }

    @Test fun theTabBarLeavesWithTheHeaderAndComesBackWithIt() = NoticeStage(NoticeLayout.named("phone-390"), deterministicImages).use { stage ->
        with(stage) {
            val area = live(2f)
            val bar = assertNotNull(button("Home")).top
            dragList(area, -300f); frames(20)
            assertTrue(assertNotNull(button("Home")).top >= layout.height, "the bar left")
            assertTrue(rulerTop() > area.top, "while the header was still leaving")
            dragList(area, 400f); frames(20)
            assertEquals(bar, assertNotNull(button("Home")).top, "the bar is back")
        }
    }

    private companion object { const val HOUR = 3_600_000L }
}
