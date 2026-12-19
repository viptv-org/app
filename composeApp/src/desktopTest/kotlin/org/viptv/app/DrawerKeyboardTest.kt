package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.viptv.app.theme.Palette
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import kotlinx.serialization.json.JsonObject
import org.viptv.app.components.*
import org.viptv.app.connection.*
import org.viptv.app.features.settings.*
import org.viptv.app.theme.ViptvTheme
import org.junit.Rule
import java.io.File
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DrawerKeyboardTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private var frameTime = 0L

    private class Case(val name: String, val pane: String?, val open: String?, val action: String, val content: @Composable () -> Unit)

    private val options = (1..40).map { SelectOption("lang-$it", "Language $it") }

    private val cases = listOf(
        Case("Add-on sheet", "Add an add-on", "Add an add-on", "Install") {
            AddonSettings(true, emptyList(), emptySet(), false, null, null, {}, { _, _ -> }, {}, back = {})
        },
        Case("Xtream connection sheet", "Add an Xtream connection", "Add an Xtream connection", "Cancel") {
            XtreamConnectionsSettings(emptyList(), null, false, null, null, canManage = true, manageNote = null, compact = true,
                back = {}, request = {}, create = { _, _, _, _, _ -> }, update = { _, _, _ -> }, replacePassword = { _, _ -> },
                sync = {}, setDefault = {}, remove = {})
        },
        Case("Searchable select sheet", "Audio language", null, "Language 40") {
            CompositionLocalProvider(LocalSelectPresentation provides SelectPresentation.Sheet) {
                SearchableSelect("Audio language", options, emptyList(), {}, open = remember { mutableStateOf(true) })
            }
        },
        Case("Preference dialog", null, null, "Use value") {
            PhonePreferenceDialog(PhonePreferenceField.AudioLanguage, ProfilePreferences(), false, {}, {})
        },
        Case("Source integration dialog", null, null, "Save") {
            SourceIntegrationForm(SourceIntegrationSchema("fixture", "Fixture source", "NeedsConfiguration", true,
                listOf(SourceCredentialField("key", "API key", required = true, secret = true)),
                provider_choices = (1..20).map { SourceProviderChoice("provider-$it", "Provider $it") }), false, null, {},
                save = { _: JsonObject -> })
        },
    )

    @Test fun everyDrawerWithATextFieldSitsAboveTheKeyboardAndKeepsTheFocusedFieldVisible() {
        for (case in cases) {
            val keyboard = mutableIntStateOf(0)
            val scene = ImageComposeScene(WIDTH, HEIGHT, Density(1f)) { ViptvTheme {
                Phone(keyboard.intValue) { case.content() }
            } }
            try {
                frames(scene, 45)
                case.open?.let { click(scene, it); frames(scene, 45) }
                val field = nodes(scene).filter { it.config.contains(SemanticsActions.SetText) }.maxByOrNull { it.boundsInWindow.bottom }
                    ?: fail("${case.name}: no text field")
                assertTrue(field.config[SemanticsActions.RequestFocus].action!!.invoke(), case.name)
                keyboard.intValue = KEYBOARD; frames(scene, 45)
                val top = (HEIGHT - KEYBOARD).toFloat()
                val visible = case.pane?.let { pane(scene, it) } ?: Rect(0f, 0f, WIDTH.toFloat(), top)
                assertTrue(visible.bottom <= top + .5f, "${case.name}: drawer bottom ${visible.bottom} under the keyboard at $top")
                val focused = nodes(scene).single { it.config.getOrNull(SemanticsProperties.Focused) == true && it.config.contains(SemanticsActions.SetText) }
                assertInside(case.name + " focused field", focused.boundsInWindow, visible)
                capture(scene, case.name)
                nodes(scene).filter { it.config.contains(SemanticsActions.ScrollBy) && it.boundsInWindow.bottom <= top + .5f }
                    .forEach { it.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 10_000f) }
                frames(scene, 30)
                val action = nodes(scene).lastOrNull { text(it) == case.action && it.boundsInWindow.height > 0f } ?: fail("${case.name}: no ${case.action}")
                assertInside("${case.name} ${case.action}", action.boundsInWindow, visible)
                keyboard.intValue = 0; frames(scene, 45)
                case.pane?.let { assertEquals(HEIGHT.toFloat(), pane(scene, it).bottom, 1f, "${case.name}: drawer returns to the bottom") }
            } finally { scene.close() }
        }
    }

    @Test fun backKeyHidesTheKeyboardBeforeItClosesAnyDrawer() = backHidesTheKeyboardFirst("Back key") { scene, _ -> back(scene) }

    @Test fun systemBackGestureHidesTheKeyboardBeforeItClosesAnyDrawer() = backHidesTheKeyboardFirst("System back") { scene, system ->
        system.press(); frames(scene, 30)
    }

    private fun backHidesTheKeyboardFirst(how: String, press: (ImageComposeScene, SimulatedSystemBack) -> Unit) {
        for (case in cases.filter { it.pane != null }) {
            val system = SimulatedSystemBack()
            val keyboard = mutableIntStateOf(0)
            var hides = 0
            val controller = object : SoftwareKeyboardController {
                override fun show() {}
                override fun hide() { hides++; keyboard.intValue = 0 }
            }
            val scene = ImageComposeScene(WIDTH, HEIGHT, Density(1f)) { ViptvTheme {
                CompositionLocalProvider(LocalSoftwareKeyboardController provides controller, LocalSimulatedSystemBack provides system) {
                    Phone(keyboard.intValue) { case.content() }
                }
            } }
            try {
                frames(scene, 45)
                case.open?.let { click(scene, it); frames(scene, 45) }
                val field = nodes(scene).filter { it.config.contains(SemanticsActions.SetText) }.maxByOrNull { it.boundsInWindow.bottom }
                    ?: fail("${case.name}: no text field")
                assertTrue(field.config[SemanticsActions.RequestFocus].action!!.invoke(), case.name)
                assertTrue(field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("kept")), case.name)
                keyboard.intValue = KEYBOARD; frames(scene, 30)
                press(scene, system)
                assertEquals(1, hides, "${case.name}: $how hides the keyboard")
                assertEquals(0, keyboard.intValue, case.name)
                pane(scene, case.pane!!)
                assertTrue(nodes(scene).any { node -> node.config.getOrNull(SemanticsProperties.EditableText)?.text.let {
                    it == "kept" || node.config.contains(SemanticsProperties.Password) && it?.length == 4 } }, "${case.name}: text kept")
                press(scene, system); frames(scene, 45)
                assertTrue(nodes(scene).none { it.config.getOrNull(SemanticsProperties.PaneTitle) == case.pane }, "${case.name}: second $how closes the drawer")
            } finally { scene.close() }
        }
    }

    @Test fun aDialogOpenedFromADrawerPadsForTheKeyboardOnce() {
        val scene = ImageComposeScene(WIDTH, HEIGHT, Density(1f)) { ViptvTheme {
            Phone(KEYBOARD) {
                PhoneSheet(visible = true, title = "Audio & subtitles", dismiss = {}, touch = true) {
                    androidx.compose.material3.Text("Subtitle language")
                }
                PhonePreferenceDialog(PhonePreferenceField.SubtitleLanguage, ProfilePreferences(), false, {}, {})
            }
        } }
        try {
            frames(scene, 45)
            val top = (HEIGHT - KEYBOARD).toFloat()
            val field = nodes(scene).single { it.config.contains(SemanticsActions.SetText) }
            assertTrue(field.config[SemanticsActions.RequestFocus].action!!.invoke()); frames(scene, 30)
            val cancel = nodes(scene).single { text(it) == "Cancel" && it.config.contains(SemanticsActions.OnClick) }.boundsInWindow
            assertTrue(cancel.bottom <= top, "dialog actions under the keyboard: $cancel")
            assertTrue(cancel.bottom > top - KEYBOARD, "dialog padded for the keyboard twice: $cancel")
            assertTrue(pane(scene, "Audio & subtitles").bottom <= top + .5f)
            capture(scene, "Drawer then dialog")
        } finally { scene.close() }
    }

    @Test fun everyDrawerContainerUsesTheSharedKeyboardRule() {
        val root = File("src/commonMain/kotlin")
        val drawers = root.walk().filter { it.isFile && it.extension == "kt" && it.name != "SheetDrag.kt" }
            .filter { "SheetHandle(" in it.readText() }.toList()
        assertTrue(drawers.size >= 4, "drawer scan found ${drawers.map { it.name }}")
        val missing = drawers.filterNot { "AboveKeyboard" in it.readText() }.map { it.name }
        assertEquals(emptyList(), missing, "drawers that ignore the keyboard; lay them out in AboveKeyboard")
        val popupBack = drawers.filter { "Popup(" in it.readText() }
            .filterNot { "DrawerPopupProperties" in it.readText() && "AboveKeyboard(dismiss = " in it.readText() }.map { it.name }
        assertEquals(emptyList(), popupBack, "popup drawers must use DrawerPopupProperties and AboveKeyboard(dismiss = ...) so Back keys and gestures reach them")
    }

    @Composable
    private fun Phone(keyboard: Int, content: @Composable () -> Unit) {
        Box(Modifier.fillMaxSize().background(Palette.background)) {
            CompositionLocalProvider(LocalKeyboardInsets provides WindowInsets(bottom = keyboard)) { content() }
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(keyboard.dp).background(Color(0xFF3A3A3C)))
        }
    }
    private fun back(scene: ImageComposeScene) {
        scene.sendKeyEvent(KeyEvent(Key.Back, KeyEventType.KeyDown)); frames(scene, 2)
        scene.sendKeyEvent(KeyEvent(Key.Back, KeyEventType.KeyUp)); frames(scene, 30)
    }
    private fun pane(scene: ImageComposeScene, title: String) =
        nodes(scene).singleOrNull { it.config.getOrNull(SemanticsProperties.PaneTitle) == title }?.boundsInWindow ?: fail("no drawer '$title'")
    private fun assertInside(what: String, inner: Rect, outer: Rect) =
        assertTrue(inner.top >= outer.top - .5f && inner.bottom <= outer.bottom + .5f, "$what $inner is outside the visible drawer $outer")
    private fun frames(scene: ImageComposeScene, count: Int) = repeat(count) { frameTime += 16_666_667L; scene.render(frameTime).close() }
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    private fun click(scene: ImageComposeScene, label: String) {
        frameTime = scene.clickWhenReady(what = "a clickable '$label'", from = frameTime / FRAME_NANOS) {
            nodes(scene).firstOrNull { text(it) == label && it.config.contains(SemanticsActions.OnClick) && it.boundsInWindow.height > 0f }
        } * FRAME_NANOS
    }
    private fun capture(scene: ImageComposeScene, name: String) {
        val dir = System.getenv("VIPTV_DRAWER_KEYBOARD_CAPTURE_DIR") ?: return
        File(dir).mkdirs()
        scene.render(frameTime).use { image -> image.encodeToData()!!.use { File(dir, name.replace(' ', '-').lowercase() + ".png").writeBytes(it.bytes) } }
    }

    private companion object { const val WIDTH = 390; const val HEIGHT = 844; const val KEYBOARD = 320 }
}
