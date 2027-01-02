package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.player.PlayerFact
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackBesideTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val title = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "metadata", title = "Movie", badges = emptyList())
    private val other = title.copy(identity = MediaIdentity("other", "movie", emptyList()), title = "Other")
    private val source = SourceCandidate("stream", "addon:1", "Fixture")
    private val otherSource = SourceCandidate("other-stream", "addon:1", "Other fixture")
    private val facts = buildJsonObject { put("platform", "android"); put("can_play_direct", true) }
    private val asked = EngineRequests<String>()
    private var unauthorized = false

    private fun TestScope.playing(): ApplicationController {
        val client = HttpClient(MockEngine) {
            engine {
                dispatcher = StandardTestDispatcher(testScheduler)
                addHandler { request ->
                    val path = request.url.encodedPath
                    fun json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
                        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
                    asked += "${request.method.value} $path"
                    when {
                        unauthorized -> json("""{"error":"unauthorized"}""", HttpStatusCode.Unauthorized)
                        path == "/api/playback" && request.method == HttpMethod.Post -> json("""{"id":"lease-${asked.count { it == "POST /api/playback" }}","status":"ready",
                            "renew_after_seconds":20,"delivery":{"kind":"direct","url":"https://media.example/movie.mp4","position":0}}""")
                        path.startsWith("/api/playback/") || path.endsWith("/progress") -> json("{}")
                        else -> json("{}", HttpStatusCode.NotFound)
                    }
                }
            }
            configureTransport()
        }
        val controller = ApplicationController(scopeOfItsOwn(), store)
        controller.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
            connection.openPlayback(candidate, profile, facts, forceGateway, position, torrents = null, stage = stage)
        }
        controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile", sources = listOf(source),
            sourceTitle = title, sourceReturnScreen = Screen.Library, preferences = PreferencesSnapshot())
        controller.playSource(source); runCurrent()
        val input = assertNotNull(controller.state.value.playback)
        controller.observePlaybackFor(input, PlayerFact.Status("Playing"))
        controller.observePlaybackFor(input, PlayerFact.Progress(754_000, 1_400_000)); runCurrent()
        return controller
    }

    private fun TestScope.scopeOfItsOwn() = CoroutineScope(backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext.job))

    private fun TestScope.beside(playing: ApplicationController) = playing.beside(scopeOfItsOwn())

    private fun writes() = asked.toList().filterNot { it.endsWith("/heartbeat") || it.startsWith("GET") }

    @Test fun theMainWindowGoesWhereBackLeadsPastTheSourcePickerWhileThePlaybackStays() = runTest {
        val playing = playing()
        val before = playing.state.value
        val browsing = beside(playing)
        assertEquals(Screen.Library, browsing.state.value.screen)
        assertNull(browsing.state.value.playback)
        assertSame(playing.connection, browsing.connection)
        assertEquals("profile", browsing.state.value.selectedProfile)
        assertSame(before, playing.state.value)
        browsing.navigate(Screen.Settings); runCurrent()
        assertEquals(Screen.Settings, browsing.state.value.screen)
        assertSame(before.playback, playing.state.value.playback)
        assertEquals(1, asked.count { it == "POST /api/playback" })
        playing.closePlayer()
    }

    @Test fun comingBackKeepsThePlaybackAndBackLeadsWhereItLedBefore() = runTest {
        val playing = playing()
        val input = playing.state.value.playback
        val browsing = beside(playing)
        browsing.updateState { it.copy(screen = Screen.Search, library = listOf(other)) }
        playing.takeBack(browsing); browsing.retire(); runCurrent()
        assertSame(input, playing.state.value.playback)
        assertEquals(Screen.Player, playing.state.value.screen)
        assertEquals(listOf(other), playing.state.value.library)
        assertEquals(1, asked.count { it == "POST /api/playback" })
        assertFalse(browsing.scope.isActive)
        assertTrue(playing.scope.isActive)
        playing.closePlayer()
        assertEquals(Screen.Sources, playing.state.value.screen)
    }

    @Test fun closingSavesThePlaceReleasesTheStreamAndLeavesTheMainWindowAlone() = runTest {
        val playing = playing()
        val browsing = beside(playing)
        asked.clear()
        val shown = browsing.state.value.screen
        playing.endPlayback()
        assertNotEquals(Screen.Player, playing.state.value.screen)
        assertNull(playing.state.value.playback)
        runCurrent()
        assertEquals(listOf("PUT /api/profiles/profile/progress", "DELETE /api/playback/lease-1"), writes())
        assertEquals(shown, browsing.state.value.screen)
        playing.retire(); runCurrent()
        assertFalse(playing.scope.isActive)
        assertTrue(browsing.scope.isActive)
    }

    @Test fun anotherTitleInTheMainWindowSavesTheOldPlaceBeforeItOpens() = runTest {
        val playing = playing()
        val browsing = beside(playing)
        asked.clear()
        browsing.updateState { it.copy(screen = Screen.Sources, sourceTitle = other, sources = listOf(otherSource)) }
        browsing.playSource(otherSource); runCurrent()
        assertEquals(listOf("PUT /api/profiles/profile/progress", "DELETE /api/playback/lease-1", "POST /api/playback"), writes())
        assertNull(playing.state.value.playback)
        assertEquals("lease-1", browsing.state.value.playback?.id)
        browsing.closePlayer()
    }

    @Test fun signingOutSavesThePlaceWhileTheSessionStillWorks() = runTest {
        val playing = playing()
        val browsing = beside(playing)
        asked.clear()
        browsing.signOut(); runCurrent(); advanceTimeBy(20_000); runCurrent()
        assertNull(playing.state.value.playback)
        val sent = asked.toList()
        val saved = sent.indexOf("PUT /api/profiles/profile/progress")
        assertTrue(saved >= 0, sent.toString())
        assertTrue(sent.indexOf("DELETE /api/playback/lease-1") > saved, sent.toString())
        assertTrue(sent.drop(saved + 1).any { "logout" in it || "session" in it }, sent.toString())
    }

    @Test fun anExpiredSessionEndsThePlaybackBesideIt() = runTest {
        val playing = playing()
        val browsing = beside(playing)
        unauthorized = true
        browsing.expireSession(browsing.connection, browsing.local); runCurrent()
        assertNull(playing.state.value.playback)
        assertNotEquals(Screen.Player, playing.state.value.screen)
    }

    @Test fun aSavedPlaceShowsOnTheMainWindowsPage() = runTest {
        val playing = playing()
        val browsing = beside(playing)
        browsing.updateState { it.copy(screen = Screen.Details, detail = DetailSnapshot(title, episodes = emptyList())) }
        playing.reflectSavedProgress(title, 900_000, 1_400_000, completed = false)
        assertNotEquals(title, browsing.state.value.detail?.item)
        playing.closePlayer()
    }
}
