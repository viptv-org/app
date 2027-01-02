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
abstract class PlaybackBesideFixture {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    protected val title = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "metadata", title = "Movie", badges = emptyList())
    protected val other = title.copy(identity = MediaIdentity("other", "movie", emptyList()), title = "Other")
    private val source = SourceCandidate("stream", "addon:1", "Fixture")
    protected val otherSource = SourceCandidate("other-stream", "addon:1", "Other fixture")
    private val facts = buildJsonObject { put("platform", "android"); put("can_play_direct", true) }
    protected val asked = EngineRequests<String>()
    protected var unauthorized = false

    protected fun TestScope.playing(): ApplicationController {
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

    protected fun TestScope.scopeOfItsOwn() = CoroutineScope(backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext.job))

    protected fun writes() = asked.toList().filterNot { it.endsWith("/heartbeat") || it.startsWith("GET") }
}
