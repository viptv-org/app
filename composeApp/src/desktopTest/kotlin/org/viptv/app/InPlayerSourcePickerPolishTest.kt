@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import org.junit.Rule
import org.viptv.app.components.TextButton
import org.viptv.app.components.requestFocusWhenPlaced
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.features.sources.BrowserSourceDrawer
import org.viptv.app.features.sources.SOURCE_DETAILS_LABEL
import org.viptv.app.features.sources.SOURCE_MENU_TARGET_LABEL
import org.viptv.app.features.sources.SourcesScreen
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.*

class InPlayerSourcePickerPolishTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val liveTitle = Card(MediaIdentity("channel-1", "channel", emptyList()), provider_id = "m3u:1", title = "News 24", badges = emptyList())
    private val movie = Card(MediaIdentity("movie-1", "movie", emptyList()), provider_id = "addon:torrentio", title = "Oak Street", badges = emptyList())
    private val sources = listOf(
        SourceCandidate("s1", "addon:torrentio", "Torrentio 4K", detail = "Oak.Street.2026.2160p.WEB-DL.DUAL.DDP5.1.HEVC.HDR10", quality_height = 2160),
        SourceCandidate("s2", "addon:comet", "Comet 1080p", detail = "Oak.Street.2026.1080p.WEB-DL.H.264", quality_height = 1080),
        SourceCandidate("s3", "addon:mediafusion", "MediaFusion 720p", detail = "Oak.Street.2026.720p", quality_height = 720),
    )

    private inner class PickerScene(private val surface: TestSurface, private val streamsLabel: String,
        private val picker: (@Composable (close: () -> Unit) -> Unit)? = null) : AutoCloseable {
        var closed = 0
        private lateinit var window: NavigationEventDispatcher
        private var frame = 0L
        var back: (() -> Unit)? = null
        var picked = 0
        val scene: ImageComposeScene = surface.scene(deterministicImages) {
            surface.Themed {
                window = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
                var open by remember { mutableStateOf(false) }
                PlayerScreen(
                    input = null, paused = true, toggle = {}, observe = {}, close = { closed++ },
                    title = if (surface == Surfaces.phone) liveTitle else null,
                    phone = surface == Surfaces.phone, television = surface.television,
                    desktopShortcuts = surface.desktop,
                    chooseSources = { open = true },
                    sourcesOpen = open, closeSources = { open = false },
                    backChanged = { back = it },
                    tvExtras = TvPlaybackExtras(),
                    sourcePicker = {
                        if (open && picker != null) picker { open = false }
                        else if (open) PickerContent(
                            onCancel = { open = false },
                            onPickPlaying = { picked++; open = false },
                        )
                    },
                )
            }
        }

        fun frames(count: Int = 4) = repeat(count) {
            frame += 1
            scene.render(16_666_667L * frame).close()
        }

        fun until(what: String, condition: () -> Boolean) {
            val deadline = System.nanoTime() + WAIT_TIMEOUT.inWholeNanoseconds
            while (!condition()) {
                check(System.nanoTime() < deadline) { "${surface.name}: timed out waiting for $what; focused=${focusedLabel()}" }
                frames(2)
            }
        }

        private fun nodes(merged: Boolean = true): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(merged) }

        private fun label(node: SemanticsNode): String {
            val text = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
            return text.ifBlank { node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString(" ") }
        }

        fun focusedLabel(): String? = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let(::label)

        fun clickable(value: String): SemanticsNode? = nodes().firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) && label(node) == value
        }

        fun click(value: String) {
            frame = scene.clickWhenReady(what = "${surface.name}: a clickable '$value'", from = frame) { clickable(value) }
            frames()
        }

        fun shows(pane: String) = nodes(merged = false).any { it.config.getOrNull(SemanticsProperties.PaneTitle) == pane }

        fun openPicker() {
            click(streamsLabel)
            until("the picker to take focus") { focusedLabel() == "Cancel" }
        }

        fun pressEscape() {
            scene.pressEscapeInWindow(window) { frames(1) }
            frames(2)
        }

        override fun close() = scene.close()
    }

    @Test fun closingTheInPlayerPickerReturnsFocusToStreamsOnEveryLayout() {
        val surfaces = listOf(
            Surfaces.phone to "Streams",
            Surfaces.desktop1280 to "Streams",
            Surfaces.web to "Streams",
            Surfaces.tv to "Source",
        )
        for ((surface, streamsLabel) in surfaces) {
            PickerScene(surface, streamsLabel).use { picker ->
                picker.frames(20)
                for (method in listOf("back", "escape", "pick playing source", "cancel")) {
                    picker.openPicker()
                    when (method) {
                        "back" -> {
                            val back = assertNotNull(picker.back, "${surface.name}: Back handler was not registered")
                            back()
                            picker.frames()
                        }
                        "escape" -> picker.pressEscape()
                        "pick playing source" -> picker.click("Pick playing source")
                        "cancel" -> picker.click("Cancel")
                    }
                    picker.until("$method to close the picker") { picker.clickable("Cancel") == null }
                    picker.until("$method to return focus to $streamsLabel") { picker.focusedLabel() == streamsLabel }
                    assertEquals(streamsLabel, picker.focusedLabel(), "${surface.name}: $method leaves focus on the control that opened the picker")
                }
                assertEquals(1, picker.picked, "${surface.name}: the playing-source pick was delivered")
            }
        }
    }

    @Test fun escapeClosesSourceDetailsThenThePickerAndLeavesThePlayerOpen() {
        for (surface in listOf(Surfaces.desktop1280, Surfaces.web)) {
            PickerScene(surface, "Streams") { close ->
                val drawer = @Composable { SourcesScreen(movie, sources, false, null, {}, close) }
                if (surface.browser) BrowserSourceDrawer(close, isPage = false, drawer) else drawer()
            }.use { player ->
                player.frames(20)
                player.click("Streams")
                player.until("the picker") { player.shows("Choose a source") }
                player.click(SOURCE_MENU_TARGET_LABEL)
                player.click(SOURCE_DETAILS_LABEL)
                player.until("Source details") { player.shows(SOURCE_DETAILS_LABEL) }
                player.frames(20)
                player.pressEscape()
                player.until("Source details to close") { !player.shows(SOURCE_DETAILS_LABEL) }
                player.frames(30)
                assertTrue(player.shows("Choose a source"), "${surface.name}: one Escape closes only Source details")
                player.pressEscape()
                player.until("the picker to close") { !player.shows("Choose a source") }
                player.frames(30)
                assertEquals(0, player.closed, "${surface.name}: the player takes no part of the two presses")
            }
        }
    }

    @Test fun tvInPlayerSourcePanelIs820Wide() {
        val scene = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                SourcesScreen(movie, sources, false, null, {}, {}, television = true)
            }
        }
        try {
            repeat(30) { scene.render(it * 16_666_667L).close() }
            val panel = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .firstOrNull { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Choose a source" }
            assertNotNull(panel, "the TV source panel is drawn")
            val scale = Surfaces.tv.widthDp / 1920f
            val expected = 820f * scale * Surfaces.tv.density
            assertEquals(expected, panel.boundsInRoot.width, 0.5f, "the TV source panel is 820 wide on the 1920 canvas")
            assertEquals(Surfaces.tv.width.toFloat(), panel.boundsInRoot.right, 0.5f, "the TV source panel stays docked to the right edge")
        } finally { scene.close() }
    }

    @Test fun everyTvPickerTextFitsTheNarrowerPanel() {
        for (textScale in listOf(1f, 1.3f)) {
            val surface = TestSurface("tv-text-$textScale", 960, 540, 2f, FormFactor.Television, tvTextScale = textScale)
            val scene = surface.scene(deterministicImages) {
                surface.Themed {
                    SourcesScreen(movie, sources, false, null, {}, {}, television = true)
                }
            }
            try {
                repeat(30) { scene.render(it * 16_666_667L).close() }
                val all = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                val panel = all.first { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Choose a source" }
                val layouts = all.filter { it.config.contains(SemanticsActions.GetTextLayoutResult) && panel.boundsInRoot.contains(it.boundsInRoot.center) }
                assertTrue(layouts.isNotEmpty(), "text scale $textScale: the panel draws text")
                layouts.forEach { node ->
                    val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                    node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
                    val layout = results.singleOrNull() ?: return@forEach
                    val text = layout.layoutInput.text.text
                    assertTrue((0 until layout.lineCount).all { layout.getLineRight(it) <= layout.size.width + 1f },
                        "text scale $textScale: \"$text\" overflows the 820 panel")
                    assertTrue(layout.size.height >= layout.multiParagraph.height - 1f,
                        "text scale $textScale: \"$text\" is clipped vertically")
                }
            } finally { scene.close() }
        }
    }
}

@Composable
private fun PickerContent(onCancel: () -> Unit, onPickPlaying: () -> Unit) {
    val cancel = remember { FocusRequester() }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
        Column {
            TextButton(onClick = onPickPlaying) { Text("Pick playing source") }
            TextButton(onClick = onCancel, modifier = Modifier.focusRequester(cancel).then(cancel.requestFocusWhenPlaced())) { Text("Cancel") }
        }
    }
}
