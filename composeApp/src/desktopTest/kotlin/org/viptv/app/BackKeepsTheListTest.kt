package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.ContinueWatchingHost.Companion.card
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.connection.SearchResultRow
import org.viptv.app.features.browse.BrowseScreen
import org.viptv.app.features.browse.BrowserBrowseScreen
import org.viptv.app.features.calendar.CalendarDay
import org.viptv.app.features.calendar.CalendarEntry
import org.viptv.app.features.calendar.CalendarScreen
import org.viptv.app.features.continuewatching.ContinueWatchingPage
import org.viptv.app.features.history.HistoryScreen
import org.viptv.app.features.history.TvHistoryScreen
import org.viptv.app.features.home.TvHomeScreen
import org.viptv.app.features.library.LibraryScreen
import org.viptv.app.features.live.LiveChannel
import org.viptv.app.features.live.LiveProgram
import org.viptv.app.features.live.LiveScreen
import org.viptv.app.features.search.SearchScreen
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.HistoryEntry
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class BackKeepsTheListTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private enum class Layout(val width: Int, val height: Int, val television: Boolean = false, val mouse: Boolean = false, val scale: Float = 1f,
        val depth: Float = 1.4f) {
        Phone(390, 844), SmallPhone(360, 640, depth = 2.4f), Tablet(834, 1112), Desktop(1440, 900, mouse = true), Television(960, 540, television = true, scale = .5f)
    }

    private class Page(val name: String, val covers: Set<String>, vararg val layouts: Layout, val panel: Boolean = false, val content: @Composable () -> Unit)

    private val shows = (1..60).map(::card)
    private val watched = shows.map { HistoryDisplay(HistoryEntry(it, 1L), "Today") }
    private val week = listOf("Mon", "Tue", "Wed", "Thu", "Fri").mapIndexed { at, day ->
        CalendarDay("d$at", day, "${10 + at}", "$day ${10 + at}", "$day ${10 + at} Nov")
    }
    private val month = week.mapIndexed { at, day -> day.copy(label = if (at == 1) "Today" else day.label, dayOfWeek = at + 1) }
    private val releases = week.flatMapIndexed { at, day -> (1..30).map { CalendarEntry("e$at-$it", day.id, "20:00", card(at * 30 + it)) } }
    private val channels = (1..60).map {
        LiveChannel(card(it).copy(title = "Channel %02d".format(it), subtitle = null), id = "live$it", connectionId = "m3u:1",
            programs = listOf(LiveProgram("p$it", "Show %02d".format(it), 0, 180)))
    }
    private val home = HomeSnapshot(Scope("server", "owner", "12", 1), 1, hero = card(0).copy(title = "Featured"),
        rows = found(8).map { HomeRow(id = it.id, title = it.title, provider_id = "fixture", state = RowState.READY, cards = it.cards) }, complete = true)
    private fun found(rows: Int) = (1..rows).map { row -> SearchResultRow("r$row", "Row $row", "addon:4", cards = (1..30).map { card(row * 100 + it) }) }

    private val pages = listOf(
        Page("History", setOf("HistoryScreen.kt"), Layout.Phone, Layout.SmallPhone, Layout.Tablet, Layout.Desktop) {
            HistoryScreen(watched, busy = false, error = null, open = {}, clear = {})
        },
        Page("TV History", setOf("TvHistoryScreen.kt"), Layout.Television, panel = true) {
            TvHistoryScreen(watched, busy = false, error = null, open = {}, clear = {})
        },
        Page("My List", setOf("LibraryScreen.kt"), Layout.Phone, Layout.SmallPhone, Layout.Tablet, Layout.Desktop) {
            LibraryScreen(shows, available = true, television = false, open = {}, history = {}, home = {})
        },
        Page("TV My List", setOf("TvLibraryScreen.kt"), Layout.Television) {
            LibraryScreen(shows, available = true, television = true, open = {}, history = {}, home = {})
        },
        Page("Continue Watching", setOf("LibraryScreen.kt"), Layout.Phone, Layout.SmallPhone, Layout.Tablet, Layout.Desktop) {
            ContinueWatchingSegment(ContinueWatchingPage(shows, loaded = true))
        },
        Page("TV Continue Watching", setOf("TvLibraryScreen.kt"), Layout.Television) {
            ContinueWatchingSegment(ContinueWatchingPage(shows, loaded = true), television = true)
        },
        Page("Discover", setOf("BrowseScreen.kt"), Layout.Phone, Layout.SmallPhone, Layout.Tablet, Layout.Desktop) {
            BrowseScreen(Screen.Discover, null, false, open = {}, loadedCards = shows)
        },
        Page("TV Discover", setOf("TvBrowseScreen.kt"), Layout.Television) {
            BrowseScreen(Screen.Discover, null, true, open = {}, loadedCards = shows)
        },
        Page("Browser Discover", setOf("BrowserBrowseScreen.kt"), Layout.Phone, Layout.SmallPhone, Layout.Tablet, Layout.Desktop) {
            BrowserBrowseScreen(Screen.Discover, shows, null, BrowseQuery("movie", "top", "c1"), false, null, null, {},
                { _, _ -> }, { _, _ -> }, {})
        },
        Page("Calendar", setOf("CalendarScreen.kt"), Layout.Phone, Layout.SmallPhone, Layout.Tablet, Layout.Desktop) {
            CalendarScreen(week, releases, television = false, open = {}, manage = {})
        },
        Page("Month calendar", setOf("CalendarScreen.kt"), Layout.Phone, Layout.SmallPhone, Layout.Tablet, Layout.Desktop) {
            CalendarScreen(month, releases, television = false, open = {}, manage = {}, monthLabel = "November", monthChanged = {})
        },
        Page("Month calendar on its last day", setOf("CalendarScreen.kt"), Layout.Phone, Layout.SmallPhone) {
            CalendarScreen(week.map { it.copy(label = if (it.id == "d4") "Today" else it.label) }, releases.dropLast(27), television = false,
                open = {}, manage = {}, monthLabel = "November", monthChanged = {})
        },
        Page("TV Calendar", setOf("TvCalendarScreen.kt"), Layout.Television, panel = true) {
            CalendarScreen(week, releases, television = true, open = {}, manage = {})
        },
        Page("Live guide", setOf("PhoneLiveScreen.kt"), Layout.Phone, Layout.SmallPhone, panel = true) { LiveScreen(channels, false, 0, 30, {}) },
        Page("Live guide", setOf("LiveGuide.kt"), Layout.Tablet, Layout.Desktop, panel = true) { LiveScreen(channels, false, 0, 30, {}) },
        Page("TV Live", setOf("TvLiveScreen.kt"), Layout.Television, panel = true) { LiveScreen(channels, true, 0, 30, {}) },
        Page("TV Home", emptySet(), Layout.Television, panel = true) {
            TvHomeScreen(home, open = {}, play = {}, retry = {}, navigate = {}, profile = null, busy = false)
        },
        Page("Live channels", setOf("LiveScreen.kt"), Layout.Tablet, Layout.Desktop, panel = true) { LiveScreen(channels, false, null, 30, {}) },
        Page("Search rows", setOf("SearchScreen.kt column", "SearchScreen.kt row"), Layout.Phone, Layout.SmallPhone, Layout.Tablet, Layout.Desktop) {
            SearchScreen("show", emptyList(), emptyList(), busy = false, error = null, desktop = false,
                query = {}, open = {}, editQuery = { it }, searchRows = found(8))
        },
        Page("Search grid", setOf("SearchScreen.kt grid"), Layout.Phone, Layout.SmallPhone) {
            SearchScreen("show", shows, emptyList(), busy = false, error = null, desktop = false,
                query = {}, open = {}, editQuery = { it })
        },
    )

    @Test fun everyPageWithPageRestoreIsCovered() {
        val root = File("src/commonMain/kotlin/org/viptv/app")
        assertTrue(root.isDirectory, "run from the composeApp module")
        val places = Regex("""(?<!fun )\bPageRestore\(""")
        val remembers = Regex("""(?<!fun )\brememberPageRestore\(""")
        val calls = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.associate { file ->
            val text = file.readText()
            file.name to maxOf(places.findAll(text).count(), if (remembers.containsMatchIn(text)) 1 else 0)
        }.filterValues { it > 0 }
        val covered = pages.flatMap { it.covers }.toSet().groupingBy { it.substringBefore(' ') }.eachCount()
        assertEquals(calls.toSortedMap(), covered.toSortedMap(), "add the page to `pages`")
    }

    @Test fun phonePagesComeBackAsTheyWereLeft() = everyPage(Layout.Phone, ::comesBack)
    @Test fun smallPhonePagesComeBackAsTheyWereLeft() = everyPage(Layout.SmallPhone, ::comesBack)
    @Test fun tabletPagesComeBackAsTheyWereLeft() = everyPage(Layout.Tablet, ::comesBack)
    @Test fun desktopPagesComeBackAsTheyWereLeft() = everyPage(Layout.Desktop, ::comesBack)
    @Test fun televisionPagesComeBackAsTheyWereLeft() = everyPage(Layout.Television, ::comesBackToTheRemote)

    @Test fun aDragOnAPhoneChoosesNothing() = everyPage(Layout.Phone, ::dragChoosesNothing)
    @Test fun aDragOnASmallPhoneChoosesNothing() = everyPage(Layout.SmallPhone, ::dragChoosesNothing)
    @Test fun aDragOnATabletChoosesNothing() = everyPage(Layout.Tablet, ::dragChoosesNothing)
    @Test fun aMouseDragChoosesNothing() = everyPage(Layout.Desktop, ::dragChoosesNothing)

    @Test fun arrowKeysStillChooseTheRowTheyReach() = everyPage(Layout.Desktop) { stage ->
        stage.focus(stage.middleRow())
        stage.key(Key.DirectionDown, FocusDirection.Down)
        val reached = stage.focused()
        stage.leaveAndReturn("after an arrow key")
        stage.expect(reached != null && stage.focused() == reached) { "the arrow keys reached $reached, Back focused ${stage.focused()}" }
    }

    private fun comesBack(stage: Stage) {
        stage.tap(stage.middleRow())
        stage.leaveAndReturn("after a tap")
        stage.expect(!stage.typing()) { "Back after a tap put the cursor in a text field" }
        stage.scroll(stage.list().boundsInRoot.height * stage.layout.depth, sideways = 300f)
        val chosen = stage.middleRow()
        stage.tap(chosen)
        stage.leaveAndReturn("after a scroll and a tap")
        stage.expect(!stage.typing()) { "Back after a scroll and a tap put the cursor in a text field" }
        stage.scroll(stage.untilHalfOff(chosen))
        stage.leaveAndReturn("with half of $chosen on screen")
        stage.scroll(-6_000f, sideways = -900f)
        stage.expect(chosen !in stage.rowsOnScreen()) { "$chosen scrolled away" }
        stage.leave()
        val first = stage.comeBack()
        stage.expect(chosen in stage.rowsOnScreen()) { "$chosen isn't on screen, it is ${stage.rowsOnScreen()}" }
        stage.expect(first == stage.picture()) { "the list jumped after its first frame: $first, then ${stage.picture()}" }
    }

    private fun comesBackToTheRemote(stage: Stage) {
        repeat(6) { if (stage.focused() == null) stage.key(Key.DirectionDown, FocusDirection.Down) }
        stage.expect(stage.focused() != null) { "the remote reached no row" }
        stage.awaitPanel(stage.focused())
        stage.expect(stage.panel().isNotEmpty() == stage.page.panel) { "the panel shows ${stage.panel()}" }
        for ((where, move) in listOf<Pair<String, () -> Unit>>(
            "a row down" to { stage.walk(1) },
            "five rows further" to { stage.walk(5) },
            "far down" to { stage.walk(20) },
            "a few rows back up" to { stage.walk(-3) },
            "on the last row" to { stage.walk(60) },
            "just above the last row" to { stage.walk(-2) },
        )) {
            move()
            val reached = stage.focused()
            stage.awaitPanel(reached)
            stage.leaveAndReturn(where)
            stage.expect(reached != null && stage.focused() == reached) { "$where: the remote was on $reached, Back focused ${stage.focused()}" }
        }
    }

    private fun dragChoosesNothing(stage: Stage) {
        val panel = stage.panel()
        check(panel.isNotEmpty() == stage.page.panel) { "${stage.page.name}: the panel shows $panel" }
        val pressed = stage.middleRow()
        stage.drag(pressed, -stage.list().boundsInRoot.height * .3f)
        if (stage.page.panel) stage.expect(stage.panel() == panel) { "the panel changed from $panel to ${stage.panel()}" }
        stage.scroll(2_400f, sideways = 300f)
        if (pressed in stage.rowsOnScreen()) stage.scroll(-4_800f)
        stage.expect(pressed !in stage.rowsOnScreen()) { "$pressed scrolled away" }
        stage.leaveAndReturn("after a drag")
    }

    private fun everyPage(layout: Layout, check: (Stage) -> Unit) {
        val failures = pages.filter { layout in it.layouts }.flatMap { page ->
            Stage(page, layout).use { stage ->
                stage.frames(40)
                check(stage)
                stage.failures.map { "${page.name}: $it" }
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n", "$layout\n"))
    }

    private inner class Stage(val page: Page, val layout: Layout) : AutoCloseable {
        val failures = mutableListOf<String>()
        private var visiting by mutableStateOf(true)
        private var focusManager: FocusManager? = null
        private var frame = 0L
        private val scene = uiScene(layout.width, layout.height, Density(layout.scale)) {
            ViptvTheme(layout.television, pointer = layout.mouse) {
                focusManager = LocalFocusManager.current
                val routes = rememberSaveableStateHolder()
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    if (visiting) routes.SaveableStateProvider("page") { page.content() }
                }
            }
        }

        override fun close() = scene.close()
        fun expect(holds: Boolean, message: () -> String) { if (!holds) failures += message() }

        fun frames(count: Int = 12) = repeat(count) { scene.renderSettlingFrame(frame++ * FRAME_NANOS, it, count) }

        private fun composed() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        private fun nodes() = composed().filter { it.layoutInfo.isPlaced }
        private fun label(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString(" ")
        private fun title(node: SemanticsNode) = Regex("(Show|Channel) \\d+").find(label(node))?.value
        private fun within(node: SemanticsNode): List<SemanticsNode> = node.children.filter { it.layoutInfo.isPlaced }.flatMap { listOf(it) + within(it) }

        private fun scrollers(axis: SemanticsPropertyKey<ScrollAxisRange>) = nodes()
            .filter { (layout.television || it.config.contains(SemanticsActions.ScrollBy)) && (it.config.getOrNull(axis)?.maxValue?.invoke() ?: 0f) > 0f }

        fun list() = scrollers(SemanticsProperties.VerticalScrollAxisRange).maxBy { it.boundsInRoot.width * it.boundsInRoot.height }

        private fun rows() = within(list()).filter { it.config.contains(SemanticsActions.OnClick) && title(it) != null && !it.boundsInRoot.isEmpty }
        private fun whole(node: SemanticsNode) = node.boundsInRoot.let { abs(it.width - node.size.width) < 1f && abs(it.height - node.size.height) < 1f }

        fun rowsOnScreen(): List<String> = rows().mapNotNull(::title).distinct()

        fun picture(): List<String> = panel() + within(list()).filter { title(it) != null && !it.boundsInRoot.isEmpty }
            .map { "${title(it)} @${it.positionInRoot.x.roundToInt()},${it.positionInRoot.y.roundToInt()}" }.distinct().sorted()

        fun panel(): List<String> {
            val listed = within(list()).map { it.id }.toSet()
            return nodes().filter { it.id !in listed && title(it) != null }.map(::label)
        }

        fun awaitPanel(row: String?) {
            if (!page.panel || row == null) return
            val deadline = System.nanoTime() + 10_000_000_000L
            fun named() = panel().any { Regex("\\b$row\\b").containsMatchIn(it) }
            while (!named() && System.nanoTime() < deadline) frames(2)
            expect(named()) { "the remote is on $row, the panel shows ${panel()}" }
            frames(20)
        }

        fun middleRow(): String {
            val bounds = list().boundsInRoot
            val candidates = rows().filter(::whole).ifEmpty(::rows)
            check(candidates.isNotEmpty()) { "${page.name}: no row in $bounds" }
            return requireNotNull(title(candidates.minBy { (it.boundsInRoot.center - bounds.center).getDistance() }))
        }

        private fun row(title: String) = rows().filter { title(it) == title }.maxBy { it.boundsInRoot.width * it.boundsInRoot.height }

        fun focused(): String? = composed().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.firstNotNullOfOrNull(::title)

        fun typing() = composed().any { it.config.contains(SemanticsActions.SetText) && it.config.getOrNull(SemanticsProperties.Focused) == true }

        fun focus(title: String) {
            key(Key.Tab, null)
            row(title).config[SemanticsActions.RequestFocus].action!!.invoke()
            frames()
        }

        fun key(key: Key, direction: FocusDirection?, frames: Int = 30) {
            val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            if (!consumed && direction != null) requireNotNull(focusManager).moveFocus(direction)
            frames(frames)
        }

        fun walk(rows: Int) {
            fun step(down: Boolean) = if (down) key(Key.DirectionDown, FocusDirection.Down, frames = 4) else key(Key.DirectionUp, FocusDirection.Up, frames = 4)
            for (row in 1..abs(rows)) {
                val before = focused()
                step(down = rows > 0)
                if (focused() == null) step(down = rows < 0)
                if (focused() == before) break
            }
            frames(40)
        }

        private fun pointer(type: PointerEventType, at: Offset) = scene.sendPointerEvent(type, at,
            timeMillis = frame * FRAME_NANOS / 1_000_000L,
            type = if (layout.mouse) PointerType.Mouse else PointerType.Touch,
            buttons = PointerButtons(isPrimaryPressed = type != PointerEventType.Release).takeIf { layout.mouse },
            button = PointerButton.Primary.takeIf { layout.mouse && type != PointerEventType.Move })

        fun tap(title: String) {
            val at = row(title).boundsInRoot.center
            pointer(PointerEventType.Press, at); frames(3)
            pointer(PointerEventType.Release, at); frames(40)
        }

        fun drag(title: String, by: Float) {
            val from = row(title).boundsInRoot.center
            pointer(PointerEventType.Press, from); frames(8)
            for (step in 1..20) { pointer(PointerEventType.Move, from + Offset(0f, by * step / 20f)); frames(1) }
            repeat(4) { frames(4); pointer(PointerEventType.Move, from + Offset(0f, by)) }
            pointer(PointerEventType.Release, from + Offset(0f, by)); frames(40)
        }

        fun untilHalfOff(title: String): Float = row(title).boundsInRoot.center.y - list().boundsInRoot.top

        fun scroll(by: Float, sideways: Float = 0f) {
            list().config[SemanticsActions.ScrollBy].action!!.invoke(0f, by); frames(60)
            if (sideways == 0f) return
            scrollers(SemanticsProperties.HorizontalScrollAxisRange).filter { rail -> within(rail).any { title(it) != null } }
                .forEach { it.config[SemanticsActions.ScrollBy].action!!.invoke(sideways, 0f) }
            frames(60)
        }

        fun leave() { visiting = false; frames() }

        fun comeBack(): List<String> {
            visiting = true
            scene.renderFrame(frame++ * FRAME_NANOS)
            val first = picture()
            frames(60)
            return first
        }

        fun leaveAndReturn(how: String) {
            val left = picture()
            val panel = panel()
            check(left.isNotEmpty()) { "${page.name}: $how: no rows on screen" }
            leave()
            val first = comeBack()
            expect(first == left) { "$how: left $left, came back to $first" }
            expect(picture() == first) { "$how: the first frame showed $first, then ${picture()}" }
            expect(panel() == panel) { "$how: the panel went from $panel to ${panel()}" }
        }
    }
}
