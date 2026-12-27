package org.viptv.app

import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.connection.Bootstrap
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.connection.LocalConnection
import org.viptv.app.features.continuewatching.REMOVE_CONTINUE_LABEL
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.QuietWork
import org.viptv.app.state.RowSeeAll
import org.viptv.app.state.Screen
import org.viptv.app.state.accept
import org.viptv.app.state.clearHistory
import org.viptv.app.state.continueWatching
import org.viptv.app.state.continueWatchingMore
import org.viptv.app.state.navigate
import org.viptv.app.state.requestQuiet
import org.viptv.app.state.rowSeeAll
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.ContinuationEntry
import org.viptv.engine.wire.ContinuationPage
import org.viptv.engine.wire.ContinuationStatus
import org.viptv.engine.wire.HistoryEntry
import org.viptv.engine.wire.LibraryMembershipSnapshot
import org.viptv.engine.wire.LibraryQuery
import org.viptv.engine.wire.LibrarySnapshot
import org.viptv.engine.wire.PlaybackRecord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

@TestTimeout(300)
@RunWith(CaseRunner::class)
internal class ListsWithoutAccountTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private val layouts = settingsLayouts
    private val touchAndRemote = listOf(Surfaces.phone, Surfaces.tv)

    private enum class Place(val type: String, val enter: RetryApp.() -> Unit) {
        Home("movie", { controller.navigate(Screen.Home) }),
        MyList("anime", { controller.navigate(Screen.Library) }),
        ContinueInMyList("movie", { tap("Continue Watching") }),
        SeeAll("movie", { controller.navigate(Screen.ContinueWatching) }),
        History("series", { controller.navigate(Screen.History) }),
    }

    private class Device(app: RetryApp, fixture: LocalSetupFixture) : LocalConnection by app.clock.waitingFor(fixture.native) {
        private val server = app.server
        private val scope = server.home().scope
        private val profiles = app.state.profiles
        var left = 0
        var titles = TITLES

        fun titles(type: String) = List(titles) { server.card(type, it) }.drop(left)

        private fun entry(card: Card) = ContinuationEntry(card, PlaybackRecord(identity = card.identity, provider_id = card.provider_id,
            title = card.title, position_millis = 600_000, duration_millis = 6_000_000, updated_at_millis = 1_780_000_000_000L), ContinuationStatus.RESUME)

        override suspend fun refreshHome(profile: String) = server.home().let { home ->
            home.copy(rows = home.rows.map { if (it.id == CONTINUE_ROW) it.copy(cards = titles("movie").take(ROW)) else it }.filter { it.cards.isNotEmpty() })
        }

        override suspend fun continuation(profile: String, offset: Int, limit: Int): ContinuationPage {
            val all = titles("movie")
            val next = (offset + limit).takeIf { it < all.size }?.toString()
            return ContinuationPage(scope, 1, all.drop(offset).take(limit).map(::entry), next, complete = next == null)
        }

        override suspend fun bootstrap(profile: String?) = Bootstrap(profiles, "1", refreshHome("1"), emptyList(), emptySet(), continuation = continuation("1"))
        override suspend fun library(profile: String) = titles("anime")
        override suspend fun libraryPage(profile: String, query: LibraryQuery) = LibrarySnapshot(scope, 1, query, titles("anime"), complete = true,
            availability = Availability.AVAILABLE)
        override suspend fun libraryMembership(profile: String) = LibraryMembershipSnapshot(titles("anime").map { it.identity }, 1, complete = true)
        override suspend fun history(profile: String) = titles("series").map { HistoryDisplay(HistoryEntry(it, 1_780_000_000_000L), "Today", 600.0, 6000.0) }
        override suspend fun clearHistory(profile: String) { titles = 0 }
        override suspend fun removeFromContinueWatching(profile: String, card: Card) { left++ }
    }

    private fun app(surface: TestSurface = Surfaces.phone, check: RetryApp.(Device) -> Unit) {
        val fixture = LocalSetupFixture()
        RetryApp(surface, images, RetryServer().apply { continueRow = true }, density = 1f).use { app ->
            try {
                val device = Device(app, fixture)
                app.controller.connection = null
                app.controller.local = device
                app.controller.accept(app.clock.act { device.bootstrap("1") })
                app.list(Screen.Home)
                app.check(device)
            } finally { fixture.close(app.controller) }
        }
    }

    private fun RetryApp.open(place: Place) {
        place.enter(this)
        frames(30)
    }

    private fun RetryApp.shows(place: Place, device: Device) {
        fun title(index: Int) = control(server.card(place.type, index).title)
        until("$place without its first ${device.left}") { title(device.left) != null && (0 until device.left).all { title(it) == null } }
        assertEquals(null, again()?.let(::label), "$place")
    }

    private val RetryApp.held get() = state.continueWatching?.cards?.map { it.identity }

    private val RetryApp.seeAll get() = assertNotNull(state.home).let { home -> state.rowSeeAll(home.rows.single { it.id == CONTINUE_ROW }) }

    @Test @Each("layouts") fun everyListShowsAndFollowsTheTitlesOnTheDevice(surface: TestSurface) = app(surface) { device ->
        for (place in Place.entries) {
            open(place)
            shows(place, device)
            device.left++
            controller.requestQuiet(QuietWork.Refresh)
            shows(place, device)
        }
    }

    @Test @Each("touchAndRemote") fun aTitleCanLeaveContinueWatchingFromItsOwnList(surface: TestSurface) {
        for (place in listOf(Place.SeeAll, Place.ContinueInMyList)) app(surface) { device ->
            if (place == Place.ContinueInMyList) open(Place.MyList)
            open(place)
            shows(place, device)
            removeFirstCard(REMOVE_CONTINUE_LABEL)
            assertEquals(1, device.left)
            shows(place, device)
        }
    }

    @Test fun seeAllReachesTheTitlesHomeHasNoRoomFor() = app { device ->
        assertEquals(RowSeeAll(Screen.ContinueWatching, "Continue Watching", "Everything in progress"), seeAll)
        open(Place.SeeAll)
        controller.continueWatchingMore()
        until("every title") { held == device.titles("movie").map { it.identity } }
        device.left = 1
        controller.requestQuiet(QuietWork.Refresh)
        until("the refresh") { held == device.titles("movie").map { it.identity } }
        assertEquals(RowSeeAll(Screen.ContinueWatching, "Continue Watching", "${TITLES - 1} titles in progress", TITLES - 1), seeAll)
    }

    @Test fun clearingTheHistoryEmptiesContinueWatching() = app { device ->
        open(Place.SeeAll)
        shows(Place.SeeAll, device)
        open(Place.History)
        controller.clearHistory()
        until("the cleared list") { !state.busy && held.orEmpty().isEmpty() }
        open(Place.SeeAll)
        assertEquals(null, control(FIRST_CARD)?.let(::label))
    }

    private companion object {
        const val TITLES = 30
        const val ROW = 12
    }
}
