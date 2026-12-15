package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import org.viptv.app.features.live.*
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvLiveFilterFocusTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun channel() = LiveChannel(
        Card(MediaIdentity("one", "live", emptyList()), provider_id = "m3u:1", title = "Fixture news", badges = emptyList()),
        id = "one", connectionId = "m3u:1", programs = listOf(LiveProgram("p1", "Morning news", 0, 60), LiveProgram("p2", "Late film", 60, 180)))

    private fun screen(search: ((String) -> Unit)? = null, playing: Boolean = false, resumed: () -> Unit = {},
        watched: (LiveChannel) -> Unit = {}): @Composable () -> Unit = {
        val channel = channel()
        TvLiveScreen(listOf(channel), 30, watched, groupLabels = mapOf("news" to "News", "sport" to "Sport"), groupChanged = {}, favoritesFilter = {},
            searchChanged = search, playing = channel.takeIf { playing }, resume = resumed)
    }

    @Test fun upFromTheGuideReachesGroupAndDownWalksThePanelBackToTheGuide() {
        Page(screen()).use { page ->
            page.focusGuide()
            page.press(Key.DirectionUp)
            assertEquals("Group: All", page.focusedControl(), "Up from the first row reaches Group, skipping the panel")
            page.press(Key.DirectionDown)
            assertEquals("Watch", page.focusedControl(), "Down from the controls lands on Watch")
            page.press(Key.DirectionRight)
            assertEquals("Full guide", page.focusedControl(), "Right walks the panel's actions")
            page.press(Key.DirectionUp)
            assertEquals("Group: All", page.focusedControl(), "Up from the panel reaches Group")
            page.press(Key.DirectionDown); page.press(Key.DirectionDown)
            assertEquals("Fixture news, Morning news", page.focusedGrid(), "Down from the panel enters the guide")
        }
    }

    @Test fun okOnALaterProgrammeSelectsItAndFocusesWatchSoTheNextOkPlays() {
        val watched = mutableListOf<String>()
        Page(screen(watched = { watched += it.id })).use { page ->
            page.focusGuide()
            page.press(Key.DirectionRight)
            assertEquals("Fixture news, Late film", page.focusedGrid(), "Right reaches the later programme")
            page.press(Key.Enter)
            assertEquals("Watch", page.focusedControl(), "OK on a later programme moves focus to Watch")
            assertTrue(page.nodes().count { page.text(it).contains("Late film") } >= 2, "the panel shows the chosen programme beside its guide block")
            assertEquals(emptyList(), watched, "the first OK selects without playing")
            page.press(Key.Enter)
            assertEquals(listOf("one"), watched, "the next OK plays that channel")
        }
    }

    @Test fun thePanelTileHoldsThePlayingPreviewWhereOkResumes() {
        var resumed = 0
        Page(screen(playing = true, resumed = { resumed++ })).use { page ->
            page.focusGuide()
            page.press(Key.DirectionUp); page.press(Key.DirectionDown); page.press(Key.DirectionLeft)
            assertTrue(page.focusedPreview(), "Left from Watch reaches the playing preview, focused '${page.focusedControl()}'")
            page.press(Key.Enter)
            assertEquals(1, resumed, "OK on the preview returns to full screen")
            page.press(Key.DirectionUp)
            assertEquals("Group: All", page.focusedControl(), "Up from the preview returns to Group")
        }
    }

    @Test fun leftFromGroupReachesTheChannelSearchAndDownLeavesItForGroup() {
        Page(screen(search = {})).use { page ->
            page.focusGuide()
            page.press(Key.DirectionUp)
            page.press(Key.DirectionLeft)
            assertTrue(page.focusedEditor(), "Left from Group reaches the channel search field, focused '${page.focusedControl()}'")
            page.press(Key.DirectionDown)
            assertEquals("Group: All", page.focusedControl(), "Down from the field returns to Group")
        }
    }

    private class Page(content: @Composable () -> Unit) : AutoCloseable {
        private var focusManager: FocusManager? = null
        private var frame = 0L
        private val scene = ImageComposeScene(1920, 1080, Density(1f)) {
            ViptvTheme(television = true) {
                focusManager = LocalFocusManager.current
                Surface(Modifier.fillMaxSize(), color = Palette.background) { content() }
            }
        }.also { s -> repeat(20) { s.render(frame++ * 16_666_667L).close() } }

        fun frames(count: Int = 20) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        fun focusedText() = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let(::text)
        fun focusedEditor() = nodes().any {
            it.config.getOrNull(SemanticsProperties.Focused) == true && it.config.contains(SemanticsActions.SetText) }
        private fun focused() = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
        fun focusedControl() = focused()?.let { node -> text(node).ifEmpty { flatten(node).drop(1).map(::text).filter(String::isNotEmpty).joinToString(" ") } }
        fun focusedGrid() = focused()?.config?.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
        fun focusedPreview() = focused()?.let { node -> flatten(node).any { text(it).startsWith("Playing ·") } } == true

        fun until(what: String, condition: () -> Boolean) {
            val deadline = System.nanoTime() + 10_000_000_000L
            while (!condition()) { check(System.nanoTime() < deadline) { "timed out waiting for $what" }; frames(2) }
        }

        fun focusGuide() {
            until("the guide") { nodes().any { text(it) == "Morning news" } }
            until("the guide's focus") { focusedGrid() == "Fixture news, Morning news" }
        }

        // Desktop maps no arrow key to a focus move, so an unconsumed D-pad press has to drive the focus manager.
        fun press(key: Key) {
            val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            frames()
            if (!consumed && key in listOf(Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown)) {
                focusManager!!.moveFocus(when (key) {
                    Key.DirectionLeft -> FocusDirection.Left
                    Key.DirectionRight -> FocusDirection.Right
                    Key.DirectionUp -> FocusDirection.Up
                    else -> FocusDirection.Down
                })
                frames()
            }
        }

        override fun close() = scene.close()
    }
}
