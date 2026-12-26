package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.BottomBarHeight
import org.viptv.app.components.BottomNavigation
import org.viptv.app.components.LocalBottomBarFades
import org.viptv.app.components.LocalBottomClearance
import org.viptv.app.components.LocalPhoneBars
import org.viptv.app.components.PhoneBars
import org.viptv.app.components.bottomBarClearance
import org.viptv.app.connection.AccountDevice
import org.viptv.app.connection.AccountDevices
import org.viptv.app.connection.AccountIdentity
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.connection.Profile
import org.viptv.app.features.browse.BrowseScreen
import org.viptv.app.features.calendar.CalendarDay
import org.viptv.app.features.calendar.CalendarEntry
import org.viptv.app.features.calendar.CalendarScreen
import org.viptv.app.features.continuewatching.ContinueWatchingPage
import org.viptv.app.features.details.DetailsScreen
import org.viptv.app.features.downloads.DownloadDetailsSheet
import org.viptv.app.downloads.DownloadState
import org.viptv.app.features.history.HistoryScreen
import org.viptv.app.features.home.HomeScreen
import org.viptv.app.features.library.LibraryScreen
import org.viptv.app.features.live.LiveChannel
import org.viptv.app.features.live.LiveScreen
import org.viptv.app.features.search.SearchScreen
import org.viptv.app.features.settings.AccountDevicesScreen
import org.viptv.app.features.settings.AccountSecurityScreen
import org.viptv.app.features.settings.DeviceCommands
import org.viptv.app.features.settings.AddDeviceScreen
import org.viptv.app.features.settings.ParentControlsSettings
import org.viptv.app.features.settings.PhoneProfilePreferences
import org.viptv.app.features.settings.ProfilePageActions
import org.viptv.app.features.settings.ProfilePageValues
import org.viptv.app.features.settings.ProfileSettingsPage
import org.viptv.app.features.settings.SettingsInformation
import org.viptv.app.features.settings.SettingsLayout
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.EpisodeSeason
import org.viptv.engine.wire.HistoryEntry
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

