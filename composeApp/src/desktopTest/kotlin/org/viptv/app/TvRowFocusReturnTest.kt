@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.unit.Density
import kotlin.test.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.connection.SearchResultRow
import org.viptv.app.features.details.TvDetailExtras
import org.viptv.app.features.details.TvDetailsScreen
import org.viptv.app.features.search.TvSearchScreen
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.preview.PreviewTvDetails
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity

@TestTimeout(600)
class TvRowFocusReturnTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private fun onEdt(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)

    private fun cards(name: String, count: Int) = (1..count).map { index ->
        Card(MediaIdentity("$name-$index", "movie", emptyList()), provider_id = "fixture", title = "$name $index", badges = emptyList())
    }

    private fun channels(count: Int) = (1..count).map { index ->
        Card(MediaIdentity("channel-$index", "channel", emptyList()), provider_id = "fixture", title = "Channel $index", badges = emptyList())
    }

    private fun rows(vararg groups: Pair<String, List<Card>>) = groups.mapIndexed { index, (label, cards) ->
        SearchResultRow("source$index", label, "fixture", cards = cards)
    }

    private fun invented() = rows("First" to cards("First", 3), "Middle" to cards("Middle", 12), "Last" to cards("Last", 3))

    private class Ui(private val content: @Composable () -> Unit) : AutoCloseable {
        private lateinit var focusManager: FocusManager
        private var frame = 0L
        val scene: ImageComposeScene = uiScene(1920, 1080, Density(2f)) {
            ViptvTheme(true) {
                focusManager = LocalFocusManager.current
                Surface(Modifier.fillMaxSize(), color = Palette.background) { content() }
            }
        }

        private fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        private fun label(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString("|")
        private fun focusedNode() = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
        fun focused(): String = focusedNode()?.let(::label).orEmpty()

        suspend fun settle() {
            var last: Pair<String?, Float?>? = null
            var still = 0
            frame = scene.awaitRender(from = frame, what = "focus at rest") {
                val node = focusedNode()
                val now = focused() to node?.positionInRoot?.y
                still = if (now == last) still + 1 else 0
                last = now
                still >= 16
            }
        }

        suspend fun focus(title: String) {
            fun target() = nodes().firstOrNull { label(it).startsWith(title) && it.config.contains(SemanticsActions.RequestFocus) }
            frame = scene.awaitRender(from = frame, what = title) { target() != null }
            settle()
            assertTrue(target()!!.config[SemanticsActions.RequestFocus].action!!.invoke(), "$title refused focus")
            settle()
        }

        suspend fun click(what: String) {
            frame = scene.clickWhenReady(what = "the $what control", from = frame, find = {
                nodes().firstOrNull { label(it).contains(what) && it.config.contains(SemanticsActions.OnClick) }
            })
            settle()
        }

        suspend fun press(key: Key): String {
            val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            if (!consumed) focusManager.moveFocus(when (key) {
                Key.DirectionUp -> FocusDirection.Up
                Key.DirectionDown -> FocusDirection.Down
                Key.DirectionLeft -> FocusDirection.Left
                else -> FocusDirection.Right
            })
            settle()
            return focused()
        }

        suspend fun focusedOn(title: String) {
            try {
                frame = scene.awaitRender(from = frame, what = "$title focused") { focused().contains(title) }
            } catch (_: AssertionError) {
                throw AssertionError("$title never took focus; focus is on '${focused()}'")
            }
            settle()
        }

        override fun close() = scene.close()
    }

    private fun search(term: () -> String, rows: () -> List<SearchResultRow>, submit: () -> Unit = {}) = Ui {
        TvSearchScreen(term(), emptyList(), emptyList(), false, null, query = {}, open = {}, editQuery = {},
            searchRows = rows(), submit = submit)
    }

    private suspend fun Ui.walkToMiddle(index: Int) {
        focus("First 1")
        press(Key.DirectionDown)
        focusedOn("Middle 1")
        repeat(index - 1) { press(Key.DirectionRight) }
        focusedOn("Middle $index")
    }

    @Test fun aTitleRowReturnsToTheCardTheViewerLeftFromBelow() = onEdt {
        search(term = { "invented" }, rows = ::invented).use { ui ->
            ui.walkToMiddle(12)
            ui.press(Key.DirectionDown)
            ui.press(Key.DirectionUp)
            assertTrue(ui.focused().contains("Middle 12"), "Up from the row below returned to '${ui.focused()}'")
        }
    }

    @Test fun aTitleRowReturnsToTheCardTheViewerLeftFromAbove() = onEdt {
        search(term = { "invented" }, rows = ::invented).use { ui ->
            ui.walkToMiddle(12)
            ui.press(Key.DirectionUp)
            ui.press(Key.DirectionDown)
            assertTrue(ui.focused().contains("Middle 12"), "Down from the row above returned to '${ui.focused()}'")
        }
    }

    @Test fun aRefreshedRowKeepsTheCardTheViewerLeft() = onEdt {
        val results = mutableStateOf(invented())
        search(term = { "invented" }, rows = { results.value }).use { ui ->
            ui.walkToMiddle(12)
            ui.press(Key.DirectionDown)
            results.value = rows("First" to cards("First", 3), "Middle" to cards("Inserted", 1) + cards("Middle", 12),
                "Last" to cards("Last", 3))
            ui.press(Key.DirectionUp)
            assertTrue(ui.focused().contains("Middle 12"), "the surviving card kept focus, got '${ui.focused()}'")
        }
    }

    @Test fun aRefreshedRowWithoutTheCardLandsOnTheNearestOne() = onEdt {
        val results = mutableStateOf(invented())
        search(term = { "invented" }, rows = { results.value }).use { ui ->
            ui.walkToMiddle(12)
            ui.press(Key.DirectionDown)
            results.value = rows("First" to cards("First", 3), "Middle" to cards("Middle", 11), "Last" to cards("Last", 3))
            ui.press(Key.DirectionUp)
            assertTrue(ui.focused().contains("Middle 11"), "the card now at the position kept focus, got '${ui.focused()}'")
        }
    }

    @Test fun aChannelRowReturnsToTheCardTheViewerLeft() = onEdt {
        Ui {
            TvSearchScreen("invented", channels(12), emptyList(), false, null, query = {}, open = {}, editQuery = {})
        }.use { ui ->
            ui.focus("Channel 1")
            repeat(11) { ui.press(Key.DirectionRight) }
            ui.focusedOn("Channel 12")
            ui.press(Key.DirectionUp)
            ui.press(Key.DirectionDown)
            assertTrue(ui.focused().contains("Channel 12"), "the channel row returned to '${ui.focused()}'")
        }
    }

    @Test fun aNewSearchStartsAtTheFirstCard() = onEdt {
        val term = mutableStateOf("alpha")
        val results = mutableStateOf(rows("First" to cards("First", 3), "Middle" to cards("Middle", 12), "Last" to cards("Last", 3)))
        Ui {
            TvSearchScreen(term.value, emptyList(), emptyList(), false, null, query = {}, open = {}, editQuery = {},
                searchRows = results.value)
        }.use { ui ->
            ui.walkToMiddle(12)
            ui.press(Key.DirectionDown)
            term.value = "beta"
            results.value = rows("First" to cards("Beta", 3), "Middle" to cards("Middle", 12), "Last" to cards("Last", 3))
            ui.click("Results")
            ui.focusedOn("Beta 1")
            ui.press(Key.DirectionDown)
            assertTrue(ui.focused().contains("Middle 1"), "the new search entered the row at '${ui.focused()}'")
        }
    }

    @Test fun aRelatedTitleRowReturnsToTheCardTheViewerLeft() = onEdt {
        Ui {
            TvDetailsScreen(PreviewTvDetails.series, busy = false, error = null, sources = {},
                extras = TvDetailExtras(PreviewTvDetails.episodes[1], "Resume S1 E2", "38m left", cards("Related", 12)))
        }.use { ui ->
            ui.focusedOn("Resume S1 E2")
            ui.press(Key.DirectionDown)
            ui.focusedOn("Please Don’t Go")
            ui.press(Key.DirectionDown)
            ui.focusedOn("Related")
            repeat(12) { if (!ui.focused().contains("Related 10")) ui.press(Key.DirectionRight) }
            ui.focusedOn("Related 10")
            ui.press(Key.DirectionUp)
            ui.press(Key.DirectionDown)
            assertTrue(ui.focused().contains("Related 10"), "the related row returned to '${ui.focused()}'")
        }
    }
}
