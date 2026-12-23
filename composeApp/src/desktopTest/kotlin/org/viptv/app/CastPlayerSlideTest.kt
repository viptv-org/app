package org.viptv.app

import androidx.compose.ui.graphics.toArgb
import org.junit.Rule
import org.viptv.app.cast.CastEvent
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@TestTimeout(180)
class CastPlayerSlideTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val phones = listOf("phone-390", "phone-360").map(NoticeLayout::named)
    private val textSizes = listOf(1f, 2f)
    private var tabInBar = 0f

    private fun NoticeStage.startCasting(textSize: Float) {
        castMessageGone()
        open(Screen.Home, textSize)
        cast(true); castHears(CastEvent.FirstFrame(null))
        frames(40)
        tabInBar = tabTop() - assertNotNull(layout.tabBar(Screen.Home)).top
        assertEquals(0f, slid(), "$name: the bar starts at rest")
    }

    private fun NoticeStage.barTop() = tabTop() - tabInBar
    private fun NoticeStage.slid() = barTop() - assertNotNull(layout.tabBar(Screen.Home)).top

    private fun NoticeStage.assertThePlayerEndsAtTheBar(what: String): Float {
        pixels().use { shown ->
            val player = assertNotNull(castMiniBounds())
            val bar = barTop().roundToInt()
            val pageEnd = layout.height - keyboard
            for (x in listOf(player.left.toInt() + 5, player.right.toInt() - 5)) {
                val rows = (player.top.toInt() + 3 until pageEnd).groupBy { shown.getColor(x, it) }
                val playerEnd = rows[Palette.raised.toArgb()].orEmpty().maxOfOrNull { it + 1 }
                assertEquals(minOf(bar, pageEnd), playerEnd, "$name, $what: at x $x the player ends at $playerEnd and the bar starts at $bar")
                assertTrue(rows.keys.all { it == Palette.raised.toArgb() || it == Palette.background.toArgb() },
                    "$name, $what: at x $x something else shows at ${rows.filterKeys { it != Palette.raised.toArgb() && it != Palette.background.toArgb() }.values.flatten()}")
            }
            return barTop()
        }
    }

    private fun NoticeStage.follow(frames: Int, what: String) = (1..frames).map { assertThePlayerEndsAtTheBar("$what, frame $it") }
    private fun NoticeStage.scrollDown() = scroll(100f)
    private fun NoticeStage.scrollUp() = scroll(-3f)

    private fun everyPhone(check: NoticeStage.() -> Unit) {
        for (phone in phones) NoticeStage(phone, deterministicImages).use { stage ->
            for (size in textSizes) { stage.startCasting(size); stage.check() }
        }
    }

    @Test fun thePlayerAndTheBarSlideDownAndUpAsOne() = everyPhone {
        scrollDown()
        val down = follow(20, "sliding down")
        assertTrue(down.zipWithNext().all { (a, b) -> b >= a } && down.distinct().size > 6, "$name: the bar slid through $down")
        assertEquals(layout.height.toFloat(), down.last(), "$name: the bar is out of the window")
        scrollUp()
        val up = follow(20, "sliding up")
        assertTrue(up.zipWithNext().all { (a, b) -> b <= a } && up.distinct().size > 6, "$name: the bar slid through $up")
        assertEquals(0f, slid(), "$name: the bar is back at rest")
    }

    @Test fun theyTurnAroundHalfwayAsOne() = everyPhone {
        val travel = layout.height - barAtRest()
        scrollDown()
        val down = follow(6, "sliding down")
        scrollUp()
        val path = down + follow(24, "turning around")
        assertTrue((path.max() - barAtRest()) / travel in 0.25f..0.75f, "$name: the bar turned around at ${path.max()} of $path")
        assertTrue(path.zipWithNext().all { (a, b) -> abs(b - a) <= travel / 5 }, "$name: the bar jumped: $path")
        assertEquals(0f, slid(), "$name: the bar is back at rest")
    }

    @Test fun withReducedMotionTheyJumpInTheSameFrame() = everyPhone {
        reducedMotion = true
        frames(2)
        val ends = setOf(barAtRest(), layout.height.toFloat())
        scrollDown()
        val down = follow(12, "jumping down")
        assertTrue(ends.containsAll(down) && down.last() == layout.height.toFloat(), "$name: the bar passed through $down")
        scrollUp()
        val up = follow(12, "jumping up")
        assertTrue(ends.containsAll(up) && up.last() == barAtRest(), "$name: the bar passed through $up")
        reducedMotion = null
    }

    @Test fun theySlideAsOneWhenTheKeyboardHidesTheBar() = everyPhone {
        keyboard = 280
        val away = follow(20, "keyboard opened")
        assertEquals(layout.height - 280f, assertNotNull(castMiniBounds()).bottom, "$name: the player sits on the keyboard")
        assertTrue(away.last() >= layout.height - 280f, "$name: the bar is under the keyboard: $away")
        keyboard = 0
        follow(20, "keyboard closed")
        assertEquals(0f, slid(), "$name: the bar is back at rest")
    }

    private fun NoticeStage.barAtRest() = assertNotNull(layout.tabBar(Screen.Home)).top
}
