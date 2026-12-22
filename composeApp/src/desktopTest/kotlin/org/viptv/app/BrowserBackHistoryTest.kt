package org.viptv.app

import kotlinx.coroutines.*
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.state.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeSeason
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

class BrowserBackHistoryTest {
    private class Tab : SessionHistory {
        val entries = RecordedList<Int?>().apply { add(null); add(null) }
        var position = 1
        var left = false
        private val moves = ArrayDeque<Int>()
        var popstate: (Int?) -> Unit = {}
        val urls = mutableMapOf<Int, String?>()
        override fun push(index: Int, url: String?) {
            while (entries.size > position + 1) { urls.remove(entries.lastIndex); entries.removeAt(entries.lastIndex) }
            entries += index; position++; urls[position] = url ?: urls[position - 1]
        }
        override fun replace(index: Int, url: String?) { entries[position] = index; if (url != null) urls[position] = url }
        val address get() = urls[position]
        val addresses get() = (1..entries.lastIndex).map { urls[it] }
        override fun go(delta: Int) { moves += delta }
        fun settle() {
            while (moves.isNotEmpty() && !left) {
                val target = position + moves.removeFirst()
                if (target !in entries.indices) continue
                position = target
                if (target == 0) left = true else popstate(entries[target])
            }
        }
        val backEnabled get() = position > 0
        val forwardEnabled get() = position < entries.lastIndex
        fun pressBack() { check(backEnabled); go(-1); settle() }
        fun pressForward() { check(forwardEnabled); go(1); settle() }
    }

    private class Web(private val local: LocalConnection? = null) : AutoCloseable {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }).also {
            it.local = local
            it.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "1", localMode = true)
        }
        val back = GlobalBack(controller)
        val tab = Tab()
        val history = BrowserBackHistory(tab, { back.canGoBack(controller.state.value) }, { back.canGoForward(controller.state.value) },
            back::back, back::forward) { controller.state.value.webPath(controller.pendingWebLocation) }
        init { tab.popstate = history::moved; history.start(); tab.settle() }
        val screen get() = controller.state.value.screen
        fun app(action: ApplicationController.() -> Unit) { controller.action(); history.changed(); tab.settle() }
        fun pressBack() { tab.pressBack(); history.changed(); tab.settle() }
        fun pressForward() { tab.pressForward(); history.changed(); tab.settle() }
        override fun close() { scope.cancel() }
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

    @Test fun browserForwardReturnsToTheTitleDetailsAfterBack() {
        val fixture = LocalSetupFixture()
        val show = Card(MediaIdentity("tt1", "series", emptyList()), provider_id = "addon:1", title = "Show", badges = emptyList())
        val snapshot = DetailSnapshot(show, episodes = emptyList(), seasons = listOf(EpisodeSeason(2, 1, 0)))
        val device = object : LocalConnection by fixture.local {
            override suspend fun detail(profile: String, card: Card, offset: Int) = snapshot
            override suspend fun detailPage(profile: String, card: Card, offset: Int, limit: Int) = snapshot
        }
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
            assertEquals(show.identity, web.controller.state.value.detail?.item?.identity)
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
        val device = object : LocalConnection by fixture.local {
            override suspend fun detail(profile: String, card: Card, offset: Int) =
                if (card.identity.id == related.identity.id) DetailSnapshot(related, episodes = emptyList())
                else DetailSnapshot(show, episodes = emptyList())
            override suspend fun detailPage(profile: String, card: Card, offset: Int, limit: Int) = detail(profile, card, offset)
        }
        val web = Web(device)
        try {
            web.app { navigate(Screen.Movies) }
            web.app { open(show) }
            web.app { open(related) }
            assertEquals(related.identity, web.controller.state.value.detail?.item?.identity)
            web.pressBack()
            assertEquals(Screen.Details, web.screen)
            assertEquals(show.identity, web.controller.state.value.detail?.item?.identity)
            assertTrue(web.tab.forwardEnabled, "Forward must return to the related title just left")
            web.pressForward()
            assertEquals(Screen.Details, web.screen)
            assertEquals(related.identity, web.controller.state.value.detail?.item?.identity)
            web.pressBack()
            assertEquals(show.identity, web.controller.state.value.detail?.item?.identity)
            web.pressBack()
            assertEquals(Screen.Movies, web.screen)
            web.pressForward()
            assertEquals(Screen.Details, web.screen)
            assertEquals(show.identity, web.controller.state.value.detail?.item?.identity)
            web.pressForward()
            assertEquals(Screen.Details, web.screen)
            assertEquals(related.identity, web.controller.state.value.detail?.item?.identity)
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
        val tab = Tab()
        tab.urls[1] = "/title/movie/tt1"
        val state = ApplicationState(screen = Screen.Connect)
        val pending = WebRoutes.parse("/title/movie/tt1")
        val history = BrowserBackHistory(tab, { false }, { false }, {}, {}) { state.webPath(pending) }
        tab.popstate = history::moved
        history.start(); tab.settle()
        assertEquals("/title/movie/tt1", tab.address)
    }

    @Test fun anEntryFromBeforeAReloadKeepsLeaving() {
        val tab = Tab()
        tab.entries.clear(); tab.entries += listOf(null, null, null, null); tab.position = 3
        var backs = 0
        val history = BrowserBackHistory(tab, { false }, { false }, { backs++ }, {})
        tab.popstate = history::moved
        history.start(); tab.settle()
        tab.pressBack()
        assertTrue(tab.left); assertEquals(0, backs)
    }
}
