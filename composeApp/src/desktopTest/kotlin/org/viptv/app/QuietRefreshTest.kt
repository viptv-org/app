package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.client.request.HttpResponseData
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class QuietRefreshTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val base = mapOf("library" to "4", "configuration" to "2", "addons" to "a1", "policy" to "0", "preferences" to "1", "profiles" to "7")
    private fun card(id: String, progress: Double? = null, kind: String = "movie", episode: EpisodeCoordinates? = null) =
        Card(identity = MediaIdentity(id, kind, emptyList(), episode), provider_id = "simkl", title = id, badges = emptyList(), progress = progress)
    private fun home(revision: Long, continuing: List<Card>, catalog: List<Card> = listOf(card("c1"), card("c2"))) = HomeSnapshot(
        Scope("server", "owner", "12", revision), revision, hero = catalog.first(), featured = catalog, rows = listOf(
            HomeRow(id = "continue", title = "Continue Watching", provider_id = "library", state = RowState.READY, cards = continuing),
            HomeRow(browse = HomeBrowseAction(HomeBrowseTarget.DISCOVER, listOf(
                QueryValue("type", listOf("movie")), QueryValue("catalog", listOf("top")))),
                id = "top", title = "Top", provider_id = "addon:1", state = RowState.READY, cards = catalog, next_cursor = "2")),
        complete = true)
    private val shown = home(6, listOf(card("old")))
    private fun addonHome(revision: Long, vararg installed: Int) = home(revision, listOf(card("old"))).let { home ->
        home.copy(rows = home.rows.take(1) + installed.map { n ->
            HomeRow(id = "addon:$n", title = "Addon $n", provider_id = "addon:$n", state = RowState.READY, cards = listOf(card("a$n")))
        })
    }
    private fun addon(n: Int) = IntegrationConnection("addon:$n", "stremio", "7", null, "Addon $n", true, 3, listOf(Capability.DISCOVERY))
    private fun integrationsJson(vararg installed: Int) = """{"configuration":{"scope":{"connection_id":"server","account_id":"7","profile_id":"12","revision":9},""" +
        """"mode":"Server","name":"Parent","browsing_plugin":"stremio","assignments":[""" +
        installed.joinToString(",") { """{"connection_id":"addon:$it","enabled":["Discovery"]}""" } + """]},"connections":[""" +
        installed.joinToString(",") { """{"id":"addon:$it","plugin_id":"stremio","account_id":"7","name":"Addon $it","enabled":true,"revision":3,"capabilities":["Discovery"]}""" } + "]}"
    private fun addonsJson(vararg installed: Int) =
        """{"items":[""" + installed.joinToString(",") { """{"id":$it,"name":"Addon $it","enabled":true}""" } + """],"next_cursor":null}"""
    private fun bootstrap(home: HomeSnapshot, revisions: Map<String, String>?) = buildJsonObject {
        put("identity", buildJsonObject {
            put("profiles", buildJsonArray { add(buildJsonObject { put("id", "12"); put("name", "Parent") }) })
            put("profile_id", "12")
        })
        put("home", Json.encodeToJsonElement(home)); put("integrations", JsonArray(emptyList()))
        revisions?.let { put("revisions", JsonObject(it.mapValues { (_, value) -> JsonPrimitive(value) })) }
    }.toString()

    private inner class Server(val handle: suspend MockRequestHandleScope.(String) -> HttpResponseData) {
        val paths = EngineRequests<String>()
        val client = HttpClient(MockEngine { request -> paths += request.url.encodedPath; handle(request.url.encodedPath) }) { configureTransport() }
    }
    private fun MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
    private fun revisionsJson(value: Map<String, String>) = JsonObject(value.mapValues { (_, v) -> JsonPrimitive(v) }).toString()

    private fun CoroutineScope.controller(server: Server, time: TestTimeSource = TestTimeSource(), state: ApplicationState =
        ApplicationState(screen = Screen.Home, selectedProfile = "12", home = shown)): ApplicationController {
        val controller = ApplicationController(this, store, freshness = Freshness(time))
        controller.connection = RemoteConnection("https://watch.example", store, server.client, browserMode = false)
        controller.mutable.value = state
        controller.freshness.homeBuilt(base)
        return controller
    }
    private suspend fun ApplicationController.returnAfter(elsewhere: () -> Unit) {
        appForeground(false); elsewhere()
        appForeground(true); freshen(); settle()
    }
    // The foreground watcher loops until stopped: stop it even when an assertion fails, or the test hangs.
    private suspend fun ApplicationController.whileForeground(body: suspend ApplicationController.() -> Unit) =
        try { body() } finally { appForeground(false); connection?.close() }
    private suspend fun ApplicationController.settle() { while (true) { val running = quietJob ?: return; running.join(); if (quietJob === running) return } }

    @Test fun unchangedRevisionsMakeOneRevisionsRequestAndNeverRebuildHome() = runBlocking<Unit> {
        val server = Server { path -> if (path == "/api/profiles/12/revisions") json(revisionsJson(base)) else error("Unexpected $path") }
        val controller = controller(server)
        controller.freshen(); controller.settle()
        assertEquals(listOf("/api/profiles/12/revisions"), server.paths)
        assertSame(shown, controller.state.value.home)
        controller.connection?.close()
    }

    @Test fun changedRevisionsReplaceHomeSilentlyAndKeepTheViewersPlace() = runBlocking<Unit> {
        val moved = base + ("library" to "5")
        val fresh = home(7, listOf(card("new", 0.4), card("old")))
        val busyDuringBuild = mutableListOf<Boolean>()
        lateinit var controller: ApplicationController
        val server = Server { path ->
            when (path) {
                "/api/profiles/12/revisions" -> json(revisionsJson(moved))
                "/api/bootstrap" -> { busyDuringBuild += controller.state.value.busy; json(bootstrap(fresh, moved)) }
                else -> error("Unexpected $path")
            }
        }
        val time = TestTimeSource()
        controller = controller(server, time, ApplicationState(screen = Screen.Home, selectedProfile = "12", home = shown,
            navBack = listOf(BackEntry(Screen.Library)), searchTerm = "draft"))
        controller.freshen(); controller.settle()
        val state = controller.state.value
        assertEquals(listOf(false), busyDuringBuild, "A background refresh never shows a busy Home")
        assertEquals(listOf("new", "old"), state.home?.rows?.first()?.cards?.map { it.identity.id })
        assertEquals(Screen.Home, state.screen); assertEquals(listOf(Screen.Library), state.navBack.map { it.screen })
        assertEquals("draft", state.searchTerm); assertNull(state.error); assertFalse(state.busy)
        server.paths.clear()
        time += 15.seconds
        controller.freshnessTick(); controller.settle()
        assertEquals(listOf("/api/profiles/12/revisions"), server.paths, "The rebuilt Home's revisions become the baseline")
        controller.connection?.close()
    }

    @Test fun backgroundRefreshNeverCancelsTheViewersOperation() = runBlocking<Unit> {
        val moved = base + ("addons" to "a2")
        val server = Server { path ->
            when (path) {
                "/api/profiles/12/revisions" -> json(revisionsJson(moved))
                "/api/bootstrap" -> json(bootstrap(home(9, listOf(card("old"))), moved))
                "/api/profiles/12/integrations" -> json(integrationsJson(1))
                "/api/addons" -> json(addonsJson(1))
                else -> error("Unexpected $path")
            }
        }
        val controller = controller(server)
        val gate = CompletableDeferred<Unit>()
        controller.run { gate.await() }
        val operation = requireNotNull(controller.job)
        controller.freshen(); controller.settle()
        assertTrue(operation.isActive, "The viewer's operation keeps running")
        assertTrue(controller.state.value.busy)
        assertEquals(9L, controller.state.value.home?.revision)
        assertEquals(listOf("addon:1"), controller.state.value.addons.map { it.id })
        gate.complete(Unit); operation.join()
        controller.connection?.close()
    }

    @Test fun failedRefreshKeepsHomeWithoutAnErrorAndRetriesAtTheNextCheck() = runBlocking<Unit> {
        val moved = base + ("library" to "5")
        var fail = true
        val server = Server { path ->
            when (path) {
                "/api/profiles/12/revisions" -> json(revisionsJson(moved))
                "/api/bootstrap" -> if (fail) json("{}", HttpStatusCode.InternalServerError) else json(bootstrap(home(7, listOf(card("new"))), moved))
                else -> error("Unexpected $path")
            }
        }
        val time = TestTimeSource()
        val controller = controller(server, time)
        controller.freshen(); controller.settle()
        assertSame(shown, controller.state.value.home); assertNull(controller.state.value.error)
        fail = false; time += 15.seconds
        controller.freshnessTick(); controller.settle()
        assertEquals("new", controller.state.value.home?.rows?.first()?.cards?.single()?.identity?.id)
        controller.connection?.close()
    }

    @Test fun aResultForAReplacedProfileIsDropped() = runBlocking<Unit> {
        val moved = base + ("library" to "5")
        lateinit var controller: ApplicationController
        val server = Server { path ->
            when (path) {
                "/api/profiles/12/revisions" -> json(revisionsJson(moved))
                "/api/bootstrap" -> {
                    controller.mutable.value = controller.mutable.value.copy(selectedProfile = "13", home = null)
                    json(bootstrap(home(7, listOf(card("new"))), moved))
                }
                else -> error("Unexpected $path")
            }
        }
        controller = controller(server)
        controller.freshen(); controller.settle()
        assertNull(controller.state.value.home); assertEquals("13", controller.state.value.selectedProfile)
        controller.connection?.close()
    }

    @Test fun aRequestDuringARefreshRunsAFollowUpCheck() = runBlocking<Unit> {
        val first = base + ("library" to "5")
        val second = base + ("library" to "6")
        val building = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        var revisions = first
        var builds = 0
        val server = Server { path ->
            when (path) {
                "/api/profiles/12/revisions" -> json(revisionsJson(revisions))
                "/api/bootstrap" -> {
                    builds++
                    if (builds == 1) { building.complete(Unit); release.await() }
                    json(bootstrap(home(6L + builds, listOf(card("v$builds"))), if (builds == 1) first else second))
                }
                else -> error("Unexpected $path")
            }
        }
        val controller = controller(server)
        controller.freshen(); building.await()
        revisions = second
        controller.requestQuiet(QuietWork.Check)
        release.complete(Unit); controller.settle()
        assertEquals(2, builds, "A change committed during the build is not acknowledged as rendered")
        assertEquals("v2", controller.state.value.home?.rows?.first()?.cards?.single()?.identity?.id)
        controller.connection?.close()
    }

    @Test fun olderServersFallBackToRefreshingAStaleHomeWhenTheViewerIsIdle() = runBlocking<Unit> {
        var builds = 0
        val server = Server { path ->
            when (path) {
                "/api/profiles/12/revisions" -> json("{}", HttpStatusCode.NotFound)
                "/api/bootstrap" -> { builds++; json(bootstrap(home(7, listOf(card("new"))), null)) }
                else -> error("Unexpected $path")
            }
        }
        val time = TestTimeSource()
        val controller = controller(server, time)
        controller.freshen(); controller.settle()
        assertEquals(0, builds)
        time += 5.minutes
        controller.userActivity()
        controller.freshnessTick(); controller.settle()
        assertEquals(0, builds, "An active viewer is never interrupted by an age-based rebuild")
        time += 20.seconds
        controller.freshnessTick(); controller.settle()
        assertEquals(1, builds)
        assertEquals(listOf("/api/profiles/12/revisions", "/api/bootstrap"), server.paths, "No revisions polling after a 404")
        controller.connection?.close()
    }

    @Test fun theOpenPlayerIsNeverRefreshedUnder() = runBlocking<Unit> {
        val server = Server { path -> error("Unexpected $path") }
        val time = TestTimeSource()
        val controller = controller(server, time, ApplicationState(screen = Screen.Player, selectedProfile = "12", home = shown))
        time += 10.minutes
        controller.freshen(); controller.freshnessTick(); controller.settle()
        assertEquals(emptyList(), server.paths)
        controller.connection?.close()
    }

    @Test fun anExpiredSessionDuringACheckReturnsToConnect() = runBlocking<Unit> {
        val server = Server { path -> json("{}", HttpStatusCode.Unauthorized) }
        val controller = controller(server)
        controller.freshen(); controller.settle()
        assertEquals(Screen.Connect, controller.state.value.screen)
        assertEquals("Session expired. Sign in again.", controller.state.value.error)
    }

    @Test fun closingThePlayerRefreshesContinueWatchingAndTheDetailsItReturnsTo() = runBlocking<Unit> {
        val episode = EpisodeCoordinates("aired", 2, 3)
        val series = card("tt1", kind = "series")
        fun ep(n: Long, progress: Double?) = card("tt1:2:$n", progress, "series", EpisodeCoordinates("aired", 2, n)).copy(parent_identity = series.identity)
        val detail = DetailSnapshot(series, episodes = listOf(ep(1, null), ep(2, null), ep(3, null)), next_cursor = null,
            seasons = listOf(EpisodeSeason(1, 8, 0), EpisodeSeason(2, 3, 8)))
        val saved = CompletableDeferred<Unit>()
        val fresh = home(7, listOf(ep(3, 0.5)))
        val server = Server { path ->
            when (path) {
                "/api/bootstrap" -> { assertTrue(saved.isCompleted, "Home is rebuilt after the final progress save"); json(bootstrap(fresh, base + ("library" to "5"))) }
                "/api/meta/series/tt1" -> json(Json.encodeToString(detail.copy(episodes = listOf(ep(1, null), ep(2, null), ep(3, 0.5)))))
                else -> error("Unexpected $path")
            }
        }
        val controller = controller(server, state = ApplicationState(screen = Screen.Sources, selectedProfile = "12", home = shown,
            detail = detail, sourceTitle = ep(3, null)))
        controller.progressJob = launch { saved.await() }
        controller.closePlayer()
        saved.complete(Unit); controller.settle()
        val state = controller.state.value
        assertEquals(listOf("tt1:2:3"), state.home?.rows?.first()?.cards?.map { it.identity.id })
        assertEquals(listOf(null, null, 0.5), state.detail?.episodes?.map { it.progress })
        assertTrue(server.paths.any { it == "/api/meta/series/tt1" })
        controller.connection?.close()
    }

    @Test fun returningToHomeChecksImmediatelyAndBackgroundStopsChecks() = runBlocking<Unit> {
        val server = Server { path -> if (path == "/api/profiles/12/revisions") json(revisionsJson(base)) else error("Unexpected $path") }
        val time = TestTimeSource()
        val controller = controller(server, time, ApplicationState(screen = Screen.Library, selectedProfile = "12", home = shown))
        controller.navigate(Screen.Home); controller.settle()
        assertEquals(listOf("/api/profiles/12/revisions"), server.paths)
        controller.freshness.foreground(false)
        time += 1.minutes
        controller.freshnessTick(); controller.freshen(); controller.settle()
        assertEquals(1, server.paths.size, "A background client makes no requests")
        controller.connection?.close()
    }

    @Test fun aQuickReturnShowsAContinueWatchingChangeMadeElsewhere() = runBlocking<Unit> {
        val moved = base + ("library" to "5")
        var revisions = base
        val server = Server { path ->
            when (path) {
                "/api/profiles/12/revisions" -> json(revisionsJson(revisions))
                "/api/bootstrap" -> json(bootstrap(home(7, listOf(card("new", 0.4), card("old"))), moved))
                else -> error("Unexpected $path")
            }
        }
        val time = TestTimeSource()
        controller(server, time).whileForeground {
            returnAfter {}
            time += 3.seconds
            returnAfter { revisions = moved }
            assertEquals(listOf("new", "old"), state.value.home?.rows?.first()?.cards?.map { it.identity.id })
            assertEquals(listOf("/api/profiles/12/revisions", "/api/profiles/12/revisions", "/api/bootstrap"), server.paths)
            assertFalse(state.value.busy); assertNull(state.value.error)
        }
    }

    @Test fun theStartAndResumeOfOneReturnMakeOneCheck() = runBlocking<Unit> {
        val server = Server { path -> if (path == "/api/profiles/12/revisions") json(revisionsJson(base)) else error("Unexpected $path") }
        controller(server).whileForeground {
            returnAfter {}
            assertEquals(listOf("/api/profiles/12/revisions"), server.paths)
        }
    }

    @Test fun aReturnWithAMovedLibraryTokenReloadsTheScreenOnDisplay() = runBlocking<Unit> {
        val moved = base + ("library" to "5")
        var revisions = base
        val movie = card("m1")
        val query = defaultLibraryQuery()
        val list = LibrarySnapshot(Scope("server", "owner", "12", 4), 4, query, listOf(card("old")), complete = true,
            availability = Availability.AVAILABLE)
        for (screen in listOf(Screen.Library, Screen.History, Screen.Details)) {
            revisions = base
            val server = Server { path ->
                when (path) {
                    "/api/profiles/12/revisions" -> json(revisionsJson(revisions))
                    "/api/bootstrap" -> json(bootstrap(home(7, listOf(card("new", 0.4))), moved))
                    "/api/profiles/12/library" -> json(Json.encodeToString(list.copy(cards = listOf(card("new"), card("old")))))
                    "/api/profiles/12/history" -> json(Json.encodeToString(listOf(HistoryEntry(card("new", 0.4), 1L))))
                    "/api/meta/movie/m1" -> json(Json.encodeToString(DetailSnapshot(movie.copy(progress = 0.4), episodes = emptyList())))
                    else -> error("Unexpected $path")
                }
            }
            controller(server, state = ApplicationState(screen = screen, selectedProfile = "12", home = shown,
                libraryQuery = query, libraryPage = list, detail = DetailSnapshot(movie, episodes = emptyList()))).whileForeground {
                returnAfter { revisions = moved }
                val now = state.value
                assertEquals(screen, now.screen); assertFalse(now.busy); assertNull(now.error)
                assertEquals(listOf("new"), now.home?.rows?.first()?.cards?.map { it.identity.id }, "Home behind $screen is current")
                when (screen) {
                    Screen.Library -> assertEquals(listOf("new", "old"), now.libraryPage?.cards?.map { it.identity.id })
                    Screen.History -> assertEquals(listOf("new"), now.history.map { it.entry.card.identity.id })
                    else -> assertEquals(0.4, now.detail?.item?.progress, "Details on display shows the new progress")
                }
            }
        }
    }

    @Test fun aMovedAddonsTokenReloadsTheAddOnListAndHome() = runBlocking<Unit> {
        val moved = base + ("addons" to "a2")
        for (screen in listOf(Screen.Settings, Screen.Discover)) {
            var revisions = base
            val server = Server { path ->
                when (path) {
                    "/api/profiles/12/revisions" -> json(revisionsJson(revisions))
                    "/api/bootstrap" -> json(bootstrap(addonHome(7, 1, 3), moved))
                    "/api/profiles/12/integrations" -> json(integrationsJson(1, 3))
                    "/api/addons" -> json(addonsJson(1, 3))
                    "/api/discovery-controls" -> json(discoveryControlsJson("movie", "series", "anime"))
                    "/api/discover" -> json(Json.encodeToString(org.viptv.engine.wire.CatalogPage(listOf(card("b2")), complete = true)))
                    else -> error("Unexpected $path")
                }
            }
            val browsed = listOf(card("b1"))
            controller(server, state = ApplicationState(screen = screen, selectedProfile = "12", home = addonHome(6, 1, 2),
                addons = listOf(addon(1), addon(2)), enabledAddonIds = setOf("addon:1", "addon:2"), browseCards = browsed)).whileForeground {
                returnAfter { revisions = moved }
                val now = state.value
                assertEquals(listOf("addon:1", "addon:3"), now.addons.map { it.id }, "The add-on list on $screen is current")
                assertEquals(setOf("addon:1", "addon:3"), now.enabledAddonIds)
                assertEquals(listOf("continue", "addon:1", "addon:3"), now.home?.rows?.map { it.id }, "Home has the new add-on's row, not the removed one's")
                assertEquals(screen, now.screen); assertFalse(now.busy); assertNull(now.error)
                if (screen == Screen.Discover) assertEquals(listOf("b2"), now.browseCards.map { it.identity.id }, "The Browse page on display reads its titles again")
                else assertEquals(emptyList(), now.browseCards, "Browse loads the new add-ons on its next entry")
            }
        }
    }

    @Test fun aMovedConfigurationTokenReloadsTheAddOnListAndHome() = runBlocking<Unit> {
        val moved = base + ("configuration" to "3")
        for (screen in listOf(Screen.Settings, Screen.Discover)) {
            var revisions = base
            val server = Server { path ->
                when (path) {
                    "/api/profiles/12/revisions" -> json(revisionsJson(revisions))
                    "/api/bootstrap" -> json(bootstrap(addonHome(7, 1), moved))
                    "/api/profiles/12/integrations" -> json(integrationsJson(1))
                    "/api/addons" -> json(addonsJson(1))
                    "/api/discovery-controls" -> json(discoveryControlsJson("movie", "series", "anime"))
                    "/api/discover" -> json(Json.encodeToString(org.viptv.engine.wire.CatalogPage(listOf(card("b2")), complete = true)))
                    else -> error("Unexpected $path")
                }
            }
            val browsed = listOf(card("b1"))
            controller(server, state = ApplicationState(screen = screen, selectedProfile = "12", home = addonHome(6, 1, 2),
                addons = listOf(addon(1), addon(2)), enabledAddonIds = setOf("addon:1", "addon:2"), browseCards = browsed)).whileForeground {
                returnAfter { revisions = moved }
                val now = state.value
                assertEquals(listOf("addon:1"), now.addons.map { it.id }, "The add-on list on $screen drops the disabled add-on")
                assertEquals(setOf("addon:1"), now.enabledAddonIds)
                assertEquals(listOf("continue", "addon:1"), now.home?.rows?.map { it.id }, "Home drops the disabled add-on's row")
                assertEquals(screen, now.screen); assertFalse(now.busy); assertNull(now.error)
                if (screen == Screen.Discover) assertEquals(listOf("b2"), now.browseCards.map { it.identity.id }, "The Browse page on display reads its titles again")
                else assertEquals(emptyList(), now.browseCards, "Browse loads the remaining add-ons on its next entry")
            }
        }
    }

    @Test fun aMovedLibraryTokenAloneLeavesTheAddOnListAlone() = runBlocking<Unit> {
        val moved = base + ("library" to "5")
        var revisions = base
        val server = Server { path ->
            when (path) {
                "/api/profiles/12/revisions" -> json(revisionsJson(revisions))
                "/api/bootstrap" -> json(bootstrap(home(7, listOf(card("new"))), moved))
                else -> error("Unexpected $path")
            }
        }
        val installed = listOf(addon(1))
        controller(server, state = ApplicationState(screen = Screen.Settings, selectedProfile = "12", home = shown, addons = installed)).whileForeground {
            returnAfter { revisions = moved }
            assertEquals(listOf("/api/profiles/12/revisions", "/api/bootstrap"), server.paths, "No add-on requests")
            assertSame(installed, state.value.addons)
            assertEquals(listOf("new"), state.value.home?.rows?.first()?.cards?.map { it.identity.id })
        }
    }

    @Test fun anAddOnOperationOnThisDeviceFinishesBeforeTheAddOnListReloads() = runBlocking<Unit> {
        var installed = intArrayOf(1, 2, 3)
        var revisions = base + ("addons" to "a2")
        val events = EngineRequests<String>()
        val removing = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val server = Server { path ->
            when (path) {
                "/api/addons/2" -> {
                    removing.complete(Unit); release.await()
                    installed = intArrayOf(1, 3); revisions = base + ("addons" to "a3")
                    events += "removed"; json("""{"ok":true}""")
                }
                "/api/profiles/12/revisions" -> json(revisionsJson(revisions))
                "/api/bootstrap" -> json(bootstrap(addonHome(8, *installed), revisions))
                "/api/profiles/12/integrations" -> json(integrationsJson(*installed))
                "/api/addons" -> { events += "list"; json(addonsJson(*installed)) }
                "/api/profiles/12/source-integrations" -> json("{}", HttpStatusCode.NotFound)
                else -> error("Unexpected $path")
            }
        }
        controller(server, state = ApplicationState(screen = Screen.Settings, selectedProfile = "12", home = addonHome(6, 1, 2),
            addons = listOf(addon(1), addon(2)))).whileForeground {
            try { removeAddonWhileReturning(removing, release, events) } finally { release.complete(Unit) }
        }
    }

    private suspend fun ApplicationController.removeAddonWhileReturning(removing: CompletableDeferred<Unit>, release: CompletableDeferred<Unit>,
        events: List<String>) {
        removeAddon("addon:2"); removing.await()
        val operation = writes.jobs { true }.single()
        appForeground(false); appForeground(true); freshen()
        assertNull(withTimeoutOrNull(500) { settle() }, "The background lane waits for the viewer's add-on operation")
        assertTrue(operation.isActive, "The add-on operation is not interrupted")
        assertEquals(emptyList(), events.toList(), "No add-on list is read under the operation")
        release.complete(Unit); operation.join(); settle()
        assertFalse(operation.isCancelled)
        val now = state.value
        assertEquals(listOf("addon:1", "addon:3"), now.addons.map { it.id })
        assertEquals(listOf("continue", "addon:1", "addon:3"), now.home?.rows?.map { it.id })
        assertNull(now.error); assertFalse(now.busy)
        assertEquals(listOf("removed", "list", "list"), events.toList(), "The operation's own reload, then the background one")
    }

    @Test fun aRefreshKeepsTheTailOfARowTheViewerPaged() {
        val paged = shown.copy(rows = shown.rows.map { if (it.id == "top") it.copy(cards = (1..6).map { n -> card("c$n") }, next_cursor = "6") else it })
        val fresh = home(7, listOf(card("new")), catalog = listOf(card("c0"), card("c1")))
        val merged = requireNotNull(mergeHome(paged, fresh, keepLoaded = true))
        val top = merged.rows.single { it.id == "top" }
        assertEquals(listOf("c0", "c1", "c2", "c3", "c4", "c5", "c6"), top.cards.map { it.identity.id })
        assertEquals("6", top.next_cursor)
        assertEquals(listOf("new"), merged.rows.first().cards.map { it.identity.id }, "Continue Watching takes the fresh row")
        val full = paged.copy(rows = paged.rows.map { if (it.id == "top") it.copy(cards = (1..60).map { n -> card("c$n") }, next_cursor = null) else it })
        val kept = requireNotNull(mergeHome(full, fresh, keepLoaded = true)).rows.single { it.id == "top" }
        assertEquals(listOf("c0") + (1..60).map { "c$it" }, kept.cards.map { it.identity.id }, "no shown title leaves a full row")
        assertNull(kept.next_cursor)
        val unpaged = requireNotNull(mergeHome(shown, fresh, keepLoaded = true))
        assertEquals(fresh.rows, unpaged.rows)
        val otherProfile = fresh.copy(scope = fresh.scope.copy(profile_id = "13"))
        assertSame(otherProfile, mergeHome(paged, otherProfile, keepLoaded = true))
        assertEquals(fresh.rows, mergeHome(paged, fresh, keepLoaded = false)?.rows, "a tail the server no longer vouches for goes")
    }

    private fun sparse() = card("c1").copy(title = "The End of Oak Street", subtitle = "2026 · Action")
    private val billboard = card("c1").copy(title = "The End of Oak Street", subtitle = "2026 · Action",
        landscape = "https://art.example/landscape.jpg", poster = "https://art.example/poster.jpg",
        logo = "https://art.example/logo.png")
    private val withArtwork = home(6, listOf(card("old"))).let { shown ->
        shown.copy(hero = billboard, featured = listOf(billboard) + shown.featured.drop(1),
            rows = shown.rows.map { if (it.id == "top") it.copy(cards = listOf(billboard, card("c2"))) else it })
    }

    @Test fun aRebuildKeepsTheArtworkHomeIsAlreadyShowing() {
        val fresh = home(7, listOf(card("new")), catalog = listOf(sparse(), card("c2")))
        for (keepLoaded in listOf(true, false)) {
            val merged = requireNotNull(mergeHome(withArtwork, fresh, keepLoaded))
            assertEquals(billboard, merged.hero, "the hero keeps the artwork it is showing")
            assertEquals(billboard, merged.featured.first(), "the carousel keeps the slide's artwork")
            assertEquals(billboard, merged.rows.single { it.id == "top" }.cards.first(), "a row keeps the art it shows")
            val reshuffled = requireNotNull(mergeHome(withArtwork, fresh.copy(hero = card("other"), featured = listOf(card("other"))), keepLoaded))
            assertEquals(card("other"), reshuffled.hero, "a rebuild that picks a different title still swaps the billboard")
            val reArt = requireNotNull(mergeHome(withArtwork, fresh.copy(hero = sparse().copy(logo = "https://art.example/new-logo.png")), keepLoaded))
            assertEquals("https://art.example/new-logo.png", reArt.hero?.logo, "art a rebuild does bring wins")
            assertEquals("https://art.example/landscape.jpg", reArt.hero?.landscape, "art the rebuild lacks is kept")
        }
    }

    @Test fun aQuietRebuildNeverBlanksTheBillboard() = runBlocking<Unit> {
        val moved = base + ("library" to "5")
        val server = Server { path ->
            when (path) {
                "/api/profiles/12/revisions" -> json(revisionsJson(moved))
                "/api/bootstrap" -> json(bootstrap(home(7, listOf(card("new")), catalog = listOf(sparse())), moved))
                else -> error("Unexpected $path")
            }
        }
        val controller = controller(server, state = ApplicationState(screen = Screen.Home, selectedProfile = "12", home = withArtwork))
        controller.freshen(); controller.settle()
        assertEquals(7L, controller.state.value.home?.revision, "the rebuild landed")
        val hero = requireNotNull(controller.state.value.home?.hero)
        assertEquals("https://art.example/landscape.jpg", hero.landscape, "the hero's backdrop survives the rebuild")
        assertEquals("https://art.example/logo.png", hero.logo, "the hero's logo survives the rebuild")
        controller.connection?.close()
    }

    private fun discoveryControlsJson(vararg types: String): String {
        val typesJson = types.joinToString(",") { "\"$it\"" }
        val catalogsJson = types.mapIndexed { index, type ->
            """{"id":"cat.$index","name":"Top $type","type":"$type","connection_id":"addon:1","addon_id":1,"connection_name":"AIOMetadata"}"""
        }.joinToString(",")
        return """{"provider_id":"stremio","media_types":[$typesJson],"controls":[],"catalogs":[$catalogsJson],""" +
            """"discovery":{"availability":"Available"},"search":{"availability":"Available"},"filters":{"availability":"Available"},"calendar":{"availability":"Unsupported"}}"""
    }

    private fun stremioBrowsing() = ProfileConfiguration(
        Scope("server", "7", "12", 1), ExecutionMode.SERVER, "Parent", browsing_plugin = "stremio", assignments = emptyList(),
    )

    @Test fun quietAddonReloadRepopulatesDiscoveryMediaTypesWhenCleared() = runBlocking<Unit> {
        val moved = base + ("addons" to "a2")
        val server = Server { path ->
            when (path) {
                "/api/profiles/12/revisions" -> json(revisionsJson(moved))
                "/api/bootstrap" -> json(bootstrap(addonHome(7, 1, 3), moved))
                "/api/profiles/12/integrations" -> json(integrationsJson(1, 3))
                "/api/addons" -> json(addonsJson(1, 3))
                "/api/discovery-controls" -> json(discoveryControlsJson("movie", "series", "anime"))
                else -> error("Unexpected $path")
            }
        }
        val controller = controller(server, state = ApplicationState(
            screen = Screen.Home,
            selectedProfile = "12",
            home = addonHome(6, 1),
            profileConfiguration = stremioBrowsing(),
            discoveryMediaTypes = listOf("movie", "series"),
        ))
        try {
            assertFalse(controller.state.value.animeAvailable)
            controller.freshen(); controller.settle()
            val now = controller.state.value
            assertEquals(listOf("movie", "series", "anime"), now.discoveryMediaTypes)
            assertEquals(listOf("movie", "series", "anime"), now.availableDiscoveryTypes)
            assertTrue(now.animeAvailable)
            assertTrue("/api/discovery-controls" in server.paths)
        } finally {
            controller.connection?.close()
        }
    }

    @Test fun publishAddonsRepopulatesDiscoveryMediaTypesWhenClearedWithActiveProfile() = runBlocking<Unit> {
        val server = Server { path ->
            when (path) {
                "/api/discovery-controls" -> json(discoveryControlsJson("movie", "series", "anime"))
                else -> error("Unexpected $path")
            }
        }
        val controller = controller(server, state = ApplicationState(
            screen = Screen.Settings,
            selectedProfile = "12",
            profileConfiguration = stremioBrowsing(),
            discoveryMediaTypes = listOf("movie", "series"),
        ))
        try {
            controller.publishAddons(RemoteAddons(listOf(addon(1)), setOf("addon:1"), stremioBrowsing()), keepBrowse = false)
            withTimeout(WAIT_TIMEOUT) { controller.discoveryMediaTypesJob?.join() }
            assertEquals(listOf("movie", "series", "anime"), controller.state.value.discoveryMediaTypes)
            assertTrue(controller.state.value.animeAvailable)
        } finally {
            controller.connection?.close()
        }
    }

    @Test fun refreshSnapshotRepopulatesDiscoveryMediaTypesWhenNullForActiveProfile() = runBlocking<Unit> {
        val server = Server { path ->
            when (path) {
                "/api/discovery-controls" -> json(discoveryControlsJson("movie", "series", "anime"))
                else -> error("Unexpected $path")
            }
        }
        val controller = controller(server, state = ApplicationState(
            screen = Screen.Home,
            selectedProfile = "12",
            home = shown,
            profileConfiguration = stremioBrowsing(),
            discoveryMediaTypes = null,
        ))
        try {
            assertFalse(controller.state.value.animeAvailable)
            controller.refreshSnapshot(controller.readStart(), Bootstrap(profiles = listOf(Profile("12", "Parent", null)), selected = "12", home = shown, library = emptyList()), refreshDiscovery = true)
            withTimeout(WAIT_TIMEOUT) { controller.discoveryMediaTypesJob?.join() }
            assertEquals(listOf("movie", "series", "anime"), controller.state.value.discoveryMediaTypes)
            assertTrue(controller.state.value.animeAvailable)
        } finally {
            controller.connection?.close()
        }
    }

    @Test fun staleDiscoveryMediaTypesRefreshDoesNotOverwriteNewerProfile() = runBlocking<Unit> {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val server = Server { path ->
            when (path) {
                "/api/discovery-controls" -> {
                    entered.complete(Unit)
                    release.await()
                    json(discoveryControlsJson("movie", "series", "anime"))
                }
                else -> error("Unexpected $path")
            }
        }
        val controller = controller(server, state = ApplicationState(
            screen = Screen.Home,
            selectedProfile = "12",
            home = shown,
            profileConfiguration = stremioBrowsing(),
            discoveryMediaTypes = null,
        ))
        try {
            controller.refreshSnapshot(controller.readStart(), Bootstrap(profiles = listOf(Profile("12", "Parent", null)), selected = "12", home = shown, library = emptyList()), refreshDiscovery = true)
            val pending = requireNotNull(controller.discoveryMediaTypesJob)
            withTimeout(WAIT_TIMEOUT) { entered.await() }
            controller.mutable.value = controller.mutable.value.copy(selectedProfile = "13", discoveryMediaTypes = listOf("movie"))
            release.complete(Unit)
            withTimeout(WAIT_TIMEOUT) { pending.join() }
            assertEquals("13", controller.state.value.selectedProfile)
            assertEquals(listOf("movie"), controller.state.value.discoveryMediaTypes)
        } finally {
            release.complete(Unit)
            controller.connection?.close()
        }
    }
}
