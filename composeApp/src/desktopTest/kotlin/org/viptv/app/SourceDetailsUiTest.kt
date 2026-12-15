@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.viptv.app.features.sources.SOURCE_DETAILS_LABEL
import org.viptv.app.features.sources.SourceDetailsPanel
import org.viptv.app.features.sources.SourcesScreen
import org.viptv.app.features.sources.TvSourceInfo
import org.viptv.app.features.sources.TvSourcesScreen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import org.junit.Rule
import kotlin.test.*
import kotlin.time.TimeSource

class SourceDetailsUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val description = "Oak.Street.2026.2160p.WEB-DL.DUAL.DDP5.1.Atmos.DV.HDR10.H.265.MSubs-GROUP.mkv · MKV · HEVC · EAC3 · 14.2 GB · a tail the two-line window cannot hold"
    private fun onEdt(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)

    @Test fun holdingOkOnATvRowOffersSourceDetailsAndBackReturnsToIt() = onEdt {
        var chosen: SourceCandidate? = null
        val source = SourceCandidate("tv", "addon:fixture", "Torrentio 4K", detail = description, quality_height = 2160,
            presentation = SourcePresentation(provider_name = "Fixture Group"))
        Scene(1920, 1080, television = true) {
            TvSourcesScreen(null, listOf(source), false, null, { chosen = it }, {}, info = mapOf("tv" to TvSourceInfo("4K")))
        }.use { s ->
            s.frames(40)
            assertTrue(s.text(s.focused()!!).contains("Fixture Group"), "the first row takes focus")
            s.keyDown(Key.DirectionCenter)
            s.waitFor("the source menu") { s.menuItem(SOURCE_DETAILS_LABEL) != null }
            s.keyUp(Key.DirectionCenter)
            assertFalse(s.hasDetails(), "a hold opens the row's menu, not the panel")
            assertNull(chosen, "a hold does not play the source")
            assertTrue(s.menuItem(SOURCE_DETAILS_LABEL)!!.config[SemanticsActions.OnClick].action!!.invoke())
            s.waitFor("Source details") { s.hasDetails() }
            s.waitFor("the panel to take focus") { s.focused()?.let(s::text) == "Close" }
            assertEquals(1, s.descriptionNodes(), "the details panel holds the full text")
            s.keyDown(Key.Back); s.keyUp(Key.Back)
            s.waitFor("Source details to close") { !s.hasDetails() }
            assertTrue(s.text(s.focused()!!).contains("Fixture Group"), "Back returns to the row it came from")
            assertNull(chosen)
        }
    }

    @Test fun holdingADesktopRowOffersSourceDetailsWithItsFullText() = onEdt {
        val source = SourceCandidate("desktop", "addon:fixture", "Torrentio 4K", detail = description, quality_height = 2160,
            presentation = SourcePresentation(provider_name = "Fixture Group"))
        Scene(1440, 900) { SourcesScreen(null, listOf(source), false, null, {}, {}) }.use { s ->
            s.frames(40)
            val at = s.row("Fixture Group").boundsInRoot.center
            val held = s.hold(at, "the source menu") { s.menuItem(SOURCE_DETAILS_LABEL) != null }
            s.waitFor("the source menu") { s.menuItem(SOURCE_DETAILS_LABEL) != null }
            held()
            assertFalse(s.hasDetails(), "a hold opens the row's menu, not the panel")
            assertTrue(s.menuItem(SOURCE_DETAILS_LABEL)!!.config[SemanticsActions.OnClick].action!!.invoke())
            s.waitFor("Source details") { s.hasDetails() }
            s.waitFor("the panel to take focus") { s.focused()?.let(s::text) == "Close" }
            assertEquals(1, s.descriptionNodes(), "the details panel holds the full text")
            s.keyDown(Key.Escape); s.keyUp(Key.Escape)
            s.waitFor("Source details to close") { !s.hasDetails() }
            assertTrue(s.text(s.focused()!!).contains("Fixture Group"), "closing returns to the row")
        }
    }

    @Test fun theDetailsPanelShowsTheFullDescriptionAndClosesToItsRow() {
        var closed = false
        val source = SourceCandidate("panel", "addon:fixture", "Torrentio 4K", detail = description)
        Scene(1920, 1080, television = true) {
            SourceDetailsPanel(source, television = true, scale = 1f, dismiss = { closed = true })
        }.use { s ->
            s.frames(20)
            s.pane()
            assertEquals(1, s.descriptionNodes())
            assertTrue(s.unmerged().any { s.text(it) == "Torrentio 4K" })
            assertEquals("Close", s.text(s.focused()!!), "focus starts on Close")
            assertTrue(s.focused()!!.config[SemanticsActions.OnClick].action!!.invoke())
            s.frames()
            assertTrue(closed)
        }
    }

    private inner class Scene(width: Int, height: Int, television: Boolean = false, content: @Composable () -> Unit) : AutoCloseable {
        private var frame = 0L
        private val scene = ImageComposeScene(width, height, Density(1f)) {
            ViptvTheme(television) { Surface(Modifier.fillMaxSize(), color = Palette.background) { content() } }
        }.also { scene -> repeat(16) { scene.render(frame++ * 16_666_667L).close() } }

        fun frames(count: Int = 6) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        fun merged() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
        fun unmerged() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
        fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        fun focused() = merged().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
        fun row(label: String) = merged().single { it.config.contains(SemanticsActions.OnClick) && text(it).contains(label) }
        fun pane() = unmerged().single { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Source details" }
        fun menuItem(label: String) = merged().firstOrNull {
            it.config.contains(SemanticsActions.OnClick) && text(it) == label
        }

        suspend fun hold(at: androidx.compose.ui.geometry.Offset, what: String, until: () -> Boolean): () -> Unit {
            var clock = 1_000L
            scene.sendPointerEvent(PointerEventType.Press, at, type = PointerType.Touch, timeMillis = clock)
            val pressed = TimeSource.Monotonic.markNow()
            awaitState(what = what) { clock = 1_000L + pressed.elapsedNow().inWholeMilliseconds; scene.render(clock * 1_000_000L).close(); until() }
            return {
                scene.sendPointerEvent(PointerEventType.Release, at, type = PointerType.Touch, timeMillis = clock)
            }
        }
        fun hasDetails() = unmerged().any { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Source details" }
        fun descriptionNodes(): Int {
            val pane = unmerged().firstOrNull { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Source details" }
                ?: return unmerged().count { text(it) == description }
            return flatten(pane).count { text(it) == description }
        }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        fun keyDown(key: Key) { scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)) }
        fun keyUp(key: Key) { scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp)) }
        suspend fun waitFor(what: String, condition: () -> Boolean) {
            if (!condition()) frame = scene.awaitRender(from = frame, what = what, condition = condition)
        }
        override fun close() = scene.close()
    }
}
