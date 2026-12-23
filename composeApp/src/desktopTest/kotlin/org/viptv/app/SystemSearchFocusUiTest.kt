@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Rule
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

    private class Scene(width: Int, height: Int, content: @Composable () -> Unit) : AutoCloseable {
        private var frame = 0L
        val scene = ImageComposeScene(width, height, Density(1f)) {
            ViptvTheme { Surface(Modifier.fillMaxSize(), color = Palette.background) { content() } }
        }
        suspend fun settle(frames: Int = 30) { repeat(frames) { scene.render(frame++ * 16_666_667L).close(); delay(2) } }
        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { searchFocusWalk(it.rootSemanticsNode) }
        fun field(): SemanticsNode = nodes().single { it.config.contains(SemanticsActions.SetText) }
        fun focused(): SemanticsNode? = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
        fun texts(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        override fun close() = scene.close()
    }

    @Test fun aPhoneSystemQueryLeavesTheFieldUnfocusedWithTheCursorAtTheEnd() = ui {
        var term by mutableStateOf("")
        var focusResults by mutableStateOf(false)
        Scene(390, 844) {
            SearchScreen(term, emptyList(), emptyList(), busy = true, error = null, desktop = false, query = {}, open = {},
                editQuery = {}, focusResults = focusResults)
        }.use { screen ->
            screen.settle()
            assertTrue(screen.field().config.getOrNull(SemanticsProperties.Focused) == true, "the empty Search tab still enters the field")

            term = "dune"
            focusResults = true
            screen.settle()
            val field = screen.field()
            assertFalse(field.config.getOrNull(SemanticsProperties.Focused) == true, "a system query does not open the keyboard")
            assertEquals(TextRange(4), field.config.getOrNull(SemanticsProperties.TextSelectionRange))
            assertTrue(field.config[SemanticsActions.RequestFocus].action?.invoke() == true)
            screen.settle()
            val focused = screen.field()
            assertTrue(focused.config.getOrNull(SemanticsProperties.Focused) == true)
            assertEquals(TextRange(4), focused.config.getOrNull(SemanticsProperties.TextSelectionRange),
                "tapping the field continues after the system query")
        }
    }

    @Test fun anEmptyActionSearchStillFillsTheFieldAndRaisesTheKeyboard() = ui {
        var term by mutableStateOf("dune")
        var focusResults by mutableStateOf(true)
        Scene(390, 844) {
            SearchScreen(term, emptyList(), emptyList(), busy = false, error = null, desktop = false, query = {}, open = {},
                editQuery = {}, focusResults = focusResults)
        }.use { screen ->
            screen.settle()
            assertFalse(screen.field().config.getOrNull(SemanticsProperties.Focused) == true)

            term = ""
            focusResults = false
            screen.settle()
            assertTrue(screen.field().config.getOrNull(SemanticsProperties.Focused) == true,
                "an empty ACTION_SEARCH behaves like the Search tab")
        }
    }

    @Test fun aTvSystemQueryWaitsOnTheFieldThenMovesToTheFirstResult() = ui {
        val result = Card(MediaIdentity("tt-dune", "movie", emptyList()), provider_id = "addon:1", title = "Dune", badges = emptyList())
        var results by mutableStateOf(emptyList<Card>())
        var busy by mutableStateOf(true)
        Scene(1920, 1080) {
            SearchScreen("dune", results, emptyList(), busy, null, desktop = true, query = {}, open = {}, television = true,
                editQuery = {}, focusResults = true)
        }.use { screen ->
            screen.settle()
            assertTrue(screen.focused()?.config?.contains(SemanticsActions.SetText) == true, "while loading, focus waits on the field")

            results = listOf(result)
            busy = false
            screen.settle(40)
            val focused = screen.focused()
            assertTrue(focused != null && screen.texts(focused).contains("Dune"), "results take focus when they arrive")
            assertFalse(focused!!.config.contains(SemanticsActions.SetText))
        }
    }


    @Test fun anEmptyActionSearchOnTvMovesFocusToTheFieldFromTheResults() = ui {
        val result = Card(MediaIdentity("tt-dune", "movie", emptyList()), provider_id = "addon:1", title = "Dune", badges = emptyList())
        var term by mutableStateOf("dune")
        var focusResults by mutableStateOf(true)
        var results by mutableStateOf(listOf(result))
        Scene(1920, 1080) {
            SearchScreen(term, results, emptyList(), busy = false, error = null, desktop = true, query = {}, open = {},
                television = true, editQuery = {}, focusResults = focusResults)
        }.use { screen ->
            screen.settle(40)
            assertTrue(screen.focused()?.config?.contains(SemanticsActions.SetText) != true)

            term = ""
            focusResults = false
            results = emptyList()
            screen.settle(40)
            assertTrue(screen.focused()?.config?.contains(SemanticsActions.SetText) == true,
                "an empty ACTION_SEARCH still enters the field on TV")
        }
    }

    @Test fun aTvSystemQueryWithoutResultsKeepsFocusOnTheField() = ui {
        Scene(1920, 1080) {
            SearchScreen("zzzz", emptyList(), emptyList(), busy = false, error = null, desktop = true, query = {}, open = {},
                television = true, editQuery = {}, focusResults = true)
        }.use { screen ->
            screen.settle(40)
            assertTrue(screen.focused()?.config?.contains(SemanticsActions.SetText) == true,
                "nothing found leaves focus on the field without the keyboard")
        }
    }

}

private fun searchFocusWalk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::searchFocusWalk)
