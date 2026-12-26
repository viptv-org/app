package org.viptv.app

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.DiscoveryCatalog
import org.viptv.app.connection.DiscoveryControls
import org.viptv.app.connection.FeatureAvailability
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.Profile
import org.viptv.app.connection.defaultLibraryQuery
import org.viptv.app.features.calendar.CalendarEntry
import org.viptv.app.features.settings.TvSettingsSection
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.preview.PreviewTvCalendar
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.ContinueWatchingList
import org.viptv.app.state.ContinueWatchingRead
import org.viptv.app.state.Screen
import org.viptv.engine.wire.*
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestTimeout(900)
@RunWith(CaseRunner::class)
class TvBannerPageWalkTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val titles = listOf("Harbour Lights", "The Quiet Orchard", "Paper Lanterns", "North of Winter", "A Borrowed Sky", "Salt and Cedar",
        "The Clockmaker's Road", "Seven Small Rivers", "Under the Copper Moon", "Last Train to Aldermoor")

    private fun card(kind: String, index: Int) = Card(MediaIdentity("$kind-$index", kind, emptyList()), provider_id = "addon:1",
        title = titles[index % titles.size] + if (index < titles.size) "" else " ${index / titles.size + 1}",
        subtitle = "2024 · Drama", description = "Two old friends return to the coast and find the harbour they left is not the one they remember.",
        badges = emptyList())

    private val films = List(40) { card("movie", it) }
    private val account = Scope("server", "account", "1", 1)
    private val genre = QueryControl("genre", "Genre", ControlKind.SINGLECHOICE, false, listOf(Choice("drama", "Drama"), Choice("comedy", "Comedy")))
    private val controls = DiscoveryControls("stremio", listOf("movie", "series", "anime"), emptyList(),
        catalogs = listOf("movie", "series", "anime").map { DiscoveryCatalog("top", "Popular", it, "c1", controls = listOf(genre), connection_name = "Catalogue") },
        discovery = FeatureAvailability("Available"), search = FeatureAvailability("Available"),
        filters = FeatureAvailability("Available"), calendar = FeatureAvailability("Available"))
    private val home = HomeSnapshot(account, 1, hero = films[0], featured = films.take(3),
        rows = listOf("New films", "Because you like the sea", "Short and quiet").mapIndexed { index, title ->
            HomeRow(id = "row-$index", title = title, provider_id = "addon:1", state = RowState.READY, cards = List(8) { card("row$index", it) }) },
        complete = true)
    private val base = ApplicationState(selectedProfile = "1", profiles = listOf(Profile("1", "Ana", null)), home = home, preferences = PreferencesSnapshot())
    private val playlist = IntegrationConnection("m3u:1", "m3u", "1", name = "Playlist", enabled = true, revision = 1, capabilities = emptyList())
    private val channels = List(30) { LiveChannel("ch-$it", "m3u:1", card("live", it).copy(title = "Channel ${it + 1}"), group_id = "news", group_name = "News", number = it + 1L) }
    private val episodes = List(8) { index -> card("series", index).copy(identity = MediaIdentity("episode-$index", "series", emptyList(),
        EpisodeCoordinates("aired", 1, index + 1L)), subtitle = "48m") }

    private fun browse(screen: Screen, type: String) = base.copy(screen = screen, browseQuery = BrowseQuery(type, "top", "c1"), browseCards = films, browseControls = controls)

    private val pages: Map<String, ApplicationState> = mapOf(
        "Home" to base.copy(screen = Screen.Home),
        "Home without a hero" to base.copy(screen = Screen.Home, home = home.copy(hero = null, featured = emptyList())),
        "Movies" to browse(Screen.Movies, "movie"),
        "Series" to browse(Screen.Series, "series"),
        "Anime" to browse(Screen.Anime, "anime"),
        "Search" to base.copy(screen = Screen.Search, searchTerm = "harbour", results = films),
        "Live" to base.copy(screen = Screen.Live, livePage = LivePage(channels, listOf(LiveGroup("news", "News")), listOf(playlist),
            complete = true, availability = Availability.AVAILABLE)),
        "Live without a source" to base.copy(screen = Screen.Live, livePage = LivePage(emptyList(), emptyList(), emptyList(),
            complete = true, availability = Availability.AVAILABLE)),
        "Calendar" to base.copy(screen = Screen.Calendar, calendarDays = PreviewTvCalendar.days,
            calendarEntries = List(20) { CalendarEntry("show-$it", PreviewTvCalendar.days.first().id, "9:00 PM", card("series", it), "S1 E${it + 1}") }),
        "My List" to base.copy(screen = Screen.Library, library = films, libraryPage = LibrarySnapshot(account, 1, defaultLibraryQuery(), films,
            complete = true, controls = listOf(genre), availability = Availability.AVAILABLE)),
        "Continue watching" to base.copy(screen = Screen.ContinueWatching, continueWatchingRead = ContinueWatchingRead(list = ContinueWatchingList("1", films.take(20), null))),
        "History" to base.copy(screen = Screen.History, history = films.take(15).map { HistoryDisplay(HistoryEntry(it, 1), "Today") }),
        "Settings" to base.copy(screen = Screen.Settings, parentSettings = parentFixture()),
        "A film" to base.copy(screen = Screen.Details, detail = DetailSnapshot(item = films[0], episodes = emptyList(), recommendations = films.drop(1).take(8))),
        "A series" to base.copy(screen = Screen.Details, detail = DetailSnapshot(item = card("series", 1), episodes = episodes)),
    )

    private val pageNames = pages.keys
    private val sections = TvSettingsSection.entries.filterNot { it.leavesSettings }.map { it.label }

    private class Walk(private val scene: TvCornerScene, private val page: String) {
        val problems = linkedSetOf<String>()
        private var steps = "start"

        private fun wrong(what: String) { problems += "$page after $steps: $what" }
        private fun name(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }

        private fun cut(item: SemanticsNode): Boolean {
            val whole = scene.rect(item)
            val seen = item.boundsInRoot
            return whole.bottom > HEIGHT + 1f ||
                listOf(whole.left - seen.left, whole.top - seen.top, whole.right - seen.right, whole.bottom - seen.bottom).any { abs(it) > 1f }
        }

        private fun comesToRest() {
            repeat(SETTLES) {
                val before = scene.focused()?.let(scene::rect)
                scene.frames(4)
                val item = scene.focused() ?: return
                if (scene.rect(item) == before && !cut(item)) return
            }
        }

        fun check() {
            val banner = scene.bounds(BANNER) ?: return wrong("no banner")
            val item = scene.focused() ?: return wrong("nothing has focus")
            fun under(area: Rect) = area.width > 0f && area.height > 0f && area.overlaps(banner.deflate(.5f))
            if (scene.focusedIn(0) != null && !inBanner(item) && under(scene.rect(item))) wrong("${scene.focusedName()} lies under the banner")
            scene.pageNodes.filter { name(it) != null && !inBanner(it) && under(it.boundsInRoot) }.forEach { wrong("the text \"${name(it)}\" lies under the banner") }
        }

        fun inBanner(node: SemanticsNode) = generateSequence(node) { it.parent }.any { it.config.getOrNull(SemanticsProperties.TestTag) == BANNER }

        fun goesAndComes() {
            val item = scene.focused()?.takeUnless(::inBanner) ?: return
            val name = scene.focusedName()
            for (up in listOf(false, true)) {
                scene.outage(up)
                comesToRest()
                val moment = if (up) "when the banner comes" else "when the banner goes"
                val now = scene.focused()
                if (now?.id != item.id) wrong("the focus moves from $name to ${scene.focusedName()} $moment")
                else if (cut(now)) wrong("$name is cut $moment, ${now.boundsInRoot} of ${scene.rect(now)}")
            }
            check()
        }

        fun go(key: Key, times: Int = 1) = repeat(times) {
            val name = scene.go(key)
            steps = "${steps.takeLast(120)}, ${NAMES.getValue(key)} to ${name.take(40)}"
            check()
        }

        fun toTheEnd(key: Key, stop: () -> Unit = {}): Int {
            repeat(MOST) { count ->
                val before = scene.focused()?.id
                go(key)
                if (scene.focused()?.id == before) return count
                stop()
            }
            return MOST
        }

        fun reachesRetry() {
            toTheEnd(Key.DirectionUp)
            if (scene.focusedName() != "Retry") wrong("Up never reaches Retry")
            go(Key.DirectionRight)
            if (scene.focusedName() != "Change server") wrong("Right from Retry never reaches Change server")
            go(Key.DirectionUp)
            go(Key.DirectionDown)
            if (scene.focused()?.let(::inBanner) != false) wrong("Down never leaves the banner")
        }

        private companion object {
            const val BANNER = "offline-banner"
            const val HEIGHT = 540f
            const val MOST = 24
            const val SETTLES = 20
            val NAMES = mapOf(Key.DirectionUp to "Up", Key.DirectionDown to "Down", Key.DirectionLeft to "Left", Key.DirectionRight to "Right")
        }
    }

    private fun Walk.everyRow() {
        goesAndComes()
        reachesRetry()
        toTheEnd(Key.DirectionDown) { goesAndComes() }
        go(Key.DirectionRight, times = 2)
        goesAndComes()
        toTheEnd(Key.DirectionUp)
        reachesRetry()
    }

    private fun walks(page: String, textScale: Float, arrive: TvCornerScene.() -> Unit) {
        val problems = TvCornerScene(deterministicImages, textScale, density = 1f).use { scene ->
            scene.arrive()
            scene.outage(true)
            Walk(scene, "$page at text $textScale").apply { check(); everyRow() }.problems
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "${problems.size} problems:\n"))
    }

    private fun walksPage(page: String, textScale: Float) = walks(page, textScale) { open(pages.getValue(page)) }

    private fun walksSettings(section: String, textScale: Float) = walks(section, textScale) {
        open(pages.getValue("Settings"))
        focus(section)
        go(Key.Enter)
        frames(60)
        if (focusedName() == section) go(Key.DirectionRight)
    }

    @Test @Each("pageNames") fun nothingLiesUnderTheBannerOn(page: String) = walksPage(page, 1f)
    @Test @Each("pageNames") fun nothingLiesUnderTheBannerAtTextSize2On(page: String) = walksPage(page, 2f)
    @Test @Each("sections") fun nothingLiesUnderTheBannerInSettings(section: String) = walksSettings(section, 1f)
    @Test @Each("sections") fun nothingLiesUnderTheBannerAtTextSize2InSettings(section: String) = walksSettings(section, 2f)

    @Test fun everyTvPageWithABannerIsWalked() = assertEquals(
        Screen.entries.filter { org.viptv.app.components.backendBannerScreen(it) }.toSet() - setOf(Screen.Discover, Screen.Downloads, Screen.Sources),
        pages.values.map { it.screen }.toSet())

    @Test fun capturesThePagesWithTheBanner() {
        if (System.getenv("VIPTV_TV_CORNER_CAPTURE_DIR") == null) return
        for (textScale in listOf(1f, 2f)) for ((page, down) in listOf("Settings" to 0, "My List" to 1, "Home" to 0, "Movies" to 1, "Search" to 1, "Live" to 1, "A film" to 0))
            TvCornerScene(deterministicImages, textScale).use { scene ->
                val name = "${page.lowercase().replace(' ', '-')}-text-${textScale.toInt()}"
                scene.open(pages.getValue(page))
                repeat(down) { scene.go(Key.DirectionDown) }
                scene.frames(30)
                scene.capture("$name-online")
                scene.outage(true)
                scene.frames(30)
                scene.capture("$name-offline")
                scene.crash(true)
                scene.frames(30)
                scene.capture("$name-offline-crash")
                scene.crash(false)
                scene.outage(false)
                scene.frames(30)
                scene.capture("$name-back-online")
            }
    }
}
