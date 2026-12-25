package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.viptv.app.ContinueWatchingHost.Companion.card
import org.viptv.app.ContinueWatchingHost.Companion.home
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class ContinueWatchingListTest {
    private fun CoroutineScope.controller(host: ContinueWatchingHost, shown: Int, screen: Screen = Screen.Home) =
        ApplicationController(this, host.sessionStore).also {
            it.connection = host.remote
            it.mutable.value = ApplicationState(screen = screen, selectedProfile = "1", home = home(shown), preferences = PreferencesSnapshot())
        }
    private suspend fun until(what: String, condition: () -> Boolean) =
        awaitState(what = what) { condition() }

    @Test fun theEndCardAppearsOnlyWhenTheListHoldsMoreThanTwelve() = runBlocking<Unit> {
        val incomplete = RowSeeAll(Screen.ContinueWatching, "Continue Watching", "13 titles in progress", 13)
        val complete = RowSeeAll(Screen.ContinueWatching, "Continue Watching", "Everything in progress")
        for ((total, expected) in listOf(5 to null, 12 to null, 13 to incomplete, 40 to complete)) {
            ContinueWatchingHost(total).use { host ->
                val controller = controller(host, shown = total)
                controller.checkContinueWatching()
                if (total < 12) {
                    delay(100)
                    assertTrue(host.reads.isEmpty(), "a row of $total is the whole list: nothing to read")
                } else until("$total: the list's first page landed") { controller.state.value.continueWatching != null }
                assertEquals(expected, controller.state.value.rowSeeAll(controller.state.value.home!!.rows.single()), "$total titles in progress")
                controller.checkContinueWatching(); delay(50)
                assertTrue(host.reads.size <= 1, "${host.reads}")
            }
        }
    }

    @Test fun theLocalEngineAndOtherProfilesNeverShowTheEndCard() {
        val list = ContinueWatchingList("1", (1..40).map(::card), next = "24")
        val row = home(12).rows.single()
        val state = ApplicationState(selectedProfile = "1", home = home(12), continueWatchingRead = ContinueWatchingRead(list = list))
        assertEquals(RowSeeAll(Screen.ContinueWatching, "Continue Watching", "Everything in progress"), state.rowSeeAll(row))
        assertNull(state.copy(selectedProfile = "2").rowSeeAll(row), "another profile's list")
        assertNull(state.copy(continueWatchingRead = null).rowSeeAll(row))
    }

    @Test fun thePagePagesThroughFortyEntriesWithTheServerCursor() = runBlocking<Unit> {
        ContinueWatchingHost(40).use { host ->
            val controller = controller(host, shown = 12)
            controller.navigate(Screen.ContinueWatching)
            until("the first page") { controller.state.value.continueWatching != null && !controller.state.value.busy }
            assertEquals((1..24).map(::card), controller.state.value.continueWatching?.cards)
            assertEquals("24", controller.state.value.continueWatching?.next)
            controller.continueWatchingMore()
            until("the second page") { controller.state.value.continueWatching?.cards?.size == 40 && !controller.state.value.busy }
            assertEquals((1..40).map(::card), controller.state.value.continueWatching?.cards)
            assertNull(controller.state.value.continueWatching?.next, "the list is complete")
            controller.continueWatchingMore(); delay(50)
            assertEquals(listOf("0+24", "24+24"), host.reads.toList(), "one read per page, and none past the end")
            assertNull(controller.state.value.error)
        }
    }

    @Test fun openingThePageAfterHomeReadTheListShowsItAtOnce() = runBlocking<Unit> {
        ContinueWatchingHost(30).use { host ->
            val controller = controller(host, shown = 12)
            controller.checkContinueWatching()
            until("Home's read") { controller.state.value.continueWatching != null }
            controller.navigate(Screen.ContinueWatching)
            assertFalse(controller.state.value.busy, "no loading cover: the cards are already here")
            assertEquals(24, controller.state.value.continueWatching?.cards?.size)
            delay(50)
            assertEquals(listOf("0+24"), host.reads.toList())
        }
    }

    @Test fun activatingAnEntryResumesThatEpisodeAndBackReturnsToThePage() = runBlocking<Unit> {
        ContinueWatchingHost(40).use { host ->
            val controller = controller(host, shown = 12)
            controller.navigate(Screen.ContinueWatching)
            until("the first page") { controller.state.value.continueWatching != null && !controller.state.value.busy }
            controller.continueWatchingMore()
            until("the second page") { controller.state.value.continueWatching?.cards?.size == 40 }
            val entry = controller.state.value.continueWatching!!.cards[29]
            controller.playTitle(entry)
            val state = controller.state.value
            assertEquals(Screen.Sources, state.screen, "the card opens its sources at once (app#11)")
            assertEquals(card(30), state.sourceTitle, "sources are for exactly that episode, not the series' first")
            assertEquals(Screen.ContinueWatching, state.detailReturnScreen)
            assertEquals(Screen.Details, state.sourceReturnScreen)
            controller.navigateBack()
            assertEquals(Screen.Details, controller.state.value.screen, "Back from sources opens the title's Details")
            controller.navigateBack()
            assertEquals(Screen.ContinueWatching, controller.state.value.screen, "Back again returns to the page")
            assertEquals(40, controller.state.value.continueWatching?.cards?.size, "with every loaded page")
            controller.job?.cancel()
        }
    }

    @Test fun backFromThePageReturnsHome() = runBlocking<Unit> {
        ContinueWatchingHost(40).use { host ->
            val controller = controller(host, shown = 12)
            controller.navigate(Screen.ContinueWatching)
            assertTrue(controller.state.value.canNavigateBack())
            assertTrue(controller.state.value.systemBackStaysInApp(), "Android and TV Back stay in the app")
            controller.navigateBack()
            assertEquals(Screen.Home, controller.state.value.screen)
            controller.mutable.value = controller.state.value.copy(screen = Screen.ContinueWatching, navBack = emptyList())
            controller.navigateBack()
            assertEquals(Screen.Home, controller.state.value.screen)
            controller.job?.cancel()
        }
    }

    @Test fun aQuietRefreshUpdatesThePageWithoutALoadingCover() = runBlocking<Unit> {
        ContinueWatchingHost(40).use { host ->
            val controller = controller(host, shown = 12, screen = Screen.ContinueWatching)
            controller.loadContinueWatching()
            until("the first page") { controller.state.value.continueWatching != null && !controller.state.value.busy }
            controller.continueWatchingMore()
            until("the second page") { controller.state.value.continueWatching?.cards?.size == 40 && !controller.state.value.busy }
            host.count = 39
            val busy = mutableListOf<Boolean>()
            val watch = launch { controller.state.collect { busy += it.busy } }
            controller.reloadVisibleContinueWatching(QuietOwner(host.remote, null, "1"))
            watch.cancel()
            assertEquals((1..39).map(::card), controller.state.value.continueWatching?.cards, "the loaded pages re-read in one request")
            assertEquals("0+40", host.reads.last())
            assertFalse(busy.any { it }, "the cards never hide behind a loading state")
            controller.checkContinueWatching(); delay(50)
            assertEquals(3, host.reads.size)
        }
    }

    private class SwitchableContinueHost(private val counts: Map<String, Int>) : AutoCloseable {
        private val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val reads = EngineRequests<String>()
        var current = "1"
        var hold: CompletableDeferred<Unit>? = null
        private fun MockRequestHandleScope.json(text: String, status: HttpStatusCode = HttpStatusCode.OK) =
            respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))
        fun home(profile: String) = HomeSnapshot(Scope("viptv:remote", "account", profile, 1), 1,
            rows = listOf(HomeRow(browse = HomeBrowseAction(HomeBrowseTarget.CONTINUE), id = "continue", title = "Continue Watching",
                provider_id = "library", state = RowState.READY, cards = (1..minOf(counts[profile] ?: 0, 12)).map { ContinueWatchingHost.card(it) })),
            complete = true)
        private fun bootstrap(profile: String) = buildJsonObject {
            put("identity", buildJsonObject {
                put("profiles", buildJsonArray {
                    add(buildJsonObject { put("id", "1"); put("name", "One") })
                    add(buildJsonObject { put("id", "2"); put("name", "Two") })
                })
                put("profile_id", profile)
            })
            put("home", Json.encodeToJsonElement(HomeSnapshot.serializer(), home(profile)))
        }.toString()
        private val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            when {
                path == "/api/v4/boot" -> json("{}", HttpStatusCode.NotFound)
                path == "/api/auth/profile" -> {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    current = body.getValue("profile_id").jsonPrimitive.content
                    json("{}")
                }
                path == "/api/bootstrap" -> json(bootstrap(current))
                path.startsWith("/api/profiles/") && path.endsWith("/continue") -> {
                    val profile = path.removePrefix("/api/profiles/").substringBefore('/')
                    val offset = request.url.parameters["offset"]?.toInt() ?: 0
                    val limit = request.url.parameters["limit"]?.toInt() ?: 40
                    reads += profile
                    hold?.await()
                    val total = counts[profile] ?: 0
                    val entries = (offset + 1..minOf(total, offset + limit)).map { ContinueWatchingHost.continueEntry(it) }
                    val next = (offset + limit < total).takeIf { it }?.let { (offset + limit).toString() }
                    json(Json.encodeToString(ContinuationPage(Scope("viptv:remote", "account", profile, 1), 1, entries, next, next == null)))
                }
                else -> json("{}", HttpStatusCode.NotFound)
            }
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val sessionStore: RemoteSessionStore get() = store
        override fun close() = remote.close()
    }

    private fun CoroutineScope.switchable(host: SwitchableContinueHost) =
        ApplicationController(this, host.sessionStore).also {
            it.connection = host.remote
            it.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "1",
                profiles = listOf(Profile("1", "One", null), Profile("2", "Two", null)),
                home = host.home("1"), preferences = PreferencesSnapshot())
        }

    @Test fun seeAllComesBackAfterSwitchingToAnEmptyProfileAndBack() = runBlocking<Unit> {
        SwitchableContinueHost(mapOf("1" to 30, "2" to 0)).use { host ->
            val controller = switchable(host)
            controller.checkContinueWatching()
            until("A's list") { controller.state.value.continueWatching != null }
            assertNotNull(controller.state.value.rowSeeAll(controller.state.value.home!!.rows.single()), "A has See all")
            controller.checkContinueWatching(); delay(50)
            assertEquals(listOf("1"), host.reads.toList(), "no second read while the list is here")

            controller.selectProfile("2"); controller.job?.join()
            assertEquals("2", controller.state.value.selectedProfile)
            controller.checkContinueWatching()
            until("B's Home") { controller.state.value.home?.scope?.profile_id == "2" && !controller.state.value.busy }
            delay(50)
            assertNull(controller.state.value.continueWatching)
            assertNull(controller.state.value.rowSeeAll(controller.state.value.home!!.rows.single()))
            assertEquals(listOf("1"), host.reads.toList(), "an empty row asks for nothing")

            controller.selectProfile("1"); controller.job?.join()
            assertEquals("1", controller.state.value.selectedProfile)
            assertEquals(1L, controller.state.value.home?.revision, "the same Home revision")
            host.hold = CompletableDeferred()
            controller.checkContinueWatching()
            assertNotNull(controller.state.value.home, "Home shows before the list is read")
            assertNull(controller.state.value.continueWatching)
            host.hold!!.complete(Unit)
            until("A's list again") { controller.state.value.continueWatching != null }
            assertEquals(listOf("1", "1"), host.reads.toList())
            assertNotNull(controller.state.value.rowSeeAll(controller.state.value.home!!.rows.single()), "See all is back")
        }
    }

    @Test fun seeAllComesBackAfterSwitchingToAnotherFullProfileAndBack() = runBlocking<Unit> {
        SwitchableContinueHost(mapOf("1" to 30, "2" to 20)).use { host ->
            val controller = switchable(host)
            controller.checkContinueWatching()
            until("A's list") { controller.state.value.continueWatching?.cards?.size == 24 }

            controller.selectProfile("2"); controller.job?.join()
            controller.checkContinueWatching()
            until("B's list") { controller.state.value.continueWatching?.profile == "2" }
            assertEquals(20, controller.state.value.continueWatching?.cards?.size)
            assertNotNull(controller.state.value.rowSeeAll(controller.state.value.home!!.rows.single()), "B has See all too")

            controller.selectProfile("1"); controller.job?.join()
            assertEquals("1", controller.state.value.selectedProfile)
            controller.checkContinueWatching()
            until("A's list again") { controller.state.value.continueWatching?.profile == "1" }
            assertEquals(24, controller.state.value.continueWatching?.cards?.size)
            assertNotNull(controller.state.value.rowSeeAll(controller.state.value.home!!.rows.single()), "See all is back")
            assertEquals(listOf("1", "2", "1"), host.reads.toList())
        }
    }

    @Test fun aPageReadFromAnOlderHomeIsReadAgainWhenHomeMoves() = runBlocking<Unit> {
        SwitchableContinueHost(mapOf("1" to 30)).use { host ->
            val controller = switchable(host)
            controller.mutable.value = controller.state.value.copy(screen = Screen.ContinueWatching)
            host.hold = CompletableDeferred()
            controller.loadContinueWatching()
            until("the page read started") { host.reads.toList() == listOf("1") }
            controller.mutable.value = controller.state.value.copy(home = host.home("1").copy(revision = 2))
            host.hold!!.complete(Unit)
            host.hold = null
            until("the page answer") { controller.state.value.continueWatching != null && !controller.state.value.busy }

            controller.checkContinueWatching()
            until("the list read for the newer Home") { host.reads.size == 2 }
            assertEquals(listOf("1", "1"), host.reads.toList(), "the old answer was not stamped as checked for the new revision")
        }
    }

    @Test fun aRefreshKeepsPagesPastTheServerCeiling() {
        val shown = ContinueWatchingList("1", (1..130).map(::card), next = "130")
        val page = ContinuationPage(Scope("viptv:remote", "account", "1", 2), 2, (2..101).map(ContinueWatchingHost::continueEntry), "100", false)
        val refreshed = shown.refreshedBy("1", page, 100)
        assertEquals((2..130).map(::card), refreshed.cards, "the fresh head, then the tail the viewer paged to")
        assertEquals("130", refreshed.next)
        val complete = page.copy(next_cursor = null, complete = true)
        assertEquals((2..101).map(::card), shown.refreshedBy("1", complete, 100).cards, "a complete fresh list replaces it")
        assertEquals((2..101).map(::card), (null as ContinueWatchingList?).refreshedBy("1", page, 100).cards)
    }
}
