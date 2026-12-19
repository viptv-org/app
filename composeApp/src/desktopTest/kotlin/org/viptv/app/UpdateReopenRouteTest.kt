package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.viptv.app.connection.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

class UpdateReopenRouteTest {
    private class AndroidStore : RemoteSessionStore {
        var connection: SavedConnection = SavedConnection.Remote(SavedRemoteSession("https://fixture.example", "r1"))
        override suspend fun read() = (connection as? SavedConnection.Remote)?.session
        override suspend fun savedConnection() = connection
        override suspend fun save(session: SavedRemoteSession) { connection = SavedConnection.Remote(session) }
        override suspend fun clear() { connection = SavedConnection.None }
    }

    private val series = Card(MediaIdentity("show", "series", emptyList()), provider_id = "addon:1", title = "The Show", badges = emptyList())
    private fun episode(season: Long, number: Long) = Card(
        MediaIdentity("show:$season:$number", "series", emptyList(), EpisodeCoordinates("aired", season, number)),
        provider_id = "addon:1", title = "Episode $number", badges = emptyList(), parent_identity = series.identity)
    private val detail = DetailSnapshot(series, episodes = listOf(episode(1, 1), episode(2, 1)))
    private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun client(requests: EngineRequests<String> = EngineRequests()) = HttpClient(MockEngine { request ->
        val path = request.url.encodedPath
        requests += path
        val body = when {
            path == "/api/auth/device/refresh" -> """{"access_token":"a2","refresh_token":"r2"}"""
            path == "/api/bootstrap" -> """{"identity":{"profiles":[{"id":"p1","name":"Member"}],"profile_id":"p1"},"home":null}"""
            path.startsWith("/api/meta/") -> codec.encodeToString(DetailSnapshot.serializer(), detail)
            path.endsWith("/library") -> """{"cards":[],"complete":true}"""
            path.endsWith("/membership") -> """{"identities":[],"revision":1,"complete":true}"""
            else -> """{}"""
        }
        respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
    }) { configureTransport() }

    private fun launch(scope: kotlinx.coroutines.CoroutineScope, store: AndroidStore, requests: EngineRequests<String> = EngineRequests()) =
        ApplicationController(scope, store, remoteFactory = { origin, storage -> RemoteConnection(origin, storage, client(requests), browserMode = false) })

    @Test fun theNewVersionReopensTheTitleOnTheSeasonThatWasPickedAndALaterColdStartOpensHome() = runBlocking<Unit> {
        val store = AndroidStore()
        val before = launch(this, store)
        val route = try {
            before.restore(); requireNotNull(before.job).join()
            before.open(series)
            withTimeout(WAIT_TIMEOUT) { before.state.first { it.screen == Screen.Details && !it.detailShell && it.detail != null } }
            before.detailSeasonPicked(series, 2)
            requireNotNull(before.reopenRoute())
        } finally { before.disconnect() }

        val updated = launch(this, store)
        try {
            updated.reopenAfterUpdate(route)
            updated.restore(); requireNotNull(updated.job).join()
            val shown = withTimeout(WAIT_TIMEOUT) { updated.state.first { it.screen == Screen.Details && it.detail?.item?.identity?.id == "show" } }
            assertEquals(DetailFocus(2), shown.detailFocus)
        } finally { updated.disconnect() }

        val later = launch(this, store)
        try {
            later.restore(); requireNotNull(later.job).join(); later.navigationRestoreJob?.join()
            assertEquals(Screen.Home, later.state.value.screen)
        } finally { later.disconnect() }
    }

