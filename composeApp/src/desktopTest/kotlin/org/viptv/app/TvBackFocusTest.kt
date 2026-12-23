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
import org.viptv.app.connection.Profile
import org.viptv.app.connection.SearchResultRow
import org.viptv.app.features.browse.TvBrowseScreen
import org.viptv.app.features.calendar.CalendarEntry
import org.viptv.app.features.calendar.TvCalendarScreen
import org.viptv.app.features.home.CardActions
import org.viptv.app.features.home.LocalCardActions
import org.viptv.app.features.home.TvHomeScreen
import org.viptv.app.features.library.TvLibraryScreen
import org.viptv.app.features.live.LiveChannel
import org.viptv.app.features.live.LiveProgram
import org.viptv.app.features.live.TvLiveScreen
import org.viptv.app.features.search.TvSearchScreen
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.preview.PreviewTvCalendar
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.Choice
import org.viptv.engine.wire.ControlKind
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.QueryControl
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@TestTimeout(600)
class TvBackFocusTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val surface = Surfaces.tv
    private val navigationHeight = 132f * surface.width / 1920f

    private fun card(index: Int, kind: String = "movie") = Card(MediaIdentity("$kind-$index", kind, emptyList()), provider_id = "addon:1",
        title = "Title $index", badges = emptyList())
    private val genre = QueryControl("genre", "Genre", ControlKind.SINGLECHOICE, false, listOf(Choice("drama", "Drama"), Choice("comedy", "Comedy")))
    private val controls = DiscoveryControls("stremio", listOf("movie"), emptyList(),
        catalogs = listOf(DiscoveryCatalog("top", "Popular", "movie", "c1", controls = listOf(genre), connection_name = "Cinemeta")),
        discovery = FeatureAvailability("Available"), search = FeatureAvailability("Available"),
        filters = FeatureAvailability("Available"), calendar = FeatureAvailability("Unsupported"))
    private val actions = CardActions(play = {}, toggleSave = {}, isSaved = { false })

    enum class Open { Select, Info, Hero }

    private val everyDirection = listOf(Key.DirectionLeft to Key.DirectionRight, Key.DirectionRight to Key.DirectionLeft,
        Key.DirectionUp to Key.DirectionDown, Key.DirectionDown to Key.DirectionUp)

    class Tab(val name: String, val nav: Screen?, val tab: String?, val opens: List<Open>, val directions: List<Pair<Key, Key>>,
        val controlRows: Int? = null, val reach: Shell.(Open) -> Unit, val content: @Composable (open: (Card) -> Unit, reloaded: Boolean) -> Unit)

    private fun browse(screen: Screen, label: String) = Tab(label, screen, label, listOf(Open.Select, Open.Info), everyDirection, 1, {
        press(Key.DirectionDown); press(Key.DirectionDown)
        repeat(5) { press(Key.DirectionDown) }
        press(Key.DirectionRight); press(Key.DirectionRight)
    }) { open, reloaded ->
        val cards = List(70) { card(it) }
        CompositionLocalProvider(LocalCardActions provides actions) {
            TvBrowseScreen(if (reloaded) cards.reversed() else cards, false, open, controls = controls,
                query = BrowseQuery(screen.name.lowercase(), "top", "c1"), screen = screen)
        }
    }

    private val shows = List(30) { CalendarEntry("show-$it", "14", "9:00 PM", card(it, "series"), "S1 E$it") }
    private val channels = List(60) { index ->
        LiveChannel(card(index, "live").copy(title = "Channel $index"), number = "${index + 1}", category = "news", groupId = "news",
            id = "ch-$index", programs = listOf(LiveProgram("p$index", "Title $index", 0, 180)))
    }
    private val homeRows = (0 until 6).map { row ->
        HomeRow(id = "row$row", title = "Row $row", provider_id = "fixture", state = RowState.READY, cards = (0 until 12).map { card(row * 100 + it) })
    }

    private val tabs = listOf(
        browse(Screen.Movies, "Movies"),
        browse(Screen.Series, "Series"),
        browse(Screen.Anime, "Anime"),
        Tab("My List", Screen.Library, "My List", listOf(Open.Select, Open.Info), everyDirection, 2, {
            press(Key.DirectionDown); press(Key.DirectionDown); press(Key.DirectionDown)
            repeat(5) { press(Key.DirectionDown) }
            press(Key.DirectionRight); press(Key.DirectionRight)
        }) { open, reloaded ->
            val cards = List(70) { card(it) }
            TvLibraryScreen(if (reloaded) cards.reversed() else cards, true, open, {}, remove = {})
        },
        Tab("Calendar", Screen.Calendar, "Calendar", listOf(Open.Select),
            listOf(Key.DirectionUp to Key.DirectionDown, Key.DirectionDown to Key.DirectionUp), null, {
            press(Key.DirectionDown)
            repeat(12) { press(Key.DirectionDown) }
        }) { open, reloaded ->
            TvCalendarScreen(PreviewTvCalendar.days, if (reloaded) shows.reversed() else shows, open, {}, controls = true)
        },
        Tab("Live", Screen.Live, "Live", listOf(Open.Select),
            listOf(Key.DirectionUp to Key.DirectionDown, Key.DirectionDown to Key.DirectionUp), null, {
            press(Key.DirectionDown); press(Key.DirectionDown)
            repeat(20) { press(Key.DirectionDown, frames = 4) }
        }) { open, reloaded ->
            TvLiveScreen(if (reloaded) channels.reversed() else channels, 30, { open(it.card) }, groupLabels = mapOf("news" to "News"),
                groupChanged = {}, searchChanged = {})
        },
        Tab("Search", Screen.Search, null, listOf(Open.Select), everyDirection, null, {
            focusFirst("Title 0")
            press(Key.DirectionDown)
            repeat(3) { press(Key.DirectionRight) }
        }) { open, reloaded ->
            val rows = (0 until 3).map { row -> SearchResultRow("r$row", "Row $row", "addon:1", cards = (0 until 12).map { card(row * 100 + it) }) }
            TvSearchScreen("title", rows.flatMap { it.cards }, emptyList(), false, null, {}, open, { it("title") },
                searchRows = if (reloaded) rows.map { it.copy(cards = it.cards.reversed()) } else rows)
        },
        Tab("Home", null, null, listOf(Open.Select, Open.Info, Open.Hero), everyDirection, null, { how ->
            if (how == Open.Hero) { focusFirst("More info"); return@Tab }
            focusFirst("Title 0")
            press(Key.DirectionDown); press(Key.DirectionDown)
            repeat(3) { press(Key.DirectionRight) }
        }) { open, reloaded ->
            val hero = card(900)
            val rows = if (reloaded) homeRows.map { it.copy(cards = it.cards.reversed()) } else homeRows
            CompositionLocalProvider(LocalCardActions provides actions) {
                TvHomeScreen(HomeSnapshot(Scope("server", "owner", "12", 1), 1, hero = hero, featured = listOf(hero), rows = rows, complete = true),
                    open = open, play = {}, retry = {}, navigate = {}, profile = Profile("12", "Parent", null), busy = false)
            }
        },
    )

    @Test fun moviesSeriesAndAnimeReturnToTheOpenedCard() = walk("Movies", "Series", "Anime")
    @Test fun myListReturnsToTheOpenedCard() = walk("My List")
    @Test fun calendarReturnsToTheOpenedRelease() = walk("Calendar")
    @Test fun liveReturnsToTheWatchedChannel() = walk("Live")
    @Test fun searchReturnsToTheOpenedResult() = walk("Search")
    @Test fun homeReturnsToTheOpenedCardAndHero() = walk("Home")

    private fun walk(vararg names: String) {
        for (tab in tabs.filter { it.name in names }) for (how in tab.opens) for (reloaded in listOf(false, true)) {
            val case = "${tab.name}/$how${if (reloaded) "/reloaded" else ""}"
            var reload by mutableStateOf(false)
            Shell(tab.nav) { open -> tab.content(open, reload) }.use { shell ->
                tab.reach(shell, how)
                val opened = shell.focusedTitleOrAction()
                assertTrue(opened.isNotBlank(), "$case: the remote is on a title before opening it")
                if (how == Open.Info) shell.openInfo() else shell.openFocused()
                assertNotNull(shell.opened, "$case: the title opens")
                if (reloaded) { reload = true; shell.frames(20) }
                shell.back()
                assertEquals(opened, shell.focusedTitleOrAction(), "$case: Back from details focuses the opened title")
                val directions = if (how == Open.Hero) listOf(Key.DirectionLeft to Key.DirectionRight, Key.DirectionDown to Key.DirectionUp) else tab.directions
                for ((away, home) in directions) {
                    shell.press(away)
                    assertNotEquals(opened, shell.focusedTitleOrAction(), "$case: $away moves from the restored title")
                    shell.press(home)
                }
                val label = tab.tab ?: return@use
                shell.focusNav(label)
                shell.press(Key.DirectionDown)
                assertFalse(shell.inNavigation(), "$case: Down from the $label tab leaves the navigation, got '${shell.focusedText()}'")
                val rows = tab.controlRows
                if (rows == null) repeat(3) { if (shell.focusedTitle() == null) shell.press(Key.DirectionDown) }
                else repeat(rows) { shell.press(Key.DirectionDown) }
                assertNotNull(shell.focusedTitle(), "$case: Down from the tab and top controls reaches the content, got '${shell.focusedText()}'")
            }
        }
    }

    inner class Shell(private val nav: Screen?, private val content: @Composable (open: (Card) -> Unit) -> Unit) : AutoCloseable {
        private var focusManager: FocusManager? = null
        private var frame = 0L
        var visiting by mutableStateOf(true)
        var opened: Card? = null
        private val tabs = TvTabFocus().also { tab -> nav?.let(tab::chose) }
        private val scene = surface.scene(deterministicImages) {
            surface.Themed {
                focusManager = LocalFocusManager.current
                val routes = rememberSaveableStateHolder()
                CompositionLocalProvider(LocalTvTabFocus provides tabs.takeIf { nav != null }) {
                    Column(Modifier.fillMaxSize().background(Palette.background)) {
                        if (visiting) {
                            nav?.let { TvNavigation(it, null) {} }
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                routes.SaveableStateProvider("page") { content { opened = it; visiting = false } }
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
        private fun all(node: SemanticsNode) = flatten(node).joinToString(" ") { text(it) }.trim()
        private fun focused() = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
        fun focusedText(): String = focused()?.let(::all).orEmpty()
        fun focusedTitleOrAction(): String = focused()?.let { node -> text(node).ifBlank { all(node) } }.orEmpty()
        fun inNavigation(): Boolean = focused()?.let { it.boundsInRoot.bottom <= navigationHeight } == true
        fun focusedTitle(): String? = Regex("Title \\d+").find(focusedText())?.value

        private fun awaitFrames(what: String, condition: () -> Boolean) {
            val deadline = System.nanoTime() + WAIT_TIMEOUT.inWholeNanoseconds
            while (!condition()) {
                check(System.nanoTime() < deadline) { "$what never happened; focus is on '${focusedText()}'" }
                frames(2); Thread.sleep(10)
            }
        }

        fun focusFirst(label: String) {
            awaitFrames("$label on screen") { nodes().any { it.config.contains(SemanticsActions.RequestFocus) && label in all(it) } }
            val node = nodes().filter { it.config.contains(SemanticsActions.RequestFocus) && label in all(it) }.minBy { all(it).length }
            node.config[SemanticsActions.RequestFocus].action!!.invoke()
            awaitFrames("focus on $label") { label in focusedText() }
        }

        fun focusNav(label: String) {
            val node = nodes().first { it.config.contains(SemanticsActions.RequestFocus) && all(it) == label }
            node.config[SemanticsActions.RequestFocus].action!!.invoke(); frames()
            assertTrue(label in focusedText(), "$label takes focus, got '${focusedText()}'")
        }

        fun openFocused() {
            val node = requireNotNull(focused()) { "nothing is focused" }
            assertTrue(node.config[SemanticsActions.OnClick].action?.invoke() == true, "the focused title opens")
            frames(20)
            assertFalse(visiting, "opening a title leaves the tab")
        }

        fun openInfo() {
            scene.sendKeyEvent(KeyEvent(Key.DirectionCenter, KeyEventType.KeyDown))
            fun menuInfo() = scene.semanticsOwners.drop(1).flatMap { flatten(it.rootSemanticsNode) }
                .firstOrNull { all(it) == "More info" && it.config.contains(SemanticsActions.OnClick) }
            awaitFrames("the title menu on hold") { menuInfo() != null }
            scene.sendKeyEvent(KeyEvent(Key.DirectionCenter, KeyEventType.KeyUp))
            frames()
            val info = requireNotNull(menuInfo())
            info.config[SemanticsActions.OnClick].action!!.invoke()
            frames(20)
            assertFalse(visiting, "More info leaves the tab")
        }

        fun back() { visiting = true; frames(60) }

        // Desktop maps no arrow key to a focus move, so an unconsumed D-pad press has to drive the focus manager.
        fun press(key: Key, frames: Int = 12) {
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
