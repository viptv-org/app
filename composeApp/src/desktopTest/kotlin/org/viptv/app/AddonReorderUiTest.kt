@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.PendingMutationUi
import org.viptv.app.features.settings.*
import org.viptv.app.state.ADDON_ORDER_FAILURE
import org.viptv.app.state.ADDON_ORDER_TARGET
import org.viptv.app.state.PendingMutations
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Capability
import org.viptv.engine.wire.IntegrationConnection
import kotlin.test.*

class AddonReorderUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun addon(name: String, vararg capabilities: Capability) =
        IntegrationConnection("addon:${name.lowercase()}", "stremio", "7", null, name, true, 1, capabilities.toList())
    private val fixtures = listOf(
        addon("Cinemeta", Capability.DISCOVERY, Capability.METADATA),
        addon("Torrentio", Capability.SOURCES),
        addon("OpenSubtitles", Capability.SUBTITLES),
        addon("Anime Kitsu", Capability.DISCOVERY, Capability.SEARCH),
    )

    private class Scene(width: Int, height: Int, density: Float = 1f, television: Boolean = false,
        pending: PendingMutations = PendingMutations(), content: @Composable () -> Unit) : AutoCloseable {
        var frame = 0L
        var focusManager: FocusManager? = null
        val scene = ImageComposeScene(width, height, Density(density)) {
            ViptvTheme(television = television) {
                focusManager = LocalFocusManager.current
                CompositionLocalProvider(LocalPendingMutation provides PendingMutationUi(pending)) {
                    Surface(Modifier.fillMaxSize(), color = Palette.background) { content() }
                }
            }
        }
        fun frames(count: Int = 20) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        suspend fun settle() { frames(8); frame = scene.awaitRender(from = frame, what = "an idle settings scene") { !scene.hasInvalidations() } }
        private fun label(node: SemanticsNode): String =
            (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString(" ").trim()
        fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
        fun node(name: String) = nodes().firstOrNull { label(it) == name }
        fun click(name: String) {
            frame = scene.clickWhenReady(what = "a clickable '$name'", from = frame) { node(name) }
        }
        fun enabled(name: String) = !requireNotNull(node(name)) { "no $name" }.config.contains(SemanticsProperties.Disabled)
        fun focused() = nodes().lastOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let(::label)
        suspend fun press(key: Key) {
            val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            if (!consumed && key == Key.DirectionDown) requireNotNull(focusManager).moveFocus(FocusDirection.Down)
            settle()
        }
        suspend fun hold(key: Key = Key.DirectionCenter) {
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            frame = scene.awaitRender(from = frame, what = "the held add-on's Manage dialog") { nodes().any { label(it).startsWith("Manage ") } }
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            settle()
        }
        fun capture(dir: String, name: String) {
            java.io.File(dir).mkdirs()
            scene.render(frame++ * 16_666_667L).use { image -> image.encodeToData()!!.use { java.io.File(dir, "$name.png").writeBytes(it.bytes) } }
        }
        override fun close() = scene.close()
    }

    @Composable
    private fun PhoneList(start: List<IntegrationConnection>, saves: MutableList<List<String>>, reorderable: Boolean = true) {
        var addons by remember { mutableStateOf(start) }
        AddonSettingsFixture(false, addons, addons.map { it.id }.toSet(), false, null, null, {}, { _, _ -> }, {},
            reorder = if (reorderable) ({ order -> saves += order; addons = order.map { id -> addons.first { it.id == id } } }) else null)
    }

    @Test fun reorderModeMovesRowsAndDisablesTheEnds(): Unit = runBlocking {
        val saves = RecordedList<List<String>>()
        Scene(1280, 900) { PhoneList(fixtures, saves) }.use { scene ->
            scene.settle()
            assertNull(scene.node("Move Torrentio up"), "rows keep their switches until Reorder is on")
            scene.click("Reorder"); scene.settle()
            assertFalse(scene.enabled("Move Cinemeta up"), "the first add-on can't move up")
            assertFalse(scene.enabled("Move Anime Kitsu down"), "the last add-on can't move down")
            scene.click("Move Torrentio up"); scene.settle()
            assertEquals(listOf("addon:torrentio", "addon:cinemeta", "addon:opensubtitles", "addon:anime kitsu"), saves.single())
            assertFalse(scene.enabled("Move Torrentio up"))
            scene.click("Done"); scene.settle()
            assertNull(scene.node("Move Torrentio down"))
        }
    }

    @Test fun aFilteredListSwapsWithTheNextShownAddonAndKeepsHiddenOnesInPlace(): Unit = runBlocking {
        val saves = RecordedList<List<String>>()
        Scene(1280, 900) { PhoneList(fixtures, saves) }.use { scene ->
            scene.settle()
            scene.click("Reorder"); scene.settle()
            scene.click("Catalogs 2")
            scene.settle()
            assertNull(scene.node("Move Torrentio up"), "the filter hides Torrentio")
            scene.click("Move Anime Kitsu up"); scene.settle()
            assertEquals(listOf("addon:anime kitsu", "addon:torrentio", "addon:opensubtitles", "addon:cinemeta"), saves.single())
        }
    }

    @Test fun withoutReorderSupportThereIsNoReorderControl(): Unit = runBlocking {
        Scene(390, 844) { PhoneList(fixtures, mutableListOf(), reorderable = false) }.use { scene ->
            scene.settle()
            assertNull(scene.node("Reorder"))
        }
    }

    @Test fun aFailedSaveShowsItsMessageWithRetry(): Unit = runBlocking {
        val pending = PendingMutations().unanswered(ADDON_ORDER_TARGET, ADDON_ORDER_FAILURE)
        Scene(390, 844, pending = pending) { PhoneList(fixtures, mutableListOf()) }.use { scene ->
            scene.settle()
            assertNotNull(scene.node(ADDON_ORDER_FAILURE))
            assertNotNull(scene.node("Retry"))
        }
    }

    @Composable
    private fun TvList(start: List<IntegrationConnection>, saves: MutableList<List<String>>) {
        var addons by remember { mutableStateOf(start) }
        TvSettingsFixture(false, addons, addons.map { it.id }.toSet(), false, null, null, {}, { _, _ -> }, {}, {}, null,
            initialSection = TvSettingsSection.Addons,
            reorderAddons = { order -> saves += order; addons = order.map { id -> addons.first { it.id == id } } })
    }

    @Test fun tvMovesKeepFocusOnTheMoveAndThenOnTheMovedAddon(): Unit = runBlocking {
        val saves = RecordedList<List<String>>()
        Scene(1920, 1080, television = true) { TvList(fixtures, saves) }.use { scene ->
            scene.settle()
            assertTrue(scene.focused().orEmpty().contains("Cinemeta"), "focused ${scene.focused()}")
            scene.press(Key.DirectionDown)
            scene.press(Key.DirectionDown)
            assertTrue(scene.focused().orEmpty().contains("OpenSubtitles"), "focused ${scene.focused()}")
            scene.hold()
            assertNotNull(scene.node("Manage OpenSubtitles"))
            scene.press(Key.DirectionDown)
            assertEquals("Move up", scene.focused())
            scene.press(Key.Enter)
            assertEquals("Move up", scene.focused(), "focus stays on Move up for the next press")
            scene.press(Key.Enter)
            assertEquals(listOf(
                listOf("addon:cinemeta", "addon:opensubtitles", "addon:torrentio", "addon:anime kitsu"),
                listOf("addon:opensubtitles", "addon:cinemeta", "addon:torrentio", "addon:anime kitsu")), saves)
            assertFalse(scene.enabled("Move up"), "the top add-on can't move up")
            assertEquals("Move down", scene.focused(), "focus leaves the spent Move up for Move down")
            scene.press(Key.Back)
            assertNull(scene.node("Manage OpenSubtitles"))
            assertTrue(scene.focused().orEmpty().contains("OpenSubtitles"), "focus returns to the moved add-on, focused ${scene.focused()}")
        }
    }

    @Test fun rendersForEvidence(): Unit = runBlocking {
        val dir = System.getenv("VIPTV_ADDON_REORDER_CAPTURE_DIR") ?: return@runBlocking
        for ((name, size) in listOf("phone-390" to (390 to 844), "desktop-1280" to (1280 to 900), "desktop-1440" to (1440 to 900))) {
            Scene(size.first, size.second) { PhoneList(fixtures, mutableListOf()) }.use { scene ->
                scene.settle(); scene.capture(dir, "before-$name")
                scene.click("Reorder"); scene.settle(); scene.capture(dir, "after-$name")
            }
        }
        val pending = PendingMutations().unanswered(ADDON_ORDER_TARGET, ADDON_ORDER_FAILURE)
        Scene(390, 844, pending = pending) { PhoneList(fixtures, mutableListOf()) }.use { scene ->
            scene.settle(); scene.click("Reorder"); scene.settle(); scene.capture(dir, "failed-phone-390")
        }
        Scene(1920, 1080, television = true) { TvList(fixtures, mutableListOf()) }.use { scene ->
            scene.settle(); scene.capture(dir, "before-tv-1920")
            scene.press(Key.DirectionDown); scene.hold(); scene.capture(dir, "after-tv-1920-manage")
            scene.press(Key.DirectionDown); scene.press(Key.Enter); scene.capture(dir, "after-tv-1920-moved")
        }
        val small = 1280f / 1920f
        Scene(1280, 720, small, television = true) { TvList(fixtures, mutableListOf()) }.use { scene ->
            scene.settle(); scene.capture(dir, "before-tv-1280")
            scene.press(Key.DirectionDown); scene.hold(); scene.capture(dir, "after-tv-1280-manage")
        }
    }
}
