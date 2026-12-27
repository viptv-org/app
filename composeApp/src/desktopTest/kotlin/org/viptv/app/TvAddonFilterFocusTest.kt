package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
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
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.viptv.app.features.settings.*
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Capability
import org.viptv.engine.wire.IntegrationConnection
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvAddonFilterFocusTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private fun onEdt(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)
    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
    private fun text(node: SemanticsNode): String = listOf(
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty(),
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty(),
    ).filter { it.isNotBlank() }.joinToString(" ")
    private fun focused(scene: ImageComposeScene) = nodes(scene).singleOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
    private fun focusedText(scene: ImageComposeScene) = text(requireNotNull(focused(scene)) { "nothing focused" })
    private var focusManager: FocusManager? = null
    private var frame = 0L
    private suspend fun settle(scene: ImageComposeScene, what: String = "an idle scene", condition: () -> Boolean = { true }) {
        repeat(8) { scene.renderFrame(frame++ * 16_666_667L) }
        frame = scene.awaitRender(from = frame, what = what) { !scene.hasInvalidations() && condition() }
    }
    private suspend fun press(scene: ImageComposeScene, key: Key) {
        val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        if (!consumed) requireNotNull(focusManager).moveFocus(when (key) {
            Key.DirectionUp -> FocusDirection.Up
            Key.DirectionDown -> FocusDirection.Down
            Key.DirectionLeft -> FocusDirection.Left
            else -> FocusDirection.Right
        })
        settle(scene)
    }
    private suspend fun activate(scene: ImageComposeScene) {
        scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyUp))
        settle(scene)
    }
    private fun name(index: Int) = "Add-on %02d".format(index)
    private val addons = (1..25).map {
        IntegrationConnection("addon:$it", "stremio", "7", null, name(it), true, 1,
            if (it % 2 == 0) listOf(Capability.SOURCES) else listOf(Capability.SUBTITLES))
    }
    private fun scene(addons: List<IntegrationConnection> = this.addons) = uiScene(1920, 1080) {
        ViptvTheme(true) {
            focusManager = LocalFocusManager.current
            TvSettingsFixture(false, addons, setOf("addon:1"), false, null, null, {}, { _, _ -> }, {}, {}, null,
                initialSection = TvSettingsSection.Addons)
        }
    }

    @Test fun upFromTheListReachesTheFilterRowAndDownReturnsToTheList() = onEdt {
        val scene = scene()
        try {
            settle(scene)
            assertTrue(focusedText(scene).contains(name(1)), "initial focus is on the first add-on")
            press(scene, Key.DirectionUp)
            assertFalse(focusedText(scene).contains("Add-on"), "Up from the first add-on reaches the filter row, focused ${focusedText(scene)}")
            press(scene, Key.DirectionDown)
            assertTrue(focusedText(scene).contains(name(1)), "Down returns to the first add-on, focused ${focusedText(scene)}")
        } finally { scene.close() }
    }

    @Test fun upFromTheFirstAddonReachesTheChipAboveItsNameHoweverFarTheChipsScrolled() = onEdt {
        val scene = scene(addons.map { it.copy(capabilities = Capability.entries) })
        try {
            settle(scene)
            press(scene, Key.DirectionUp)
            assertEquals("Search", focusedText(scene), "nothing scrolled: the first chip stands above the name")
            val labels = AddonProvides.entries.map { "${it.label} (25)" }
            repeat(labels.size + 1) { press(scene, Key.DirectionRight) }
            assertEquals(labels.last(), focusedText(scene), "Right walks to the last chip")
            press(scene, Key.DirectionDown)
            assertTrue(focusedText(scene).contains(name(1)), "Down enters the list, focused ${focusedText(scene)}")
            val row = requireNotNull(focused(scene)).boundsInRoot
            assertFalse(nodes(scene).any { text(it) == "Search" && it.boundsInRoot.left >= row.left }, "the fixture must scroll the chips")
            val title = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }
                .first { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == name(1) } == true }.boundsInRoot
            press(scene, Key.DirectionUp)
            val chip = requireNotNull(focused(scene))
            assertTrue(chip.boundsInRoot.left < title.right && chip.boundsInRoot.right > row.left,
                "Up reaches the chip above the name, focused ${text(chip)} at ${chip.boundsInRoot}, name at $title")
        } finally { scene.close() }
    }

    @Test fun aProvidesChipFiltersTheListAndDownEntersIt() = onEdt {
        val scene = scene()
        try {
            settle(scene)
            press(scene, Key.DirectionUp)
            repeat(3) { if (!focusedText(scene).contains("Streams")) press(scene, Key.DirectionRight) }
            assertEquals("Streams (12)", focusedText(scene), "the chips carry what each one keeps")
            activate(scene)
            assertTrue(nodes(scene).any { text(it).contains(name(2)) }, "a streams add-on stays")
            assertFalse(nodes(scene).any { text(it).contains(name(1)) }, "a subtitles add-on is filtered out")
            press(scene, Key.DirectionDown)
            assertTrue(focusedText(scene).contains(name(2)), "Down enters the filtered list, focused ${focusedText(scene)}")
        } finally { scene.close() }
    }

    @Test fun theSearchChipOpensTheFieldAndTheTermFiltersTheList() = onEdt {
        val scene = scene()
        try {
            settle(scene)
            press(scene, Key.DirectionUp)
            repeat(3) { if (focusedText(scene) != "Search") press(scene, Key.DirectionLeft) }
            assertEquals("Search", focusedText(scene), "the search chip opens the row")
            activate(scene)
            assertTrue(nodes(scene).any { text(it) == "Search add-ons" }, "the search panel opens")
            val field = nodes(scene).firstOrNull { it.config.contains(SemanticsActions.SetText) }
            assertNotNull(field, "the panel offers an editable field")
            assertTrue(field.config.getOrNull(SemanticsProperties.Focused) == true, "the field takes the D-pad")
            field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("zzz"))
            settle(scene, "the filtered list") { nodes(scene).any { text(it).contains("No add-ons match") } }
            assertTrue(nodes(scene).any { text(it).contains("No add-ons match") }, "the typed term filters the list")
            nodes(scene).first { text(it) == "Done" }.config[SemanticsActions.OnClick].action!!.invoke()
            settle(scene, "focus back on the search chip") { focused(scene)?.let(::text) == "Search" }
            press(scene, Key.DirectionDown)
            assertTrue(focusedText(scene).contains("Add an add-on"), "Down reaches the only row left, focused ${focusedText(scene)}")
            press(scene, Key.DirectionUp)
            assertEquals("Search", focusedText(scene), "Up from the only row left reaches the chip above it")
        } finally { scene.close() }
    }
}
