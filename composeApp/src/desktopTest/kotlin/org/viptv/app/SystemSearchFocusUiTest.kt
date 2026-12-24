@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.components.SearchText
import org.viptv.app.features.search.SearchScreen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SystemSearchFocusUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private fun ui(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)

    private class Search(val television: Boolean, term: String = "", systemSearch: Long = 0, results: List<Card> = emptyList()) : AutoCloseable {
        var term by mutableStateOf(term)
        var systemSearch by mutableStateOf(systemSearch)
        var results by mutableStateOf(results)
        var busy by mutableStateOf(false)
        var shown by mutableStateOf(true)
        var late = false
        val edits = ArrayDeque<String>()
        var opens = 0
        var closes = 0
        private var asked = systemSearch
        private var frame = 0L
        private var focusManager: FocusManager? = null
        private val keyboard = object : SoftwareKeyboardController {
            override fun show() { opens++ }
            override fun hide() { closes++ }
        }
        private val scene = ImageComposeScene(if (television) 1920 else 390, if (television) 1080 else 844, Density(1f)) {
            ViptvTheme(television) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                focusManager = LocalFocusManager.current
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) { Page() }
            } }
        }

        @Composable private fun Page() {
            val routes = rememberSaveableStateHolder()
            if (shown) routes.SaveableStateProvider("search") {
                SearchScreen(term, results, emptyList(), busy, null, desktop = false, query = ::edit, open = {}, television = television,
                    editQuery = { change -> edit(change(term)) }, focusResults = systemSearch != 0L && term.isNotEmpty(),
                    recentSearches = listOf("alien"), systemSearch = systemSearch)
            }
        }

        private fun edit(next: String) { if (late) edits += next else answer(next) }
        private fun answer(next: String) { if (next != term) systemSearch = 0; term = next }
        fun answerOldestEdit() = answer(edits.removeFirst())
        fun ask(query: String) { systemSearch = ++asked; term = query; results = emptyList() }

        suspend fun settle(frames: Int = 40) { repeat(frames) { scene.render(frame++ * FRAME_NANOS).close(); delay(2) } }
        private fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { searchFocusWalk(it.rootSemanticsNode) }
        fun field(): SemanticsNode = nodes().single { it.config.contains(SemanticsActions.SetText) }
        val fieldFocused get() = field().config.getOrNull(SemanticsProperties.Focused) == true
        val text get() = field().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
        val cursor get() = field().config.getOrNull(SemanticsProperties.TextSelectionRange)
        val focusedTitle get() = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
            ?.config?.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        fun focusField() = assertTrue(field().config[SemanticsActions.RequestFocus].action!!.invoke())
        fun type(letters: String) = assertTrue(field().config[SemanticsActions.InsertTextAtCursor].action!!.invoke(AnnotatedString(letters)))
        fun replace(text: String) = assertTrue(field().config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text)))
        fun moveCursor(at: Int) = assertTrue(field().config[SemanticsActions.SetSelection].action!!.invoke(at, at, false))
        fun click(title: String) = assertTrue(nodes().single { node -> node.config.contains(SemanticsActions.OnClick) &&
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == title } }.config[SemanticsActions.OnClick].action!!.invoke())
        fun press(key: Key, direction: FocusDirection) {
            if (!scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))) focusManager!!.moveFocus(direction)
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        }
        fun touchBelowTheResults() {
            for (event in listOf(PointerEventType.Press, PointerEventType.Release))
                scene.sendPointerEvent(event, Offset(195f, 800f), type = PointerType.Touch)
        }
        suspend fun toTheShelfAndBack() {
            press(Key.DirectionDown, FocusDirection.Down); settle()
            assertFalse(fieldFocused, "Down leaves the field")
            press(Key.DirectionUp, FocusDirection.Up); settle()
            assertTrue(fieldFocused, "Up returns to the field, was $focusedTitle")
        }
        override fun close() = scene.close()
    }

    private val dune = Card(MediaIdentity("tt-dune", "movie", emptyList()), provider_id = "addon:1", title = "Dune", badges = emptyList())
    private val layouts = listOf(false, true)
    private fun name(television: Boolean) = if (television) "TV" else "phone"

    @Test fun lettersTypedAheadOfALateAnswerStay() = ui {
        for (television in layouts) Search(television).use { search ->
            search.settle()
            search.late = true
            search.focusField(); search.settle(4)
            search.type("d"); search.settle(4)
            search.type("u"); search.type("n"); search.settle(4)
            assertEquals("dun", search.text, name(television))

            search.answerOldestEdit(); search.settle(4)
            assertEquals("dun", search.text, "${name(television)}: the answer to the first letter keeps the next two")
            assertEquals(TextRange(3), search.cursor, name(television))
            search.type("e"); search.settle(4)
            while (search.edits.isNotEmpty()) {
                search.answerOldestEdit(); search.settle(4)
                assertEquals("dune", search.text, name(television))
                assertEquals(TextRange(4), search.cursor, name(television))
            }
            assertEquals("dune", search.term, name(television))
        }
    }

    @Test fun typingInTheMiddleOfAWordKeepsTheCursorThere() = ui {
        for (television in layouts) for (late in listOf(false, true)) Search(television, term = "dne").use { search ->
            val case = "${name(television)}, late answer $late"
            search.settle()
            search.late = late
            search.focusField(); search.settle(4)
            search.moveCursor(1); search.settle(4)
            search.type("u"); search.settle(4)
            if (late) { search.answerOldestEdit(); search.settle(4) }
            assertEquals("dune", search.term, case)
            assertEquals("dune", search.text, case)
            assertEquals(TextRange(2), search.cursor, case)
        }
    }

    @Test fun aSystemQueryPutsTheCursorAtTheEndWhateverWasTyped() = ui {
        for (television in layouts) Search(television, term = "dne").use { search ->
            search.settle()
            search.focusField(); search.settle(4)
            search.moveCursor(1); search.settle(4)
            search.ask("dune"); search.settle()
            assertEquals("dune", search.text, name(television))
            assertEquals(TextRange(4), search.cursor, name(television))

            search.focusField(); search.settle(4)
            search.type("s"); search.settle(4)
            assertEquals("dunes", search.term, "${name(television)}: typing continues after the system query")
            search.moveCursor(0); search.settle(4)
            search.ask("dunes"); search.settle()
            assertEquals(TextRange(5), search.cursor, "${name(television)}: the same words asked again")
        }
    }

    @Test fun aSystemQueryThatOpensSearchHasTheCursorAtTheEnd() = ui {
        for (television in layouts) Search(television, term = "dune", systemSearch = 1).use { search ->
            search.settle()
            assertEquals(TextRange(4), search.cursor, name(television))
        }
    }

    @Test fun textFromElsewhereKeepsSelectionAndCompositionAsBasicTextFieldDoes() {
        val composing = TextFieldValue("dun", TextRange(1), TextRange(0, 3))
        val typed = SearchText(TextFieldValue(""), "").typed(composing)
        assertEquals(composing, typed.following("", 0).field, "nothing new keeps the word being composed")
        assertEquals(composing, typed.following("dun", 0).field, "the answer keeps the word being composed")

        val answered = typed.following("dun", 0)
        assertEquals(composing.copy(text = "dune"), answered.following("dune", 0).field)
        assertEquals(composing.copy(text = ""), answered.following("", 0).field)
        assertEquals("heat", typed.following("heat", 0).field.text, "words the viewer never typed replace theirs")
    }

    @Test fun aPhoneSystemQueryLeavesTheFieldUnfocusedAndTheKeyboardClosed() = ui {
        Search(television = false).use { search ->
            search.settle()
            assertTrue(search.fieldFocused, "the empty Search tab still enters the field")

            search.ask("dune"); search.settle()
            assertFalse(search.fieldFocused, "a system query does not open the keyboard")
            assertTrue(search.closes > 0)

            search.click("Movies"); search.settle()
            assertFalse(search.fieldFocused, "a filter leaves the keyboard closed")
        }
    }

    @Test fun aPhoneFieldTakesFocusOnEveryVisitButNotOnBackFromAResult() = ui {
        Search(television = false, term = "dune", results = listOf(dune)).use { search ->
            search.settle()
            assertTrue(search.fieldFocused, "opening Search enters the field")
            search.touchBelowTheResults(); search.click("Dune"); search.shown = false; search.settle()
            search.shown = true; search.settle()
            assertFalse(search.fieldFocused, "Back from a result leaves the field alone")
            search.shown = false; search.settle()
            search.shown = true; search.settle()
            assertTrue(search.fieldFocused, "the next visit enters the field again")
        }
    }

    @Test fun anEmptySystemRequestOnPhoneEntersTheFieldAndRaisesTheKeyboard() = ui {
        for (fromSystem in listOf(1L, 0L)) Search(television = false, term = "dune", systemSearch = fromSystem).use { search ->
            search.settle()
            assertEquals(fromSystem == 0L, search.fieldFocused)

            search.ask(""); search.settle()
            assertTrue(search.fieldFocused, "an empty ACTION_SEARCH behaves like the Search tab")
            assertEquals(1, search.opens, "a closed keyboard opens again")
        }
    }

    @Test fun aTvSystemQueryWaitsOnTheFieldThenMovesToTheFirstResult() = ui {
        Search(television = true, term = "dune", systemSearch = 1).use { search ->
            search.busy = true
            search.settle()
            assertTrue(search.fieldFocused, "while loading, focus waits on the field")
            assertTrue(search.closes > 0, "and the keyboard stays closed")

            search.results = listOf(dune)
            search.busy = false
            search.settle()
            assertFalse(search.fieldFocused)
            assertTrue("Dune" in search.focusedTitle, "results take focus when they arrive")
        }
    }

    @Test fun aTvSystemQueryWithoutResultsKeepsFocusOnTheField() = ui {
        Search(television = true, term = "zzzz", systemSearch = 1).use { search ->
            search.settle()
            assertTrue(search.fieldFocused, "nothing found leaves focus on the field without the keyboard")
        }
    }

    @Test fun erasingTheLastLetterOnTvKeepsInputAndFocusAndTheKeyboardStaysClosedAfterAShelf() = ui {
        Search(television = true).use { search ->
            search.settle()
            assertTrue(search.fieldFocused)
            search.type("d"); search.settle()
            search.replace(""); search.settle()
            assertEquals("", search.term)
            assertTrue(search.fieldFocused, "erasing stays in the field")
            assertEquals(0, search.closes, "erasing leaves the keyboard open")

            search.toTheShelfAndBack()
            assertEquals(1, search.closes, "coming back up keeps the keyboard closed")
            assertEquals(0, search.opens)
        }
    }

    @Test fun anOrdinaryEntryWithAnEmptyFieldKeepsTheKeyboardClosedAfterAShelf() = ui {
        Search(television = true).use { search ->
            search.settle()
            assertTrue(search.fieldFocused)
            assertEquals(0, search.closes, "entering opens the keyboard")
            search.toTheShelfAndBack()
            assertEquals(1, search.closes, "coming back up keeps the keyboard closed")
        }
    }

    @Test fun anEmptySystemRequestOnTvEntersTheFieldWithTheKeyboard() = ui {
        Search(television = true, term = "dune", systemSearch = 1, results = listOf(dune)).use { search ->
            search.settle()
            assertTrue("Dune" in search.focusedTitle, "was ${search.focusedTitle}")
            val closed = search.closes

            search.ask(""); search.settle()
            assertTrue(search.fieldFocused, "an empty ACTION_SEARCH enters the field")
            assertEquals(closed, search.closes, "and leaves the keyboard it opened")

            search.ask(""); search.settle()
            assertTrue(search.fieldFocused)
            assertEquals(1, search.opens, "asked again in the field, the keyboard opens again")

            search.toTheShelfAndBack()
            assertEquals(closed + 1, search.closes, "coming back up keeps the keyboard closed")
        }
    }

    @Test fun anEmptySystemRequestOnTvIgnoresTheCardAnEarlierSearchLeft() = ui {
        Search(television = true, term = "dune", results = listOf(dune)).use { search ->
            search.settle()
            search.press(Key.Enter, FocusDirection.Enter); search.settle()
            assertTrue("Dune" in search.focusedTitle, "was ${search.focusedTitle}")
            search.shown = false; search.settle()
            val closed = search.closes

            search.ask(""); search.shown = true; search.settle()
            assertTrue(search.fieldFocused)
            assertEquals(closed, search.closes, "the keyboard opens as it does on the Search tab")
        }
    }
}

private fun searchFocusWalk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::searchFocusWalk)