// Bottom bar at phone size: the shared clearance reserves the bar's box, the system bar and nothing more, so no page leaves a blank band
// under it or scrolls its last content behind it.
@OptIn(ExperimentalComposeUiApi::class)
@RunWith(CaseRunner::class)
class BottomClearanceUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Case(val name: String, val content: @Composable () -> Unit)

    private fun movie(i: Int) = Card(MediaIdentity("clearance-movie-$i", "movie", emptyList()),
        provider_id = "addon:1", title = "Fixture $i", badges = emptyList())

    private fun cases() = buildList<Case> {
        val movies = (1..42).map(::movie)

        add(Case("Home") {
            HomeScreen(HomeSnapshot(Scope("viptv:remote", "account", "1", 1), 1,
                rows = listOf(HomeRow(id = "movies", title = "Movies", provider_id = "addon:1",
                    state = RowState.READY, cards = (1..24).map(::movie))), complete = true),
                false, open = {}, retry = {})
        })
        add(Case("Browse") { BrowseScreen(Screen.Movies, null, false, {}, movies) })
        add(Case("Library") { LibraryScreen(movies, true, false, {}, {}, {}) })
        add(Case("History") {
            HistoryScreen((1..30).map { i -> HistoryDisplay(HistoryEntry(movie(i), i.toLong()), "Today") }, false, null, {}, {})
        })
        add(Case("Search") { SearchScreen("", movies, emptyList(), false, null, false, {}, {}, editQuery = {}) })
        add(Case("Calendar") {
            val day = CalendarDay("today", "Thu", "15", "Today", "Oct 15")
            val entries = (1..30).map { i ->
                val card = Card(MediaIdentity("cal-$i", "series", emptyList()), provider_id = "simkl",
                    title = "Calendar series $i", badges = emptyList())
                CalendarEntry("cal-$i", "today", "4 PM", card, aired = true, season = 1, episode = i.toLong())
            }
            CalendarScreen(listOf(day), entries, false, {}, {})
        })
        add(Case("Live") {
            val channels = (1..30).map { i ->
                LiveChannel(Card(MediaIdentity("live-$i", "live", emptyList()), provider_id = "m3u:1",
                    title = "Channel $i", badges = emptyList()))
            }
            LiveScreen(channels, false, null, null, {})
        })
        add(Case("Continue watching") {
            ContinueWatchingSegment(ContinueWatchingPage(movies, loaded = true), {}, {}, null, {}, {})
        })
        add(Case("Details") {
            val show = Card(MediaIdentity("tt1111111", "series", emptyList()), provider_id = "addon:1",
                title = "Fixture series", badges = emptyList())
            fun episode(season: Long, number: Long) = show.copy(
                identity = MediaIdentity("tt1111111:$season:$number", "series", emptyList(), EpisodeCoordinates("aired", season, number)),
                parent_identity = show.identity, title = "Episode $season-$number")
            DetailsScreen(DetailSnapshot(show, episodes = (1L..28L).map { episode(1, it) },
                next_cursor = "28", seasons = listOf(EpisodeSeason(1, 28, 0))), false, null, {}, {})
        })
        add(Case("Settings") {
            PhoneSettingsFixture(null, 0, false, null, profiles = {}, addons = {}, leave = {}, back = {},
                account = {}, devices = {}, stremioImport = {}, preferences = { _ -> }, parental = {},
                information = { _ -> }, addDevice = {}, householdPin = {}, sourceIntegrations = {},
                deleteAccount = {}, profilePage = {})
        })
        add(Case("Settings › Account") { AccountSecurityScreen(AccountIdentity("1", "viewer", "Viewer", "owner"), false, null, {}, null) })
        add(Case("Settings › Profile") {
            ProfileSettingsPage(ProfilePageValues(profile = Profile("1", "Viewer", null), local = false),
                false, null, 0L, null, ProfilePageActions(), SettingsLayout.Phone)
        })
        add(Case("Settings › Playback") { PhoneProfilePreferences("Playback", null, false, null, {}, { _, _ -> }) })
        add(Case("Settings › Subtitles & audio") { PhoneProfilePreferences("Subtitles & audio", null, false, null, {}, { _, _ -> }) })
        add(Case("Settings › Add-ons") { AddonSettingsFixture(false, emptyList(), emptySet(), false, null, null, {}, { _, _ -> }, {}) })
        add(Case("Settings › Parental controls") {
            ParentControlsSettings(null, emptyMap(), false, null, null, 0L, {}, {}, { _, _ -> }, { _, _, _ -> }, { _ -> })
        })
        add(Case("Settings › Devices") {
            AccountDevicesScreen(AccountDevices(AccountIdentity("1", "viewer", "Viewer", "owner"),
                (1..20).map { AccountDevice("device-$it", "Phone $it", "phone", 1_000_000L + it, it == 1, true) }, true),
                false, null, {}, DeviceCommands(), compact = true)
        })
        add(Case("Settings › Add a device") { AddDeviceScreen(null, true) })
        add(Case("Settings › Help") { SettingsInformation("Help", false, null) })
        add(Case("Settings › About") { SettingsInformation("About", false, null) })
    }

    private val pages = cases().map { it.name }

    @Test @Each("pages") fun everyPageReservesTheBarsBoxAndNoMore(page: String) {
        val case = cases().single { it.name == page }
        val unrestrained = end(case, 0.dp)
        for (systemBar in listOf(0.dp, 24.dp, 48.dp)) {
            val clearance = bottomBarClearance() + systemBar
            val name = "${case.name} over a $systemBar system bar"
            val barTop = HEIGHT - clearance.value.roundToInt()
            val cleared = end(case, clearance)
            assertTrue(cleared.lowest <= barTop,
                "$name: the last content at ${cleared.lowest} sits behind the bar whose box starts at $barTop")
            if (!unrestrained.scrolled) continue
            val shift = (unrestrained.lowest - cleared.lowest).toFloat()
            assertTrue(abs(shift - clearance.value) <= 1f,
                "$name: the clearance moves the last content from ${unrestrained.lowest} to ${cleared.lowest}, not by ${clearance.value}")
        }
    }

    private fun sheets() = listOf(
        Case("Download details") {
            val downloads = FakeDownloads(listOf(FakeDownloads.item(FakeDownloads.episode(1, 1), DownloadState.Completed, done = 2L * FakeDownloads.GIB)))
            DownloadDetailsSheet(downloads.items.value.single(), downloads.actions()) {}
        },
    )

    @Test fun everyPhoneSheetKeepsItsActionsAboveTheSystemBar() {
        val systemBar = 48.dp
        for (case in sheets()) {
            val scene = ImageComposeScene(WIDTH, HEIGHT, Density(1f)) {
                ViptvTheme(false) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    CompositionLocalProvider(LocalPhoneBars provides PhoneBars(0.dp, 0.dp, systemBar)) {
                        case.content()
                    }
                } }
            }
            try {
                frames(scene)
                val actions = nodes(scene).filter { it.config.contains(SemanticsActions.OnClick) && label(it).isNotEmpty() }
                assertTrue(actions.isNotEmpty(), "${case.name}: no actions")
                val systemTop = HEIGHT - systemBar.value
                actions.forEach { action ->
                    assertTrue(action.boundsInRoot.bottom <= systemTop + .5f,
                        "${case.name}: ${label(action)} ends at ${action.boundsInRoot.bottom}, behind the system bar whose box starts at $systemTop")
                }
            } finally { scene.close() }
        }
    }

    @Test fun theBarKeepsItsTouchTargetsInsideTheBoxThePageClears() {
        var barTop = 0f
        val scene = ImageComposeScene(WIDTH, HEIGHT, Density(1f)) {
            ViptvTheme(false) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.align(Alignment.BottomCenter).onGloballyPositioned { barTop = it.boundsInRoot().top }) {
                        BottomNavigation(Screen.Home, {})
                    }
                }
            } }
        }
        try {
            frames(scene)
            assertTrue(barTop > 0f, "the bar was not measured")
            assertEquals(HEIGHT - BottomBarHeight.value, barTop, .5f, "the bar's box starts where the page's clearance ends")
            val targets = nodes(scene).filter { it.config.contains(SemanticsActions.OnClick) }
            assertEquals(5, targets.size, "four tabs and Search")
            targets.forEach { target ->
                assertTrue(target.boundsInRoot.top >= barTop, "${label(target)} starts above the bar's box at $barTop")
                assertTrue(target.size.height >= 44 && target.size.width >= 44,
                    "${label(target)} is ${target.size}, under the 44 touch target")
            }
        } finally { scene.close() }
    }

    private fun label(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
        ?: node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()

    private class End(val lowest: Int, val scrolled: Boolean)

    private fun end(case: Case, clearance: Dp): End {
        val background = Palette.background.toArgb()
        frame = 0
        val scene = ImageComposeScene(WIDTH, HEIGHT, Density(1f)) {
            ViptvTheme(false) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                CompositionLocalProvider(LocalBottomBarFades provides true, LocalBottomClearance provides clearance) {
                    case.content()
                }
            } }
        }
        try {
            frames(scene)
            val scrolled = scrollToEnd(scene)
            frames(scene, 6)
            scene.render((frame++) * 16_666_667L).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    for (y in HEIGHT - 1 downTo 0) {
                        for (x in 0 until WIDTH step 2) {
                            if (distance(pixels.getColor(x, y), background) > 2) return End(y, scrolled)
                        }
                    }
                }
            }
            return End(HEIGHT, scrolled)
        } finally { scene.close() }
    }

    private fun scroller(all: List<SemanticsNode>) = all.filter { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
        .maxWithOrNull(compareBy({ node -> node.config[SemanticsProperties.VerticalScrollAxisRange].let { it.value() < it.maxValue() } }, { it.boundsInRoot.height }))
            ?: fail("no vertical scroller")

    private fun scrollToEnd(scene: ImageComposeScene): Boolean {
        var before = -1f
        repeat(60) {
            var scroll = scroller(nodes(scene))
            var waited = 0
            while (scroll == null && waited < 20) { frames(scene, 1); scroll = scroller(nodes(scene)); waited++ }
            val node = scroll ?: fail("no vertical scroller")
            val value = node.config[SemanticsProperties.VerticalScrollAxisRange].value()
            if (value <= before + 0.5f) return before > 0f
            before = value
            node.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 4000f)
            frames(scene, 6)
        }
        fail("the page never reached its end")
    }

    private fun distance(a: Int, b: Int) = (0..2).maxOf { abs(((a shr (it * 8)) and 0xFF) - ((b shr (it * 8)) and 0xFF)) }

    private var frame = 0L
    private fun frames(scene: ImageComposeScene, count: Int = 20) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

    private companion object {
        const val WIDTH = 393
        const val HEIGHT = 852
    }
}