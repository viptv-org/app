@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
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
import org.viptv.app.features.home.TvHomeScreen
import org.viptv.app.features.search.TvSearchScreen
import org.viptv.app.connection.SearchResultRow
import org.viptv.app.state.RowSeeAll
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope

class TvOneCardRowFocusTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private fun onEdt(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)

    private fun cards(name: String, count: Int) = (1..count).map { index ->
        Card(MediaIdentity("$name-$index", "movie", emptyList()), provider_id = "fixture", title = "$name $index", badges = emptyList())
    }

    private class Ui(content: @Composable () -> Unit) : AutoCloseable {
        private lateinit var focusManager: FocusManager
        private var frame = 0L
        val scene: ImageComposeScene = uiScene(1920, 1080, Density(2f)) {
            ViptvTheme(true) {
                focusManager = LocalFocusManager.current
                Surface(Modifier.fillMaxSize(), color = Palette.background) { content() }
            }
        }
        private fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        private fun label(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).firstOrNull().orEmpty()
        fun focused(): String = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let(::label).orEmpty()
        suspend fun settle() {
            var last: Pair<String, Float?>? = null
            var still = 0
            frame = scene.awaitRender(from = frame, what = "focus at rest") {
                val node = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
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
        override fun close() = scene.close()
    }

    private suspend fun Ui.walk(vararg keys: List<Key>): List<String> =
        keys.map { stops -> stops.map { press(it).removePrefix("Play ").substringBefore(",") }.joinToString() }

    private suspend fun Ui.crossesTheOneCardRow(rightOfTheOnlyCard: String) {
        focus("Lone 1")
        val alone = walk(listOf(Key.DirectionRight))
        focus("Lone 1")
        assertEquals(listOf(
            rightOfTheOnlyCard,
            "Full 1, Full 2, Full 3, Full 4",
            "Lone 1, Full 4, Last 1, Full 4",
        ).joinToString("\n"), (alone + walk(
            listOf(Key.DirectionDown, Key.DirectionRight, Key.DirectionRight, Key.DirectionRight),
            listOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionDown, Key.DirectionUp),
        )).joinToString("\n"))
    }

    private suspend fun Ui.walksToTheEndOfTheFullRow() {
        focus("Lone 1")
        press(Key.DirectionDown)
        focus("Full 4")
        assertEquals(listOf(
            "Full 5, Full 6, Full 7, Full 8, Full 9, Full 10, Full 11, Full 12",
            "Full 12",
        ).joinToString("\n"), walk(
            List(8) { Key.DirectionRight },
            listOf(Key.DirectionRight),
        ).joinToString("\n"))
    }

    private fun home() = HomeSnapshot(Scope("server", "owner", "12", 1), 1, hero = cards("Full", 1).single(), featured = emptyList(), complete = true,
        rows = listOf(Triple("continue", "Continue Watching", cards("Lone", 1)), Triple("new", "New this week", cards("Full", 12)),
            Triple("my-list", "My List", cards("Last", 1))).map { (id, title, cards) ->
            HomeRow(id = id, title = title, provider_id = "fixture", state = RowState.READY, cards = cards)
        })

    @Composable private fun Home(seeAll: Boolean) = TvHomeScreen(home(), open = {}, play = {}, retry = {}, navigate = {}, profile = TvCardFixtures.profile,
        summaryCards = emptyMap(), busy = false, seeAllFor = { row -> if (seeAll) RowSeeAll(Screen.Movies, row.title, "Browse and filter") else null })

    @Test fun homeMovesBetweenAOneCardRowAndAFullRow() = onEdt {
        Ui { Home(seeAll = false) }.use { it.crossesTheOneCardRow(rightOfTheOnlyCard = "Lone 1") }
    }

    @Test fun homeLeavesTheEndOfAFullRowForAOneCardRowAndComesBack() = onEdt {
        Ui { Home(seeAll = false) }.use { ui ->
            ui.walksToTheEndOfTheFullRow()
            assertEquals(listOf("Last 1, Full 12, Lone 1"), ui.walk(listOf(Key.DirectionDown, Key.DirectionUp, Key.DirectionUp)))
        }
    }

    @Test fun aOneCardHomeRowStopsAtItsSeeAllCard() = onEdt {
        Ui { Home(seeAll = true) }.use { ui ->
            ui.focus("Lone 1")
            assertEquals(listOf(
                "See all Continue Watching, See all Continue Watching, Lone 1",
                "Full 1",
            ).joinToString("\n"), ui.walk(
                listOf(Key.DirectionRight, Key.DirectionRight, Key.DirectionLeft),
                listOf(Key.DirectionDown),
            ).joinToString("\n"))
        }
    }

    @Test fun aFullHomeRowStopsAtItsSeeAllCard() = onEdt {
        Ui { Home(seeAll = true) }.use { ui ->
            ui.focus("Lone 1")
            assertEquals(listOf(
                "Full 1",
                ((2..12).map { "Full $it" } + List(2) { "See all New this week" }).joinToString(),
                "Lone 1, See all New this week",
            ).joinToString("\n"), ui.walk(
                listOf(Key.DirectionDown),
                List(13) { Key.DirectionRight },
                listOf(Key.DirectionUp, Key.DirectionDown),
            ).joinToString("\n"))
        }
    }

    private fun search(): Ui {
        val rows = listOf(SearchResultRow("one", "First source", "stremio", cards = cards("Lone", 1)),
            SearchResultRow("two", "Second source", "stremio", cards = cards("Full", 12)),
            SearchResultRow("three", "Third source", "stremio", cards = cards("Last", 1)))
        return Ui {
            TvSearchScreen("invented", emptyList(), emptyList(), false, null, query = {}, open = {}, editQuery = {}, searchRows = rows)
        }
    }

    @Test fun searchMovesBetweenAOneCardRowAndAFullRow() = onEdt {
        search().use { it.crossesTheOneCardRow(rightOfTheOnlyCard = "Results") }
    }

    @Test fun searchStopsAtTheEndOfAFullRow() = onEdt { search().use { it.walksToTheEndOfTheFullRow() } }
}
