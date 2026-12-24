package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.ContinueWatchingHost.Companion.card
import org.viptv.app.features.live.LiveChannel
import org.viptv.app.features.live.LiveProgram
import org.viptv.app.features.live.LiveScreen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class LiveGuideClickUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private enum class Layout(val width: Int, val height: Int, val mouse: Boolean = false) {
        Phone(390, 844), Tablet(834, 1112), Desktop(1440, 900, mouse = true)
    }

    private val wide = listOf(Layout.Tablet, Layout.Desktop)
    private val channels = (1..30).map {
        val number = "%02d".format(it)
        LiveChannel(card(it).copy(title = "Channel $number", subtitle = null), id = "live$number", connectionId = "m3u:1",
            programs = if (it == NO_PROGRAMMES) emptyList() else listOf(LiveProgram("now$number", "Now $number", 0, 60), LiveProgram("later$number", "Later $number", 60, 180)))
    }

    @Test fun oneClickOnAProgrammeOnNowPlaysIt() = on(wide) { guide ->
        guide.click("Now 05")
        assertEquals(listOf("live05"), guide.watched, "${guide.layout}: one click on a programme on now")
        guide.comesBackShowing("Channel 05", "Now 05", block = "Now 05")
    }

    @Test fun oneClickOnALiveBlockPlaysIt() = on(wide) { guide ->
        guide.click("Live")
        assertEquals(listOf("live06"), guide.watched, "${guide.layout}: one click on a Live block")
        guide.comesBackShowing("Channel 06", block = "Live")
    }

    @Test fun oneClickOnALaterProgrammeOnlyShowsIt() = on(wide) { guide ->
        guide.click("Later 05")
        assertEquals(emptyList(), guide.watched, "${guide.layout}: a later programme")
        assertEquals(listOf("Channel 05", "Later 05"), guide.panel(), "${guide.layout}")
    }

    @Test fun aChannelTilePlaysOnItsSecondClick() = on(wide) { guide ->
        guide.click("Channel 05")
        assertEquals(emptyList(), guide.watched, "${guide.layout}: the first click on a tile")
        assertEquals(listOf("Channel 05", "Now 05"), guide.panel(), "${guide.layout}")
        guide.click("Channel 05")
        assertEquals(listOf("live05"), guide.watched, "${guide.layout}: the second click on a tile")
    }

    @Test fun aDragFromABlockOnNowPlaysNothing() = on(wide) { guide ->
        for (block in listOf("Now 05", "Live")) {
            guide.drag(block)
            assertEquals(emptyList(), guide.watched, "${guide.layout}: a drag from $block")
            assertEquals(listOf("Channel 01", "Now 01"), guide.panel(), "${guide.layout}: a drag from $block")
        }
    }

    @Test fun enterOnAFocusedBlockOnNowPlaysItOnce() {
        for ((block, channel) in listOf("Now 05" to "live05", "Live" to "live06")) on(wide) { guide ->
            guide.enter(block)
            assertEquals(listOf(channel), guide.watched, "${guide.layout}: Enter on $block")
        }
    }

    @Test fun aPhoneBlockOnNowPlaysOnItsSecondTap() {
        for ((block, channel) in listOf("Now 05" to "live05", "Live" to "live06")) on(listOf(Layout.Phone)) { guide ->
            guide.click(block)
            assertEquals(emptyList(), guide.watched, "the first tap on $block")
            assertEquals("Channel ${channel.removePrefix("live")}", guide.panel().first(), "the first tap on $block")
            guide.click(block)
            assertEquals(listOf(channel), guide.watched, "the second tap on $block")
        }
    }

    private fun on(layouts: List<Layout>, check: (Guide) -> Unit) = layouts.forEach { layout ->
        Guide(layout).use { guide -> guide.frames(40); check(guide) }
    }

    private inner class Guide(val layout: Layout) : AutoCloseable {
        val watched = mutableListOf<String>()
        private var visiting by mutableStateOf(true)
        private var frame = 0L
        private val scene = ImageComposeScene(layout.width, layout.height, Density(1f)) {
            ViptvTheme(false, pointer = layout.mouse) {
                val routes = rememberSaveableStateHolder()
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    if (visiting) routes.SaveableStateProvider("live") { LiveScreen(channels, false, 0, 30, { watched += it.id }) }
                }
            }
        }

        override fun close() = scene.close()
        fun frames(count: Int = 12) = repeat(count) { scene.renderSettlingFrame(frame++ * FRAME_NANOS, it, count) }

        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun texts(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        private fun clickable(node: SemanticsNode) = node.config.contains(SemanticsActions.OnClick)
        private fun target(text: String) = nodes().single { clickable(it) && text in texts(it) }

        fun panel() = nodes().filterNot(::clickable).flatMap(::texts).filter { it.matches(Regex("(Channel|Now|Later) \\d+")) }

        private fun pointer(type: PointerEventType, at: Offset) = scene.sendPointerEvent(type, at,
            timeMillis = frame * FRAME_NANOS / 1_000_000L,
            type = if (layout.mouse) PointerType.Mouse else PointerType.Touch,
            buttons = PointerButtons(isPrimaryPressed = type != PointerEventType.Release).takeIf { layout.mouse },
            button = PointerButton.Primary.takeIf { layout.mouse && type != PointerEventType.Move })

        fun click(text: String) {
            val at = target(text).boundsInRoot.center
            pointer(PointerEventType.Press, at); frames(3)
            pointer(PointerEventType.Release, at); frames(40)
        }

        fun drag(text: String) {
            val from = target(text).boundsInRoot.center
            pointer(PointerEventType.Press, from); frames(8)
            for (step in 1..20) { pointer(PointerEventType.Move, from - Offset(0f, step * 5f)); frames(1) }
            pointer(PointerEventType.Release, from - Offset(0f, 100f)); frames(60)
        }

        private fun key(key: Key) {
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); frames(2)
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp)); frames()
        }

        fun enter(text: String) {
            key(Key.Tab)
            target(text).config[SemanticsActions.RequestFocus].action!!.invoke(); frames()
            assertEquals(true, target(text).config.getOrNull(SemanticsProperties.Focused), "$layout: $text has focus")
            key(Key.Enter)
        }

        fun comesBackShowing(vararg panel: String, block: String) {
            val place: Rect = target(block).boundsInRoot
            visiting = false; frames()
            visiting = true; frames(60)
            assertEquals(panel.toList(), panel(), "$layout: the panel after Back")
            assertEquals(place, target(block).boundsInRoot, "$layout: $block after Back")
        }
    }

    private companion object { const val NO_PROGRAMMES = 6 }
}
