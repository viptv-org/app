package org.viptv.app

import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventHandler
import kotlinx.coroutines.*
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import org.viptv.app.components.OpenPanel
import org.viptv.app.components.openPanel
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.DiscoveryCatalog
import org.viptv.app.connection.DiscoveryControls
import org.viptv.app.connection.FeatureAvailability
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.state.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CatalogPage
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeSeason
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

class BrowserBackHistoryTest {
    // On Dispatchers.Unconfined a read that answers on an IO thread runs the controller there, beside the test.
    private class Web(private val local: LocalConnection? = null, private val clock: TestDispatcher = StandardTestDispatcher()) : AutoCloseable {
        val scope = CoroutineScope(SupervisorJob() + clock)
        val controller = ApplicationController(scope, object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }).also {
            it.local = local
            it.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "1", localMode = true)
        }
        val back = GlobalBack(controller)
        val tab = FakeBrowserTab()
        val panels = NavigationEventDispatcher()
        val history = BrowserBackHistory(tab, panels, scope, { back.canGoBack(controller.state.value) }, { back.canGoForward(controller.state.value) },
            back::back, back::forward) { controller.state.value.webPath(controller.pendingWebLocation) }
        init { tab.popstate = history::moved; history.start(); settle() }
        val screen get() = controller.state.value.screen
        val title get() = controller.state.value.detail?.item?.identity
        fun app(action: ApplicationController.() -> Unit) { controller.action(); changed() }
        fun pressBack() { tab.pressBack(); changed() }
        fun pressForward() { tab.pressForward(); changed() }
        fun jump(delta: Int) { tab.jump(delta); changed() }
        private fun changed() { clock.scheduler.runCurrent(); history.changed(); settle() }
        private fun settle() { tab.settle(); clock.scheduler.runCurrent() }
        inner class Panel : NavigationEventHandler<OpenPanel>(OpenPanel(), isBackEnabled = true) {
            var backs = 0
            init { panels.addHandler(this); changed() }
            override fun onBackCompleted() { backs++ }
            fun leave() { remove(); changed() }
        }
        inner class PlainPanel : NavigationEventHandler<OpenPanel>(OpenPanel(), isBackEnabled = true) {
            init { panels.addHandler(this); changed() }
            override fun onBackCompleted() = remove()
        }
        override fun close() { scope.cancel() }
    }

    private class Titles(fixture: LocalSetupFixture, private val read: suspend (Card) -> DetailSnapshot) : LocalConnection by fixture.local {
        private val available = FeatureAvailability("Available")
        override suspend fun discoveryControls(profile: String, type: String) = DiscoveryControls("fake", listOf("movie", "series"), emptyList(),
            catalogs = listOf(DiscoveryCatalog("top", "Top", type)), discovery = available, search = available, filters = available, calendar = available)
        override suspend fun browse(profile: String, query: BrowseQuery) = CatalogPage(cards = emptyList(), complete = true)
        override suspend fun detail(profile: String, card: Card, offset: Int) = read(card)
        override suspend fun detailPage(profile: String, card: Card, offset: Int, limit: Int) = read(card)
    }

    @Test fun browserBackOnHomeLeavesTheSite() = Web().use { web ->
        assertEquals(Screen.Home, web.screen)
        web.pressBack()
        assertTrue(web.tab.left)
    }

    @Test fun browserBackAndForwardWalkTheAppsScreenHistory() = Web().use { web ->
        web.app { navigate(Screen.Movies) }
        web.app { navigate(Screen.Calendar) }
        assertTrue(web.tab.backEnabled); assertFalse(web.tab.forwardEnabled)
        web.pressBack(); assertEquals(Screen.Movies, web.screen)
        assertTrue(web.tab.forwardEnabled, "Forward must be offered after Back")
        web.pressBack(); assertEquals(Screen.Home, web.screen)
        web.pressForward(); assertEquals(Screen.Movies, web.screen)
        web.pressForward(); assertEquals(Screen.Calendar, web.screen)
        assertFalse(web.tab.forwardEnabled)
        web.pressBack(); web.pressBack(); assertEquals(Screen.Home, web.screen)
        assertFalse(web.tab.left)
        web.pressBack(); assertTrue(web.tab.left, "Back on Home with no history left must leave the site")
    }

    @Test fun aPanelOnHomeTakesBackBeforeTheSiteIsLeft() = Web().use { web ->
        web.PlainPanel()
        web.pressBack()
        assertNull(web.panels.history.value.openPanel(), "Back closes the panel")
        assertFalse(web.tab.left, "Back with a panel open on Home stays in the app")
        assertEquals(Screen.Home, web.screen)
        web.pressBack()
        assertTrue(web.tab.left)
    }

    @Test fun aPanelTakesBackAndForwardStillReachesTheSamePage() = Web().use { web ->
        web.app { navigate(Screen.Movies) }
        web.app { navigate(Screen.Calendar) }
        web.pressBack(); assertEquals(Screen.Movies, web.screen)
        val addresses = web.tab.addresses
        web.PlainPanel()
        web.pressBack()
        assertNull(web.panels.history.value.openPanel())
        assertEquals(Screen.Movies, web.screen, "the page under the panel stays")
        assertEquals("/movies", web.tab.address)
        assertEquals(addresses, web.tab.addresses, "the panel leaves the tab's history as it was")
        web.pressForward(); assertEquals(Screen.Calendar, web.screen)
        web.pressBack(); web.pressBack(); assertEquals(Screen.Home, web.screen)
        assertFalse(web.tab.left)
    }

    @Test fun forwardSurvivesAPanelOnTheFirstPage() = Web().use { web ->
        web.app { navigate(Screen.Movies) }
        web.pressBack(); assertEquals(Screen.Home, web.screen)
        web.PlainPanel()
        web.pressBack()
        assertFalse(web.tab.left); assertNull(web.panels.history.value.openPanel())
        web.pressForward(); assertEquals(Screen.Movies, web.screen)
    }

    @Test fun aJumpClosesPanelsOneByOneAndThenGoesBackThePages() {
        val clock = StandardTestDispatcher()
        Web(clock = clock).use { web ->
            web.app { navigate(Screen.Movies) }
            web.app { navigate(Screen.Series) }
            web.app { navigate(Screen.Calendar) }
            val lower = web.Panel()
            val upper = web.Panel()
            web.jump(-3)
            assertEquals(1 to 0, upper.backs to lower.backs, "the lower panel waits until the upper one has left")
            upper.leave(); clock.scheduler.runCurrent()
            assertEquals(1 to 1, upper.backs to lower.backs)
            assertEquals(Screen.Calendar, web.screen, "no page moves while a panel is open")
            lower.leave(); clock.scheduler.runCurrent(); web.tab.settle()
            assertEquals(Screen.Series, web.screen, "the third step is the page's")
            assertEquals("/series", web.tab.address)
            web.pressForward(); assertEquals(Screen.Calendar, web.screen)
        }
    }

    @Test fun aJumpNeverLeavesTheAppFromUnderAPanel() = Web().use { web ->
        web.app { navigate(Screen.Movies) }
        web.app { navigateBack() }
        web.app { navigate(Screen.Series) }
        web.app { navigateBack() }
        assertEquals(Screen.Home, web.screen)
        web.PlainPanel()
        web.jump(-web.tab.position + 1)
        assertNull(web.panels.history.value.openPanel())
        assertFalse(web.tab.left)
        web.pressBack(); assertTrue(web.tab.left)
    }

    @Test fun aSecondBackWaitsForThePanelThatIsLeaving() {
        val clock = StandardTestDispatcher()
        Web(clock = clock).use { web ->
            web.app { navigate(Screen.Movies) }
            val panel = web.Panel()
            web.pressBack()
            web.pressBack()
            assertEquals(1, panel.backs, "a panel that is leaving does not swallow the next Back")
            assertEquals(Screen.Movies, web.screen)
            panel.leave(); clock.scheduler.runCurrent(); web.tab.settle()
            assertEquals(Screen.Home, web.screen)
            assertFalse(web.tab.left)
        }
    }

    @Test fun aPanelThatStaysTakesEveryStepOfTheJump() {
        val clock = StandardTestDispatcher()
        Web(clock = clock).use { web ->
            web.app { navigate(Screen.Movies) }
            web.app { navigate(Screen.Series) }
            val panel = web.Panel()
            web.jump(-2)
            assertEquals(1, panel.backs)
            clock.scheduler.advanceUntilIdle()
            assertEquals(2, panel.backs)
            assertEquals(Screen.Series, web.screen)
        }
    }

    @Test fun aNewPageAfterBackDropsTheForwardStep() = Web().use { web ->
        web.app { navigate(Screen.Movies) }
        web.pressBack(); assertEquals(Screen.Home, web.screen)
        web.app { navigate(Screen.Library) }
        assertFalse(web.tab.forwardEnabled)
        web.pressBack(); assertEquals(Screen.Home, web.screen)
        web.pressForward(); assertEquals(Screen.Library, web.screen)
    }

    @Test fun theInPageArrowAndBrowserBackStayInStep() = Web().use { web ->
        web.app { navigate(Screen.Movies) }
        web.app { navigateBack() }
        assertEquals(Screen.Home, web.screen)
        web.pressForward(); assertEquals(Screen.Movies, web.screen)
        web.app { navigateBack() }
        web.pressBack(); assertTrue(web.tab.left, "Back on Home after the arrow must leave, not stall on a stale entry")
    }

    @Test fun nestedLevelsAndRouteStepsComeFirst() = Web().use { web ->
        web.app { navigate(Screen.Settings) }
        web.app { mutable.value = state.value.copy(settingsPage = SettingsPage("Add-ons", subpage = true)) }
        web.pressBack()
        assertEquals(Screen.Settings, web.screen); assertEquals(SettingsPage(), web.controller.state.value.settingsPage)
        var panelOpen = true
        web.back.routeBackChanged { panelOpen = false }
        web.pressBack()
        assertFalse(panelOpen); assertEquals(Screen.Settings, web.screen)
        web.back.routeBackChanged(null)
        web.pressBack(); assertEquals(Screen.Home, web.screen)
        assertFalse(web.tab.left)
    }

    @Test fun forwardThroughAnUnloadedTitleDrawsItWithTheSeasonItLeft() {
        val clock = StandardTestDispatcher()
        val fixture = LocalSetupFixture()
        val show = Card(MediaIdentity("tt1", "series", emptyList()), provider_id = "addon:1", title = "Show", badges = emptyList())
        val snapshot = DetailSnapshot(show, episodes = emptyList(), seasons = listOf(EpisodeSeason(2, 1, 0)))
        var read: suspend () -> DetailSnapshot = { awaitCancellation() }
        val device = Titles(fixture) { read() }
        val web = Web(device, clock)
        val drawn = mutableListOf<Long?>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            web.controller.state.collect { state ->
                if (state.screen == Screen.Details && state.detail != null) drawn += state.detailFocus?.season
            }
        }
        try {
            web.app { navigate(Screen.Movies) }
            clock.scheduler.advanceUntilIdle(); web.tab.settle()
            web.app { open(show) }
            web.app { detailSeasonPicked(show, 2) }
            web.pressBack()
            drawn.clear()
            read = { snapshot }
            web.pressForward()
            clock.scheduler.runCurrent()
            clock.scheduler.advanceUntilIdle()
            assertEquals(Screen.Details, web.screen)
            assertEquals(listOf(2L), drawn.distinct(), "every state that draws the restored title keeps the season it left")
        } finally {
            collector.cancel()
            web.close()
            fixture.close(web.controller)
        }
    }

    @Test fun aRetryAfterAFailedForwardReadKeepsTheSeasonItLeft() {
        val clock = StandardTestDispatcher()
        val fixture = LocalSetupFixture()
        val show = Card(MediaIdentity("tt1", "series", emptyList()), provider_id = "addon:1", title = "Show", badges = emptyList())
        val snapshot = DetailSnapshot(show, episodes = emptyList(), seasons = listOf(EpisodeSeason(2, 1, 0)))
        var read: suspend () -> DetailSnapshot = { awaitCancellation() }
        val device = Titles(fixture) { read() }
        val web = Web(device, clock)
        val drawn = mutableListOf<Long?>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            web.controller.state.collect { state ->
                if (state.screen == Screen.Details && state.detail != null) drawn += state.detailFocus?.season
            }
        }
        try {
            web.app { navigate(Screen.Movies) }
            clock.scheduler.advanceUntilIdle(); web.tab.settle()
            web.app { open(show) }
            web.app { detailSeasonPicked(show, 2) }
            web.pressBack()
            drawn.clear()
            read = { throw IllegalStateException("the detail read failed") }
            web.pressForward()
            clock.scheduler.advanceUntilIdle()
            assertNotNull(web.controller.state.value.error, "the restore read failed")
            read = { snapshot }
            web.controller.retryDetails()
            clock.scheduler.advanceUntilIdle()
            assertNull(web.controller.state.value.error)
            assertEquals(Screen.Details, web.screen)
            assertEquals(listOf(2L), drawn.distinct(), "the retried read keeps the season the title was left on")
        } finally {
            collector.cancel()
            web.close()
            fixture.close(web.controller)
        }
    }

    @Test fun browserForwardReturnsToTheTitleDetailsAfterBack() {
        val fixture = LocalSetupFixture()
        val show = Card(MediaIdentity("tt1", "series", emptyList()), provider_id = "addon:1", title = "Show", badges = emptyList())
        val snapshot = DetailSnapshot(show, episodes = emptyList(), seasons = listOf(EpisodeSeason(2, 1, 0)))
        val device = Titles(fixture) { snapshot }
        val web = Web(device)
        try {
            web.app { navigate(Screen.Movies) }
            web.app { open(show) }
            assertEquals(Screen.Details, web.screen)
            web.app { detailSeasonPicked(show, 2) }
            assertTrue(web.tab.address.orEmpty().startsWith("/title/series/tt1"), "the title has its own address (${web.tab.address})")
            web.pressBack(); assertEquals(Screen.Movies, web.screen)
            assertEquals("/movies", web.tab.address)
            assertEquals(2L, web.controller.state.value.navForward.lastOrNull()?.season)
            assertTrue(web.tab.forwardEnabled, "Forward must be offered after Back from a title")
            web.pressForward(); assertEquals(Screen.Details, web.screen)
            assertEquals(show.identity, web.title)
            assertEquals(2L, web.controller.state.value.detailFocus?.season)
            assertTrue(web.tab.address.orEmpty().startsWith("/title/series/tt1"))
            web.pressBack(); assertEquals(Screen.Movies, web.screen)
            web.pressBack(); assertEquals(Screen.Home, web.screen)
            web.pressForward(); assertEquals(Screen.Movies, web.screen)
            web.pressForward(); assertEquals(Screen.Details, web.screen)
            assertEquals(2L, web.controller.state.value.detailFocus?.season)
        } finally {
            web.close()
            fixture.close(web.controller)
        }
    }

    @Test fun forwardWalksTheRelatedTitleChainAndReturnsToItsOrigin() {
        val fixture = LocalSetupFixture()
        val show = Card(MediaIdentity("tt1", "series", emptyList()), provider_id = "addon:1", title = "Show", badges = emptyList())
        val related = Card(MediaIdentity("tt2", "movie", emptyList()), provider_id = "addon:1", title = "Related", badges = emptyList())
        val device = Titles(fixture) { DetailSnapshot(if (it.identity.id == related.identity.id) related else show, episodes = emptyList()) }
        val web = Web(device)
        try {
            web.app { navigate(Screen.Movies) }
            web.app { open(show) }
            web.app { open(related) }
            assertEquals(related.identity, web.title)
            web.pressBack()
            assertEquals(Screen.Details, web.screen)
            assertEquals(show.identity, web.title)
            assertTrue(web.tab.forwardEnabled, "Forward must return to the related title just left")
            web.pressForward()
            assertEquals(Screen.Details, web.screen)
            assertEquals(related.identity, web.title)
            web.pressBack()
            assertEquals(show.identity, web.title)
            web.pressBack()
            assertEquals(Screen.Movies, web.screen)
            web.pressForward()
            assertEquals(Screen.Details, web.screen)
            assertEquals(show.identity, web.title)
            web.pressForward()
            assertEquals(Screen.Details, web.screen)
            assertEquals(related.identity, web.title)
        } finally {
            web.close()
            fixture.close(web.controller)
        }
    }

    @Test fun twoQuickForwardPressesStillLoadTheTitleBetweenThem() {
        val fixture = LocalSetupFixture()
        val show = Card(MediaIdentity("tt1", "series", emptyList()), provider_id = "addon:1", title = "Show", badges = emptyList())
        val related = Card(MediaIdentity("tt2", "movie", emptyList()), provider_id = "addon:1", title = "Related", badges = emptyList())
        val under = show.copy(identity = show.identity.copy(id = "tt3"), title = "Under")
        var slow: CompletableDeferred<Unit>? = null
        val web = Web(Titles(fixture) { slow?.await(); DetailSnapshot(it, episodes = emptyList(), seasons = listOf(EpisodeSeason(2, 1, 0))) })
        try {
            web.app { navigate(Screen.Movies) }
            web.app { open(under) }
            web.app { open(show) }
            web.app { open(related) }
            repeat(3) { web.pressBack() }; assertEquals(Screen.Movies, web.screen)
            web.pressForward(); assertEquals(under.identity, web.title)
            val answer = CompletableDeferred<Unit>().also { slow = it }
            web.pressForward(); assertEquals(show.identity, web.title)
            web.pressForward(); assertEquals(related.identity, web.title)
            answer.complete(Unit)
            web.pressBack()
            assertEquals(show.identity, web.title)
            assertEquals(listOf(2L), web.controller.state.value.detail?.seasons?.map { it.season })
            assertFalse(web.controller.state.value.detailShell)
        } finally {
            web.close()
            fixture.close(web.controller)
        }
    }

    @Test fun theAddressFollowsEveryScreenAndBackForwardRestoreIt() = Web().use { web ->
        assertEquals("/", web.tab.address)
        web.app { navigate(Screen.Movies) }
        web.app { navigate(Screen.Calendar) }
        assertEquals(listOf("/", "/movies", "/calendar"), web.tab.addresses)
        web.pressBack(); assertEquals("/movies", web.tab.address)
        web.pressBack(); assertEquals("/", web.tab.address)
        web.pressForward(); assertEquals("/movies", web.tab.address); assertEquals(Screen.Movies, web.screen)
        web.pressForward(); assertEquals("/calendar", web.tab.address); assertEquals(Screen.Calendar, web.screen)
        web.app { navigateBack() }
        assertEquals("/movies", web.tab.address)
        web.pressBack(); assertEquals(Screen.Home, web.screen); assertEquals("/", web.tab.address)
        web.pressBack(); assertTrue(web.tab.left)
    }

    @Test fun typingASearchReplacesItsAddress() = Web().use { web ->
        web.app { navigate(Screen.Search) }
        val entries = web.tab.entries.size
        web.app { mutable.value = state.value.copy(searchTerm = "du") }
        web.app { mutable.value = state.value.copy(searchTerm = "dune") }
        assertEquals("/search?q=dune", web.tab.address)
        assertEquals(entries, web.tab.entries.size)
        web.pressBack(); assertEquals(Screen.Home, web.screen); assertEquals("/", web.tab.address)
    }

    @Test fun aSettingsSectionGetsItsOwnEntry() = Web().use { web ->
        web.app { navigate(Screen.Settings) }
        web.app { mutable.value = state.value.copy(settingsPage = SettingsPage("Add-ons", subpage = true)) }
        assertEquals("/settings/add-ons", web.tab.address)
        web.pressBack()
        assertEquals(SettingsPage(), web.controller.state.value.settingsPage); assertEquals("/settings", web.tab.address)
        web.pressBack(); assertEquals(Screen.Home, web.screen); assertEquals("/", web.tab.address)
    }

    @Test fun aColdLinkKeepsItsAddressUntilTheProfileIsPicked() {
        val tab = FakeBrowserTab()
        tab.urls[1] = "/title/movie/tt1"
        val state = ApplicationState(screen = Screen.Connect)
        val pending = WebRoutes.parse("/title/movie/tt1")
        val history = BrowserBackHistory(tab, NavigationEventDispatcher(), CoroutineScope(Dispatchers.Unconfined), { false }, { false }, {}, {}) { state.webPath(pending) }
        tab.popstate = history::moved
        history.start(); tab.settle()
        assertEquals("/title/movie/tt1", tab.address)
    }

    @Test fun anEntryFromBeforeAReloadKeepsLeaving() {
        val tab = FakeBrowserTab()
        tab.entries.clear(); tab.entries += listOf(null, null, null, null); tab.position = 3
        var backs = 0
        val history = BrowserBackHistory(tab, NavigationEventDispatcher(), CoroutineScope(Dispatchers.Unconfined), { false }, { false }, { backs++ }, {})
        tab.popstate = history::moved
        history.start(); tab.settle()
        tab.pressBack()
        assertTrue(tab.left); assertEquals(0, backs)
    }
}
