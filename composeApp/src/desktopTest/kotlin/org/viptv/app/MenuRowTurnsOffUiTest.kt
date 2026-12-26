package org.viptv.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.viptv.app.FakeDownloads.Companion.episode
import org.viptv.app.FakeDownloads.Companion.item
import org.viptv.app.components.PopoverMenu
import org.viptv.app.components.PopoverMenuItem
import org.viptv.app.downloads.DownloadState
import org.viptv.app.features.downloads.CHANGE_SOURCE
import org.viptv.app.features.downloads.DownloadItemMenu
import org.viptv.app.features.downloads.OFFLINE_ACTION_REASON
import org.viptv.app.features.sources.SourceRow
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class MenuRowTurnsOffUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun aPopoverMenuItemTurnsOffAndOnWhileItIsDrawn() {
        var enabled by mutableStateOf(true)
        var clicks = 0
        val scene = scene(390, 200) {
            PopoverMenu(expanded = true, onDismissRequest = {}) {
                PopoverMenuItem("Favourite channel", enabled = enabled, onClick = { clicks++ })
            }
        }
        try {
            frames(scene, 30)
            assertTrue(enabled(scene, "Favourite channel"), "the row starts enabled")
            click(scene, "Favourite channel"); assertEquals(1, clicks)

            enabled = false
            frames(scene, 30)
            assertTrue(hasText(scene, "Favourite channel"), "the row stays drawn after it turns off")
            assertFalse(enabled(scene, "Favourite channel"), "the row is disabled")
            frames(scene, 10)

            enabled = true
            frames(scene, 30)
            assertTrue(enabled(scene, "Favourite channel"), "the row turns back on")
            click(scene, "Favourite channel")
            assertEquals(2, clicks)
        } finally { scene.close() }
    }

    @Test fun aSourceRowKeepsItsHoverReadWhileItsFocusTurnsOnAndOff() {
        val first = FocusRequester()
        val second = FocusRequester()
        val sources = listOf(SourceCandidate("a", "addon:1", "1080p", quality_height = 1080),
            SourceCandidate("b", "addon:1", "720p", quality_height = 720))
        val scene = scene(390, 300, pointer = true) {
            Column(Modifier.width(390.dp)) {
                SourceRow(sources[0], false, {}, requester = first)
                SourceRow(sources[1], false, {}, requester = second)
            }
        }
        try {
            frames(scene, 4)
            first.requestFocus(); frames(scene, 6)
            second.requestFocus(); frames(scene, 6)
            first.requestFocus(); frames(scene, 6)
            assertTrue(hasText(scene, "1080p") && hasText(scene, "720p"), "both rows stay drawn: ${labels(scene)}")
        } finally { scene.close() }
    }

    @Test fun theFailedDownloadMenuRowsTurnOffAndOnWhileTheMenuIsOpen() {
        val fake = FakeDownloads()
        val actions = fake.actions()
        val failed = item(episode(1, 3), DownloadState.Failed, failure = "The download stopped.")
        var offline by mutableStateOf(false)
        val scene = scene(390, 400, pointer = true) {
            DownloadItemMenu(failed, actions, expanded = true, offline = offline) {}
        }
        try {
            frames(scene, 30)
            assertTrue(enabled(scene, "Try again"), "Try again starts enabled")
            assertTrue(enabled(scene, CHANGE_SOURCE), "Change source starts enabled")
            assertFalse(hasText(scene, OFFLINE_ACTION_REASON))

            offline = true
            frames(scene, 30)
            assertFalse(enabled(scene, "Try again"), "Try again turns off while the menu is open")
            assertFalse(enabled(scene, CHANGE_SOURCE), "Change source turns off while the menu is open")
            assertTrue(hasText(scene, OFFLINE_ACTION_REASON), "the disabled rows say why")

            offline = false
            frames(scene, 30)
            assertTrue(enabled(scene, "Try again"), "Try again turns back on")
            assertTrue(enabled(scene, CHANGE_SOURCE), "Change source turns back on")
            assertTrue(fake.calls.isEmpty())
        } finally { scene.close() }
    }

    @Test fun thePausedDownloadMenuResumeRowTurnsOffWhileTheMenuIsOpen() {
        val fake = FakeDownloads()
        val actions = fake.actions()
        val paused = item(FakeDownloads.movie(), DownloadState.Paused)
        var offline by mutableStateOf(false)
        val scene = scene(390, 400, pointer = true) {
            DownloadItemMenu(paused, actions, expanded = true, offline = offline) {}
        }
        try {
            frames(scene, 30)
            assertTrue(enabled(scene, "Resume"), "Resume starts enabled")
            offline = true
            frames(scene, 30)
            assertFalse(enabled(scene, "Resume"), "Resume turns off while the menu is open")
            assertFalse(enabled(scene, CHANGE_SOURCE), "Change source turns off with it")
            offline = false
            frames(scene, 30)
            assertTrue(enabled(scene, "Resume"), "Resume turns back on")
        } finally { scene.close() }
    }

    private fun enabled(scene: ImageComposeScene, label: String): Boolean {
        val node = clickable(scene, label) ?: fail("no clickable '$label' in ${labels(scene)}")
        return !node.config.contains(SemanticsProperties.Disabled)
    }

    private fun clickable(scene: ImageComposeScene, label: String) =
        nodes(scene).firstOrNull { label in text(it) && it.config.contains(SemanticsActions.OnClick) }

    private fun hasText(scene: ImageComposeScene, label: String) = labels(scene).any { label in it }
    private fun labels(scene: ImageComposeScene) = nodes(scene).map(::text).filter { it.isNotEmpty() }

    private fun click(scene: ImageComposeScene, label: String) {
        frame = scene.clickWhenReady(what = "a clickable '$label'", from = frame) { clickable(scene, label) }
        frames(scene, 4)
    }

    private fun scene(width: Int, height: Int, pointer: Boolean = false, content: @Composable () -> Unit): ImageComposeScene {
        frame = 0L
        return uiScene(width, height, Density(1f)) {
            ViptvTheme(pointer = pointer) { Surface(Modifier.fillMaxSize(), color = Palette.background) { content() } }
        }
    }

    private var frame = 0L
    private fun frames(scene: ImageComposeScene, count: Int = 20) = repeat(count) { scene.renderFrame(frame++ * FRAME_NANOS) }
    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
}