    @Test fun thePlayerReopensAsItsTitleDetailsOnTheEpisodesSeason() {
        val playing = ApplicationState(selectedProfile = "p1", screen = Screen.Player, sourceTitle = episode(3, 4),
            playback = PlaybackInput("s", "https://fixture.example/v.mkv"))
        val fromHome = assertNotNull(playing.updateReopenRecord(null))
        assertEquals(Screen.Details.name, fromHome.screen)
        assertEquals(series.identity, fromHome.detail?.identity)
        assertNull(fromHome.detail?.parent_identity)
        assertEquals(3L, fromHome.season)

        val fromDetails = assertNotNull(playing.copy(detail = detail).updateReopenRecord(null))
        assertEquals(series, fromDetails.detail)
        assertEquals(3L, fromDetails.season)

        val movie = Card(MediaIdentity("film", "movie", emptyList()), provider_id = "addon:1", title = "Film", badges = emptyList())
        assertEquals(movie, playing.copy(sourceTitle = movie).updateReopenRecord(null)?.detail)
        val live = playing.copy(playback = PlaybackInput("c", "https://fixture.example/live", live = true))
        assertEquals(Screen.Live.name, live.updateReopenRecord(null)?.screen)
    }

    @Test fun onlyBrowsingRoutesAreSaved() {
        val signedIn = ApplicationState(selectedProfile = "p1")
        assertEquals(SavedNavigation(Screen.Settings.name, settings = "About"),
            signedIn.copy(screen = Screen.Settings, settingsPage = SettingsPage("About")).updateReopenRecord(null))
        assertEquals("dune", signedIn.copy(screen = Screen.Search, searchTerm = "dune").updateReopenRecord(null)?.search)
        for (screen in listOf(Screen.Connect, Screen.Profiles, Screen.ProfilePin, Screen.ProfileEdit, Screen.RecoveryCodes))
            assertNull(signedIn.copy(screen = screen).updateReopenRecord(null), "$screen")
        assertNull(ApplicationState(screen = Screen.Details).updateReopenRecord(null), "No profile, no route")
    }

    @Test fun settingsAndSearchReopenWhereTheyWere() = runBlocking<Unit> {
        val store = AndroidStore()
        for ((record, check) in listOf<Pair<SavedNavigation, (ApplicationState) -> Boolean>>(
            SavedNavigation(Screen.Settings.name, settings = "About") to { it.screen == Screen.Settings && it.settingsEntrySection == "About" },
            SavedNavigation(Screen.Search.name, search = "dune") to { it.screen == Screen.Search && it.searchTerm == "dune" },
        )) {
            val controller = launch(this, store)
            try {
                controller.reopenAfterUpdate(Json.encodeToString(ReopenRoute.serializer(), ReopenRoute("p1", record)))
                controller.restore(); requireNotNull(controller.job).join()
                withTimeout(WAIT_TIMEOUT) { controller.state.first(check) }
            } finally { controller.disconnect() }
        }
    }

    @Test fun aLaunchThatOpenedOfflineOnDownloadsReopensTheScreenOnceItConnects() = runBlocking<Unit> {
        val route = Json.encodeToString(ReopenRoute.serializer(), ReopenRoute("p1", SavedNavigation(Screen.Search.name, search = "dune")))
        val controller = launch(this, AndroidStore())
        try {
            controller.restore(); requireNotNull(controller.job).join()
            controller.mutable.value = controller.state.value.copy(screen = Screen.Downloads, navBack = emptyList())
            controller.reopenAfterUpdate(route)
            assertTrue(controller.resumeReopen())
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.screen == Screen.Search && it.searchTerm == "dune" } }

            controller.mutable.value = controller.state.value.copy(screen = Screen.Downloads,
                navBack = listOf(BackEntry(Screen.Home)))
            controller.reopenAfterUpdate(route)
            assertFalse(controller.resumeReopen(), "The viewer already moved on from the landing")
            assertEquals(Screen.Downloads, controller.state.value.screen)
            assertFalse(controller.resumeReopen(), "The route is used at most once")
        } finally { controller.disconnect() }
    }

    @Test fun anotherProfileOpensHome() = runBlocking<Unit> {
        val controller = launch(this, AndroidStore())
        try {
            controller.reopenAfterUpdate(Json.encodeToString(ReopenRoute.serializer(),
                ReopenRoute("someone-else", SavedNavigation(Screen.Search.name, search = "dune"))))
            controller.restore(); requireNotNull(controller.job).join()
            assertEquals(Screen.Home, controller.state.value.screen)
        } finally { controller.disconnect() }
    }
}
