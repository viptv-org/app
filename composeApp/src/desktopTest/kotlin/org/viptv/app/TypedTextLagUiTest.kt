@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import java.awt.event.KeyEvent as AwtKeyEvent
import javax.swing.JPanel
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.Test
import org.junit.Rule
import org.viptv.app.components.AppTextField
import org.viptv.app.components.FieldText
import org.viptv.app.components.TvTextField
import org.viptv.app.features.entry.DesktopPasswordPanel
import org.viptv.app.features.live.LiveSearchDraft
import org.viptv.app.features.player.DesktopPlayerKeyHost
import org.viptv.app.features.player.LocalDesktopPlayerKeyHost
import org.viptv.app.features.settings.VodMatchesSettings
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.VodMatchesState
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme

class TypedTextLagUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun ImageComposeScene.nodes(): List<SemanticsNode> =
        semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

    private fun ImageComposeScene.fields(): List<SemanticsNode> =
        nodes().filter { it.config.contains(SemanticsActions.SetText) }

    private fun ImageComposeScene.field(): SemanticsNode = fields().single()

    private fun ImageComposeScene.text(): String =
        field().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun ImageComposeScene.focused(): Boolean =
        field().config.getOrNull(SemanticsProperties.Focused) == true

    private fun ImageComposeScene.focusField() {
        val field = field()
        assertTrue(field.config[SemanticsActions.RequestFocus].action!!.invoke())
        renderUntil { focused() }
    }

    private fun typed(source: JPanel, ch: Char): KeyEvent =
        KeyEvent(Key.A, KeyEventType.KeyDown, codePoint = ch.code, nativeEvent = AwtKeyEvent(source, AwtKeyEvent.KEY_TYPED, 0L, 0, AwtKeyEvent.VK_UNDEFINED, ch))

    private fun ImageComposeScene.type(source: JPanel, text: String, frame: () -> Unit) {
        for (ch in text) {
            sendKeyEvent(typed(source, ch))
            frame()
        }
    }

    private fun ImageComposeScene.press(key: Key, frame: () -> Unit) {
        sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        frame()
    }

    @Test fun theSharedTextFieldKeepsTypedOrderWhileTheStateLags() {
        var accepted by mutableStateOf("")
        val answered = mutableListOf<String>()
        var frame = 0L
        val source = JPanel()
        val scene = uiScene(720, 260) {
            ViptvTheme {
                Surface(color = Palette.background) {
                    AppTextField(accepted, { answered += it }, Modifier.fillMaxWidth().padding(16.dp),
                        label = "HTTPS server address", valueMayLag = true)
                }
            }
        }
        try {
            scene.renderUntil { scene.fields().isNotEmpty() }
            scene.focusField()
            val typed = "beta-viptv.syek.tech"
            scene.type(source, typed) { scene.renderFrame(frame++ * FRAME_NANOS) }
            assertEquals(typed, scene.text(), "the field keeps every typed character while the state has not answered")
            assertEquals(typed, answered.last(), "onValueChange sees the full typed text")
            val echoes = answered.toList()
            for (echo in echoes) {
                accepted = echo
                scene.renderFrame(frame++ * FRAME_NANOS)
            }
            assertEquals(typed, scene.text(), "late answers do not rewrite the field")
        } finally { scene.close() }
    }

    @Test fun aLaggingAnswerKeepsTheCaretAndTheTypedText() {
        var accepted by mutableStateOf("")
        var frame = 0L
        val source = JPanel()
        val scene = uiScene(720, 260) {
            ViptvTheme {
                Surface(color = Palette.background) {
                    AppTextField(accepted, {}, Modifier.fillMaxWidth().padding(16.dp), label = "Name", valueMayLag = true)
                }
            }
        }
        try {
            scene.renderUntil { scene.fields().isNotEmpty() }
            scene.focusField()
            scene.type(source, "abcd") { scene.renderFrame(frame++ * FRAME_NANOS) }
            scene.press(Key.DirectionLeft) { scene.renderFrame(frame++ * FRAME_NANOS) }
            scene.press(Key.DirectionLeft) { scene.renderFrame(frame++ * FRAME_NANOS) }
            scene.type(source, "X") { scene.renderFrame(frame++ * FRAME_NANOS) }
            assertEquals("abXcd", scene.text())
            assertEquals(TextRange(3), scene.field().config.getOrNull(SemanticsProperties.TextSelectionRange))
            accepted = "abXcd"
            scene.renderFrame(frame++ * FRAME_NANOS)
            assertEquals("abXcd", scene.text())
            assertEquals(TextRange(3), scene.field().config.getOrNull(SemanticsProperties.TextSelectionRange))
        } finally { scene.close() }
    }

    @Test fun theTvFieldKeepsTypedOrderWhileItsStateLags() {
        var accepted by mutableStateOf("")
        val answered = mutableListOf<String>()
        val requester = FocusRequester()
        var frame = 0L
        val source = JPanel()
        val scene = uiScene(1280, 300) {
            ViptvTheme(television = true) {
                Surface(color = Palette.background) {
                    TvTextField(accepted, { answered += it }, scale = 1f, label = "Server address",
                        placeholder = "Server address", requester = requester, focusOnEnter = true, valueMayLag = true)
                }
            }
        }
        try {
            scene.renderUntil { scene.fields().isNotEmpty() && scene.focused() }
            val typed = "beta-viptv"
            scene.type(source, typed) { scene.renderFrame(frame++ * FRAME_NANOS) }
            assertEquals(typed, scene.text(), "the TV field keeps typed characters while the state has not answered")
            assertEquals(typed, answered.last())
            val echoes = answered.toList()
            for (echo in echoes) {
                accepted = echo
                scene.renderFrame(frame++ * FRAME_NANOS)
            }
            assertEquals(typed, scene.text())
        } finally { scene.close() }
    }

    @Test fun theVodMatchesSearchKeepsTypedOrderWhileTheControllerLags() {
        var state by mutableStateOf(VodMatchesState())
        val asked = mutableListOf<String>()
        var frame = 0L
        val source = JPanel()
        val scene = uiScene(900, 700) {
            ViptvTheme {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    VodMatchesSettings(state = state, providerChanged = {}, typeChanged = {}, search = { asked += it },
                        loadMore = {}, retry = {}, openForm = {}, closeForm = {}, changeMetadata = {}, save = {})
                }
            }
        }
        try {
            scene.renderUntil { scene.fields().isNotEmpty() }
            scene.focusField()
            val typed = "harbour nights"
            scene.type(source, typed) { scene.renderFrame(frame++ * FRAME_NANOS) }
            assertEquals(typed, scene.text(), "the VOD matches search keeps typed characters while the controller lags")
            assertEquals(typed, asked.last())
            val echoes = asked.toList()
            for (echo in echoes) {
                state = state.copy(query = echo)
                scene.renderFrame(frame++ * FRAME_NANOS)
            }
            assertEquals(typed, scene.text())
        } finally { scene.close() }
    }

    @Test fun theDesktopTitleBarSearchKeepsTypedOrderWhileTheStateLags() {
        var state by mutableStateOf(ApplicationState(screen = Screen.Home))
        val asked = mutableListOf<String>()
        val host = DesktopPlayerKeyHost()
        var frame = 0L
        val source = JPanel()
        val scene = uiScene(1280, 120) {
            ViptvTheme(pointer = true) {
                CompositionLocalProvider(LocalDesktopPlayerKeyHost provides host) {
                    DesktopTitleBar(state, mac = true, navigate = {}, search = { asked += it }, menu = {},
                        minimize = {}, maximize = {}, close = {}, dragModifier = Modifier)
                }
            }
        }
        try {
            scene.renderUntil { scene.fields().isNotEmpty() }
            assertNotNull(host.focusSearch).invoke()
            scene.renderUntil { scene.focused() }
            scene.type(source, "ab") { scene.renderFrame(frame++ * FRAME_NANOS) }
            val stale = asked.removeAt(0)
            state = state.copy(searchTerm = stale)
            scene.renderFrame(frame++ * FRAME_NANOS)
            scene.type(source, "c") { scene.renderFrame(frame++ * FRAME_NANOS) }
            val echoes = asked.toList()
            for (echo in echoes) {
                state = state.copy(searchTerm = echo)
                scene.renderFrame(frame++ * FRAME_NANOS)
            }
            assertEquals("abc", scene.text(), "a late answer does not reorder the title bar search")
            assertEquals("abc", asked.last(), "the search follows what was typed")
        } finally { scene.close() }
    }

    @Test fun theDesktopServerAddressFieldKeepsRapidTypedOrder() {
        var connected: String? = null
        val source = JPanel()
        var frame = 0L
        val scene = uiScene(1280, 800) {
            ViptvTheme {
                Surface(color = Palette.background) {
                    DesktopPasswordPanel("", false, null, {}, { origin, _, _ -> connected = origin })
                }
            }
        }
        try {
            scene.renderUntil { scene.fields().size >= 3 }
            val address = scene.fields().last()
            assertTrue(address.config[SemanticsActions.RequestFocus].action!!.invoke())
            scene.renderUntil { scene.fields().last().config.getOrNull(SemanticsProperties.Focused) == true }
            val typed = "beta-viptv.syek.tech"
            scene.type(source, typed) { scene.renderFrame(frame++ * FRAME_NANOS) }
            assertEquals(typed, scene.fields().last().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty(),
                "the desktop server-address field keeps rapid typed order")
        } finally { scene.close() }
    }

    @Test fun fieldTextKeepsCaretAndCompositionAcrossLateEchoes() {
        val composing = TextFieldValue("dun", TextRange(1), TextRange(0, 3))
        val typed = FieldText(TextFieldValue(""), "").edit(composing)
        assertEquals(composing, typed.following("").field)
        assertEquals(composing, typed.following("dun").field)
        val answered = typed.following("dun")
        assertEquals(composing.copy(text = "dune"), answered.following("dune").field)
        val later = FieldText(TextFieldValue("ab", TextRange(1)), "ab").edit(TextFieldValue("abc", TextRange(2)))
        assertEquals(TextFieldValue("abc", TextRange(2)), later.following("ab").field)
        assertEquals(TextFieldValue("abc", TextRange(2)), later.following("abc").field)
        assertEquals(TextFieldValue("heat", TextRange(2)), later.following("heat").field)
    }

    @Test fun theLiveSearchDraftKeepsTypedTextWhenAnIntermediateAnswerArrives() {
        val draft = LiveSearchDraft("")
        val asked = mutableListOf<String>()
        draft.changed = { asked += it }
        draft.text = "a"
        draft.ask()
        draft.text = "ab"
        draft.ask()
        draft.receive("a")
        assertEquals("ab", draft.text)
        assertEquals("ab", draft.asked)
        draft.receive("ab")
        assertEquals("ab", draft.text)
        draft.text = "abc"
        draft.receive("ab")
        assertEquals("abc", draft.text)
        draft.receive("heat")
        assertEquals("heat", draft.text)
        assertEquals(listOf("a", "ab"), asked)
    }
}
