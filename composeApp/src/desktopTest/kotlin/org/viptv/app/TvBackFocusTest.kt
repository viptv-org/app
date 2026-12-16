package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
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
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.viptv.app.components.LocalTvTabFocus
import org.viptv.app.components.TvNavigation
import org.viptv.app.components.TvTabFocus
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.DiscoveryCatalog
import org.viptv.app.connection.DiscoveryControls
import org.viptv.app.connection.FeatureAvailability
import org.viptv.app.features.browse.TvBrowseScreen
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.Choice
import org.viptv.engine.wire.ControlKind
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.QueryControl
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@TestTimeout(240)
class TvBackFocusTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val surface = Surfaces.tv

    private fun card(index: Int) = Card(MediaIdentity("movie-$index", "movie", emptyList()), provider_id = "addon:1",
        title = "Title $index", badges = emptyList())
    private val genre = QueryControl("genre", "Genre", ControlKind.SINGLECHOICE, false, listOf(Choice("drama", "Drama"), Choice("comedy", "Comedy")))
    private val controls = DiscoveryControls("stremio", listOf("movie"), emptyList(),
        catalogs = listOf(DiscoveryCatalog("top", "Popular", "movie", "c1", controls = listOf(genre), connection_name = "Cinemeta")),
        discovery = FeatureAvailability("Available"), search = FeatureAvailability("Available"),
        filters = FeatureAvailability("Available"), calendar = FeatureAvailability("Unsupported"))

    @Test fun backFromDetailsOnMoviesReturnsToTheOpenedCardAndEveryDirectionMoves() {
        var cards by mutableStateOf(List(70, ::card))
        Shell(Screen.Movies) { open ->
            TvBrowseScreen(cards, false, open, controls = controls, query = BrowseQuery("movie", "top", "c1"), screen = Screen.Movies)
        }.use { shell ->
            shell.press(Key.DirectionDown)
            shell.press(Key.DirectionDown)
            repeat(5) { shell.press(Key.DirectionDown) }
            shell.press(Key.DirectionRight)
            val opened = shell.focusedTitle()
            assertNotNull(opened, "the remote is on a card before opening it")
            shell.openFocused()
            shell.back()
            assertEquals(opened, shell.focusedTitle(), "Back from details focuses the opened card, got '${shell.focusedText()}'")
            shell.press(Key.DirectionLeft)
            assertNotEquals(opened, shell.focusedTitle(), "Left moves from the restored card")
            shell.press(Key.DirectionRight)
            shell.press(Key.DirectionDown)
            assertNotEquals(opened, shell.focusedTitle(), "Down moves from the restored card")
            shell.press(Key.DirectionUp)
            shell.press(Key.DirectionUp)
            assertNotNull(shell.focusedTitle(), "Up moves within the grid")
            shell.focusText("Movies")
            shell.press(Key.DirectionDown)
            assertNull(shell.focusedTitle(), "Down from the tab lands on the chips, got '${shell.focusedText()}'")
            shell.press(Key.DirectionDown)
            assertNotNull(shell.focusedTitle(), "Down from the chips reaches the grid, got '${shell.focusedText()}'")
        }
    }

    inner class Shell(private val screen: Screen, private val content: @Composable (open: (Card) -> Unit) -> Unit) : AutoCloseable {
        private var focusManager: FocusManager? = null
        private var frame = 0L
        private var tabBack: (() -> Unit)? = null
        var visiting by mutableStateOf(true)
        var opened: Card? = null
        private val tabs = TvTabFocus { tabBack = it }.also { it.chose(screen) }
        private val scene = surface.scene(deterministicImages) {
            surface.Themed {
                focusManager = LocalFocusManager.current
                val routes = rememberSaveableStateHolder()
                CompositionLocalProvider(LocalTvTabFocus provides tabs) {
                    Column(Modifier.fillMaxSize().background(Palette.background)) {
                        if (visiting) {
                            TvNavigation(screen, null) {}
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                routes.SaveableStateProvider(screen.name) { content { opened = it; visiting = false } }
                            }
                        }
                    }
                }
            }
        }.also { s -> repeat(40) { s.render(frame++ * 16_666_667L).close() } }

        fun frames(count: Int = 12) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        private fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun text(node: SemanticsNode): String = (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).joinToString(" ")
        private fun focused() = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
        fun focusedText(): String = focused()?.let { node -> flatten(node).joinToString(" ") { text(it) }.trim() }.orEmpty()
        fun focusedTitle(): String? = Regex("Title \\d+").find(focusedText())?.value

        fun openFocused() {
            val node = requireNotNull(focused()) { "nothing is focused" }
            assertTrue(node.config[SemanticsActions.OnClick].action?.invoke() == true, "the focused card opens")
            frames()
            assertFalse(visiting, "opening a card leaves the tab")
            frames(20)
        }

        fun back() { visiting = true; frames(60) }

        fun focusText(label: String) {
            val node = nodes().first { node -> node.config.contains(SemanticsActions.RequestFocus) &&
                flatten(node).joinToString(" ") { text(it) }.trim() == label }
            node.config[SemanticsActions.RequestFocus].action!!.invoke(); frames()
            assertTrue(label in focusedText(), "$label takes focus, got '${focusedText()}'")
        }

        // Desktop maps no arrow key to a focus move, so an unconsumed D-pad press has to drive the focus manager.
        fun press(key: Key, frames: Int = 12) {
            if (key == Key.Back) { tabBack?.invoke(); frames(frames); return }
            val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            frames(frames)
            val direction = when (key) {
                Key.DirectionLeft -> FocusDirection.Left
                Key.DirectionRight -> FocusDirection.Right
                Key.DirectionUp -> FocusDirection.Up
                Key.DirectionDown -> FocusDirection.Down
                else -> null
            }
            if (!consumed && direction != null) { focusManager!!.moveFocus(direction); frames(frames) }
        }

        override fun close() = scene.close()
    }
}
