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
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.components.LocalTvTabFocus
import org.viptv.app.components.TvNavigation
import org.viptv.app.components.TvTabFocus
import org.viptv.app.features.browse.TvBrowseScreen
import org.viptv.app.features.calendar.CalendarEntry
import org.viptv.app.features.calendar.TvCalendarScreen
import org.viptv.app.features.library.TvLibraryScreen
import org.viptv.app.features.live.LiveChannel
import org.viptv.app.features.live.LiveProgram
import org.viptv.app.features.live.TvLiveScreen
import org.viptv.app.preview.PreviewTvCalendar
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.app.connection.DiscoveryCatalog
import org.viptv.app.connection.DiscoveryControls
import org.viptv.app.connection.BrowseQuery
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.Choice
import org.viptv.engine.wire.ControlKind
import org.viptv.app.connection.FeatureAvailability
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.QueryControl
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@TestTimeout(180)
class TvTabPageBackTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun card(kind: String, index: Int) = Card(MediaIdentity("$kind-$index", kind, emptyList()), provider_id = "addon:1",
        title = "Title $index", badges = emptyList())
    private val cards = List(70) { card("movie", it) }
    private val channels = List(60) { index ->
        LiveChannel(card("live", index).copy(title = "Channel $index"), number = "${index + 1}", category = "news", groupId = "news",
            id = "ch-$index", programs = listOf(LiveProgram("p$index", "Programme $index", 0, 180)))
    }
    private val genre = QueryControl("genre", "Genre", ControlKind.SINGLECHOICE, false, listOf(Choice("drama", "Drama"), Choice("comedy", "Comedy")))
    private val controls = DiscoveryControls("stremio", listOf("movie"), emptyList(),
        catalogs = listOf(DiscoveryCatalog("top", "Popular", "movie", "c1", controls = listOf(genre), connection_name = "Cinemeta")),
        discovery = FeatureAvailability("Available"), search = FeatureAvailability("Available"),
        filters = FeatureAvailability("Available"), calendar = FeatureAvailability("Unsupported"))
    private val query = BrowseQuery("movie", "top", "c1")
    private val shows = List(30) { index ->
        CalendarEntry("show-$index", "14", "9:00 PM", card("series", index).copy(title = "Show $index"), "S1 E$index")
    }

    class TabPage(val screen: Screen, val tab: String, val first: String, val top: (String) -> Boolean,
        val dig: Page.() -> Unit, val content: @Composable () -> Unit)

    private val pages = listOf(
        TabPage(Screen.Movies, "Movies", "Title 0", { it.isNotBlank() && "Title" !in it }, { repeat(6) { press(Key.DirectionDown) } }) {
            TvBrowseScreen(cards, false, {}, controls = controls, query = query, screen = Screen.Movies) },
        TabPage(Screen.Series, "Series", "Title 0", { it.isNotBlank() && "Title" !in it }, { repeat(6) { press(Key.DirectionDown) } }) {
            TvBrowseScreen(cards, false, {}, controls = controls, query = query, screen = Screen.Series) },
        TabPage(Screen.Anime, "Anime", "Title 0", { it.isNotBlank() && "Title" !in it }, { repeat(6) { press(Key.DirectionDown) } }) {
            TvBrowseScreen(cards, false, {}, controls = controls, query = query, screen = Screen.Anime) },
        TabPage(Screen.Live, "Live", "Channel 0", { "All channels" in it }, { repeat(45) { press(Key.DirectionDown, frames = 2) } }) {
            TvLiveScreen(channels, 30, {}, groupLabels = mapOf("news" to "News", "sport" to "Sport"), groupChanged = {}, searchChanged = {})
        },
        TabPage(Screen.Calendar, "Calendar", "Show 0", { it.isNotBlank() && "Show" !in it }, { repeat(14) { press(Key.DirectionDown) } }) {
            TvCalendarScreen(PreviewTvCalendar.days, shows, {}, {}, controls = true)
        },
        TabPage(Screen.Library, "My List", "Title 0", { it.isNotBlank() && "Title" !in it }, { repeat(6) { press(Key.DirectionDown) } }) {
            TvLibraryScreen(cards, true, {}, {})
        },
    )

    @Test fun backOnEveryTvTabPageClimbsToTheTopControlThenTheNavigation() {
        for (page in pages) Page(page).use { it.walk() }
    }

    private class LiveSource(all: List<LiveChannel>) {
        var rows by mutableStateOf(all)
        var source by mutableStateOf<String?>(null)
        var group by mutableStateOf<String?>(null)
        var favourites by mutableStateOf(false)
        val choose: (String?) -> Unit = { group ->
            this.group = group
            favourites = true
            rows = if (group == "sport") emptyList() else all
            if (group == "sport") source = "m3u:1"
        }
    }

    private fun emptyCategoryPage(live: LiveSource) = TabPage(Screen.Live, "Live", "Channel 0", { "All channels" in it }, {}) {
        TvLiveScreen(live.rows, 30, {}, groupLabels = mapOf("news" to "News", "sport" to "Sport"), groupChanged = live.choose, group = live.group, favoritesFilter = if (live.favourites) ({}) else null,
            searchChanged = {}, sources = mapOf("m3u:1" to "First", "m3u:2" to "Second"), selectedSource = live.source, sourceChanged = {})
    }

    @Test fun choosingAnEmptyCategoryKeepsItsChipFocusedAndSelected() {
        val live = LiveSource(channels)
        Page(emptyCategoryPage(live)).use { page ->
            page.press(Key.DirectionDown)
            page.press(Key.DirectionRight); page.press(Key.DirectionRight)
            assertTrue("Sport" in page.focusedText(), page.focusedText())
            page.press(Key.Enter)
            page.frames(30)
            assertTrue(page.shows("Choose another filter"), "the category is empty")
            assertTrue("Sport" in page.focusedText(), "the chosen chip keeps focus, got '${page.focusedText()}'")
            assertEquals("Sport", page.selectedChip(), "the chosen chip stays selected")
        }
    }

    @Test fun backInAnEmptyCategoryClimbsChipThenTabAndStaysOnThePage() {
        val live = LiveSource(channels)
        Page(emptyCategoryPage(live)).use { page ->
            page.press(Key.DirectionDown)
            page.press(Key.DirectionRight); page.press(Key.DirectionRight)
            page.press(Key.Enter)
            page.frames(30)
            page.press(Key.DirectionDown)
            assertTrue(page.focusedText().isNotBlank() && "Sport" !in page.focusedText(), "Down leaves the chips, got '${page.focusedText()}'")
            page.press(Key.Back); page.frames(30)
            assertTrue("Sport" in page.focusedText(), "Back from the empty state focuses the selected chip, got '${page.focusedText()}'")
            page.press(Key.Back)
            assertTrue("Live" in page.focusedText(), "Back on the chip focuses the Live tab, got '${page.focusedText()}'")
            assertFalse(page.leftPage, "Back inside the page never leaves it")
            page.press(Key.Back)
            assertTrue(page.leftPage, "Back on the tab is the app's own Back")
        }
    }

    @Test fun liveBackFromADeepRowFocusesTheSelectedCategoryChip() {
        Page(pages.single { it.screen == Screen.Live }).use { live ->
            live.press(Key.DirectionDown)
            live.press(Key.DirectionRight)
            live.press(Key.Enter)
            assertTrue("News" in live.focusedText(), live.focusedText())
            live.press(Key.DirectionDown)
            live.page.dig(live)
            live.press(Key.Back)
            live.frames(30)
            assertTrue("News" in live.focusedText(), "Back focuses the selected category chip, got '${live.focusedText()}'")
            assertTrue(live.shows("Channel 0"), "Back scrolls the guide to its first row")
            live.press(Key.DirectionDown)
            live.press(Key.DirectionUp)
            assertTrue("News" in live.focusedText(), "Up from the first row reaches the selected chip, got '${live.focusedText()}'")
        }
    }

    inner class Page(val page: TabPage) : AutoCloseable {
        private var focusManager: FocusManager? = null
        private var frame = 0L
        private var back: (() -> Unit)? = null
        var leftPage = false
        private val tabs = TvTabFocus { back = it }.also { it.chose(page.screen) }
        private val scene = ImageComposeScene(1920, 1080, Density(1f)) {
            ViptvTheme(television = true) {
                focusManager = LocalFocusManager.current
                CompositionLocalProvider(LocalTvTabFocus provides tabs) {
                    Column(Modifier.fillMaxSize().background(Palette.background)) {
                        TvNavigation(page.screen, null) {}
                        Box(Modifier.weight(1f).fillMaxWidth()) { page.content() }
                    }
                }
            }
        }.also { s -> repeat(40) { s.render(frame++ * 16_666_667L).close() } }

        fun frames(count: Int = 12) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        private fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun text(node: SemanticsNode): String = (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).joinToString(" ")
        fun selectedChip(): String? = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Selected) == true }
            ?.let { node -> flatten(node).joinToString(" ") { text(it) }.trim() }
        fun focusedText(): String = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
            ?.let { node -> flatten(node).joinToString(" ") { text(it) }.trim() }.orEmpty()
        fun shows(label: String) = Regex("\\b$label\\b").let { word ->
            nodes().any { node -> word.containsMatchIn(text(node)) && node.boundsInRoot.top >= 0f && node.boundsInRoot.bottom <= 1080f } }

        // Desktop maps no arrow key to a focus move, so an unconsumed D-pad press has to drive the focus manager.
        fun press(key: Key, frames: Int = 12) {
            if (key == Key.Back) { back?.invoke() ?: run { leftPage = true }; frames(frames); return }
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

        fun walk() {
            val name = page.screen.name
            assertTrue(focusedText().contains(page.tab), "$name: entering from the navigation keeps the ${page.tab} tab focused, got '${focusedText()}'")
            press(Key.DirectionDown)
            val top = focusedText()
            assertTrue(page.top(top), "$name: Down from the tab lands on the page's first control, got '$top'")
            page.dig(this)
            assertFalse(shows(page.first), "$name: the walk scrolls the page past its first item")
            press(Key.Back)
            frames(30)
            assertEquals(top, focusedText(), "$name: Back on a scrolled page focuses its top control")
            assertTrue(shows(page.first), "$name: Back scrolls the page to its top")
            press(Key.Back)
            assertTrue(focusedText().contains(page.tab), "$name: Back on the top control focuses the ${page.tab} tab, got '${focusedText()}'")
            assertFalse(leftPage, "$name: Back inside the page never leaves it")
            press(Key.DirectionDown)
            assertEquals(top, focusedText(), "$name: Down from the tab returns to the first control")
        }

        override fun close() = scene.close()
    }
}
