package org.viptv.app

import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import java.io.IOException
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

class LiveRequestFailureTest {
    private fun channel(id: String) = LiveChannel(id, "m3u:1", Card(MediaIdentity(id, "live", emptyList()), provider_id = "m3u:1", title = id, badges = emptyList()))
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private inner class Live(browser: Boolean = false, answer: MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) : AutoCloseable {
        val asked = EngineRequests<String>()
        private val clock = ControllerClock()
        private val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        private val remote = RemoteConnection("https://watch.example", store,
            clock.server { request -> asked += request.url.encodedPath; answer(request) }, browserMode = browser)
        private val playing = PlaybackInput("playing", "https://media.example/live.m3u8", profileId = "1", live = true)
        val controller = ApplicationController(clock.scope, store).also {
            it.connection = remote
            it.sourceMemory.rememberChannel("1", "elsewhere")
            it.mutable.value = ApplicationState(screen = Screen.Live, selectedProfile = "1", liveFavoritesAvailable = true,
                livePage = LivePage(channels = listOf(channel("one"), channel("two")), groups = emptyList(), connections = emptyList(),
                    next_cursor = "2", complete = false, availability = Availability.AVAILABLE))
        }
        val state get() = controller.state.value

        fun request(work: ApplicationController.() -> Unit) = clock.run { act { controller.work() }; pass(60.seconds) }
        fun watch() = controller.updateState { it.copy(screen = Screen.Player, playback = playing) }

        fun assertStillWatching(after: String) {
            assertSame(remote, controller.connection, "$after keeps the session")
            assertEquals(listOf("one", "two"), state.livePage?.channels?.map { it.id }, "$after keeps the channels")
            assertEquals(Screen.Player, state.screen, "$after leaves the viewer in the player")
            assertSame(playing, state.playback, "$after leaves playback alone")
            assertNull(state.error, "$after shows no error over the picture")
            assertFalse(state.liveGuideLoading, "$after ends the loading state")
        }

        override fun close() { remote.close(); clock.close() }
    }

    private val failures = mapOf<String, MockRequestHandleScope.(HttpRequestData) -> HttpResponseData>(
        "a timeout" to { throw HttpRequestTimeoutException("https://watch.example", 15_000) },
        "no connection" to { throw IOException("offline") },
        "a server error" to { respond("{}", HttpStatusCode.InternalServerError, json) },
        "an unavailable server" to { respond("{}", HttpStatusCode.ServiceUnavailable, json) },
        "an unreadable answer" to { respond("[]", HttpStatusCode.OK, json) },
        "a refused request in a session that still works" to { request ->
            when (request.url.encodedPath) {
                "/api/auth/status" -> respond("""{"authenticated":true,"csrf_token":"c"}""", HttpStatusCode.OK, json)
                "/api/auth/refresh" -> respond("""{"csrf_token":"c"}""", HttpStatusCode.OK, json)
                else -> respond("{}", HttpStatusCode.Unauthorized, json)
            }
        },
    )

    @Test fun aSessionThatEndsWhileOneGuideLoadsOpensTheSignInScreen() = signsOut { showLiveGuide("one", force = true) }

    @Test fun aSessionThatEndsWhileTheVisibleGuidesLoadOpensTheSignInScreen() = signsOut { loadLiveGuides(listOf("one", "two")) }

    @Test fun aSessionThatEndsWhileRecentChannelsLoadOpensTheSignInScreen() = signsOut { loadLiveRecent() }

    @Test fun aSessionThatEndsWhileAFavouriteIsSavedOpensTheSignInScreen() = signsOut { toggleLiveFavorite("one") }

    @Test fun aFailedGuideNeverStopsWhatTheViewerWatches() = keepsPlaying { showLiveGuide("one", force = true) }

    @Test fun failedVisibleGuidesNeverStopWhatTheViewerWatches() = keepsPlaying { loadLiveGuides(listOf("one", "two")) }

    @Test fun failedRecentChannelsNeverStopWhatTheViewerWatches() = keepsPlaying { loadLiveRecent() }

    @Test fun aFailedGuideIsReadyForARetry() = loadsAgain { showLiveGuide("one", force = true) }

    @Test fun failedVisibleGuidesAreReadyForARetry() = loadsAgain { loadLiveGuides(listOf("one", "two")) }

    @Test fun aGuideSourceThatThrowsLeavesTheCellsReadyForARetry() {
        Live { respond("{}", HttpStatusCode.OK, json) }.use { live ->
            live.controller.liveGuideBatch = { LiveGuideBatch { _, _ -> throw IllegalStateException("broken guide") } }
            live.watch()
            live.request { loadLiveGuides(listOf("one", "two")) }
            live.assertStillWatching("a broken guide source")
            assertEquals(setOf(Availability.TEMPORARILYUNAVAILABLE), live.state.liveGuides.values.map { it.availability }.toSet())
            assertEquals(setOf("one", "two"), live.state.liveGuides.keys)
        }
    }

    private fun signsOut(work: ApplicationController.() -> Unit) = Live { respond("{}", HttpStatusCode.Unauthorized, json) }.use { live ->
        live.request(work)
        assertTrue(live.asked.isNotEmpty(), "the server was asked")
        assertEquals("Session expired. Sign in again.", live.state.error)
        assertEquals(Screen.Connect, live.state.screen)
        assertNull(live.controller.connection)
    }

    private fun keepsPlaying(work: ApplicationController.() -> Unit) {
        for ((why, answer) in failures) Live(browser = true, answer).use { live ->
            live.watch()
            live.request(work)
            assertTrue(live.asked.isNotEmpty(), "the server was asked")
            live.assertStillWatching(why)
        }
    }

    private fun loadsAgain(work: ApplicationController.() -> Unit) {
        for ((why, answer) in failures) {
            var down = true
            Live(browser = true) { request ->
                if (down) answer(request)
                else if (request.url.encodedPath.endsWith("/guides")) respond("""{"guides":[${guide("one")},${guide("two")}]}""", HttpStatusCode.OK, json)
                else respond(guide("one"), HttpStatusCode.OK, json)
            }.use { live ->
                live.request(work)
                assertEquals(Availability.TEMPORARILYUNAVAILABLE, live.state.liveGuides["one"]?.availability, why)
                down = false
                live.request(work)
                assertEquals(Availability.AVAILABLE, live.state.liveGuides["one"]?.availability, "loads again after $why")
            }
        }
    }

    private fun guide(id: String) = Json.encodeToString(LiveGuide(channel_id = id,
        programs = listOf(LiveProgram(id = "program", title = "Program", start_millis = 1000, end_millis = 2000)), availability = Availability.AVAILABLE))
}
