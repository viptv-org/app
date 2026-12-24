package org.viptv.app.features.live

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.DeterministicImageLoaderRule
import org.viptv.app.FRAME_NANOS
import org.viptv.app.Surfaces
import org.viptv.app.UiThreadRule
import org.viptv.app.renderFrame
import org.viptv.app.uiScene
import org.viptv.app.components.LocalTvTabFocus
import org.viptv.app.components.TvNavigation
import org.viptv.app.components.TvTabFocus
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.math.roundToInt
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvLiveBackUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val opened = LiveClock(1_796_869_800_000, 1_796_871_240_000)
    private fun LiveClock.halfHourLater() = LiveClock(originMillis + HALF_HOUR, nowMillis + HALF_HOUR)

    private fun channels(clock: LiveClock) = (1..60).map { row ->
        val shift = ((clock.originMillis - opened.originMillis) / 60_000).toInt()
        LiveChannel(Card(MediaIdentity("c$row", "live", emptyList()), provider_id = "m3u:1", title = "Channel $row", badges = emptyList()),
            number = "$row", id = "live$row", connectionId = "m3u:1", programs = listOf(
                LiveProgram("a$row", "Morning $row", -shift, 60 - shift),
                LiveProgram("b$row", "Noon $row", 60 - shift, 150 - shift),
                LiveProgram("c$row", "Evening $row", 150 - shift, 330 - shift)))
    }

    private inner class Guide : AutoCloseable {
        var clock by mutableStateOf(opened)
        private var visiting by mutableStateOf(true)
        private var frame = 0L
        private val tabs = TvTabFocus()
        private lateinit var focus: FocusManager
        private val scene = uiScene(Surfaces.tv.width, Surfaces.tv.height, Density(Surfaces.tv.density)) {
            Surfaces.tv.Themed {
                focus = LocalFocusManager.current
                val routes = rememberSaveableStateHolder()
                CompositionLocalProvider(LocalTvTabFocus provides tabs, LocalLiveClock provides clock) {
                    Column(Modifier.fillMaxSize().background(Palette.background)) {
                        if (visiting) {
                            TvNavigation(Screen.Live, null) {}
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                routes.SaveableStateProvider("live") {
                                    LiveScreen(channels(clock), true, 0, clock.nowMinute, {}, recent = (30 downTo 11).map { "live$it" })
                                }
                            }
                        }
                    }
                }
            }
        }

        init { frames(40) }

        fun frames(count: Int = 12) = repeat(count) { scene.renderFrame(frame++ * FRAME_NANOS) }
        private fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }.filter { it.layoutInfo.isPlaced }
        private fun label(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).joinToString(" ")
        fun picture() = nodes().filter { label(it).isNotBlank() }
            .map { "${label(it)} @${it.positionInRoot.x.roundToInt()},${it.positionInRoot.y.roundToInt()}" }
        fun focused() = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let(::label)
        fun shows(text: String) = nodes().any { label(it) == text }
        fun firstTime() = nodes().map(::label).first { Regex("\\d+:\\d\\d.*").matches(it) }

        fun press(key: Key, times: Int = 1) = repeat(times) {
            val used = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            if (!used) focus.moveFocus(when (key) {
                Key.DirectionUp -> FocusDirection.Up
                Key.DirectionDown -> FocusDirection.Down
                Key.DirectionLeft -> FocusDirection.Left
                else -> FocusDirection.Right
            })
            frames(3)
        }

        fun choose(text: String) {
            nodes().last { label(it) == text && it.config.contains(SemanticsActions.OnClick) }.config[SemanticsActions.OnClick].action!!.invoke()
            frames(30)
        }

        fun leave() { frames(30); visiting = false; frames() }

        fun comeBack(): List<String> {
            visiting = true; frames(1)
            return picture().also { frames(60) }
        }

        fun openFromTheTab() { tabs.chose(Screen.Live); visiting = true; frames(60) }

        fun walkIntoTheEvening() {
            press(Key.DirectionRight, 2)
            press(Key.DirectionDown, 20); press(Key.DirectionUp, 4)
        }

        override fun close() = scene.close()
    }

    private fun comesBackAsItWasLeft(guide: Guide) {
        guide.frames(30)
        val left = guide.picture(); val focused = guide.focused()
        guide.leave()
        assertEquals(left, guide.comeBack(), "the first frame after Back")
        assertEquals(left, guide.picture(), "settled after Back")
        assertEquals(focused, guide.focused())
    }

    @Test fun backKeepsTheTimeAndTheProgrammeTheGuideWasOn() = Guide().use { guide ->
        val now = guide.firstTime()
        guide.walkIntoTheEvening()
        assertEquals("46, Channel 46, Evening 46", guide.focused())
        assertNotEquals(now, guide.firstTime(), "the guide moved on to a later time")
        comesBackAsItWasLeft(guide)
    }

    @Test fun backKeepsAChosenChannelTile() = Guide().use { guide ->
        guide.press(Key.DirectionDown, 20); guide.press(Key.DirectionUp, 4)
        guide.press(Key.DirectionLeft)
        assertEquals("46, Channel 46", guide.focused())
        comesBackAsItWasLeft(guide)
    }

    @Test fun backKeepsTheFullGuideOpen() = Guide().use { guide ->
        guide.choose("Full guide")
        guide.press(Key.DirectionDown, 20); guide.press(Key.DirectionUp, 4)
        assertTrue(guide.shows("Show preview"))
        comesBackAsItWasLeft(guide)
    }

    @Test fun backKeepsTheRecentGroup() = Guide().use { guide ->
        guide.choose("Group: All"); guide.choose("Recent")
        assertTrue(guide.shows("Group: Recent"))
        guide.press(Key.DirectionDown, 18); guide.press(Key.DirectionUp, 2)
        assertEquals("16, Channel 16, Morning 16", guide.focused())
        comesBackAsItWasLeft(guide)
    }

    @Test fun aHalfHourAwayKeepsTheProgrammeAndItsTime() = Guide().use { guide ->
        guide.walkIntoTheEvening()
        val time = guide.firstTime()
        guide.leave()
        guide.clock = opened.halfHourLater()
        guide.comeBack()
        assertEquals("46, Channel 46, Evening 46", guide.focused())
        assertEquals(time, guide.firstTime())
    }

    @Test fun theLiveTabOpensTheGuideAtTheCurrentHalfHourWithItsPreview() = Guide().use { guide ->
        val now = guide.firstTime()
        guide.choose("Full guide")
        guide.walkIntoTheEvening()
        guide.leave()
        guide.openFromTheTab()
        assertEquals("Live", guide.focused(), "the navigation keeps focus")
        assertEquals(now, guide.firstTime())
        assertTrue(guide.shows("Full guide") && !guide.shows("Show preview"), "the preview is open")
        assertTrue(guide.shows("46 · Channel 46"), "the preview is on the channel last used: ${guide.picture()}")
    }

    private companion object { const val HALF_HOUR = 1_800_000L }
}
