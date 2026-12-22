package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class OpeningDropTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val origin = MetadataOrigin("stremio", "addon:7", "a".repeat(32))
    private val series = Card(MediaIdentity("tt1234567", "series", emptyList()), metadata = CardMetadata(), provider_id = "addon:7", title = "Series",
        badges = emptyList(), metadata_origin = origin)
    private fun Card.episode(number: Long) = copy(identity = MediaIdentity("tt1234567:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        parent_identity = identity, title = "Episode $number")
    private val watched = series.episode(11)
    private val anotherEpisode = series.episode(12)
    private val anotherTitle = Card(MediaIdentity("tt7654321", "movie", emptyList()), provider_id = "addon:7", title = "Film", badges = emptyList(),
        metadata_origin = origin)
    private val source = SourceCandidate("best", "addon:7", "Best", quality_height = 2160)
    private val facts = buildJsonObject { put("platform", "android"); put("can_play_direct", true) }

    private class Server {
        val opens = EngineRequests<JsonObject>()
        val closed = EngineRequests<String>()
        val hold = CompletableDeferred<Unit>()
    }

    private fun TestScope.controller(server: Server): ApplicationController {
        val client = HttpClient(MockEngine) {
            engine {
                dispatcher = StandardTestDispatcher(testScheduler)
                addHandler { request ->
                    val path = request.url.encodedPath
                    fun json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
                        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
                    when {
                        path == "/api/playback" && request.method == HttpMethod.Post -> {
                            server.opens += Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                            server.hold.await()
                            json("""{"id":"lease-${server.opens.size}","status":"ready","renew_after_seconds":20,
                                "delivery":{"kind":"direct","url":"https://media.example/movie-${server.opens.size}.mp4","position":0}}""")
                        }
                        path.startsWith("/api/playback/") && request.method == HttpMethod.Delete -> {
                            server.closed += path.removePrefix("/api/playback/")
                            json("{}")
                        }
                        else -> json("{}")
                    }
                }
            }
            configureTransport()
        }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(backgroundScope, store)
        controller.connection = remote
        controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
            connection.openPlayback(candidate, profile, facts, forceGateway, position, torrents = null, stage = stage)
        }
        controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "owner", sources = listOf(source),
            sourceTitle = watched, preferences = PreferencesSnapshot())
        return controller
    }

    private fun drop(change: (ApplicationState) -> ApplicationState) = runTest {
        val server = Server()
        val controller = controller(server)
        controller.playSource(source)
        runCurrent()
        assertEquals(1, server.opens.size, "the open request")
        controller.updateState(change)
        server.hold.complete(Unit)
        runCurrent()
        val state = controller.state.value
        assertNull(state.playback, "no playback for the viewer who moved on")
        assertNull(state.openingSource, "the opening is dropped")
        assertEquals(Screen.Sources, state.screen)
        assertEquals(listOf("lease-1"), server.closed.snapshot(), "the dropped open's lease is closed")
    }

    @Test fun anotherTitleDropsTheOpeningAndClosesItsLease() = drop { it.copy(sourceTitle = anotherTitle) }

    @Test fun anotherEpisodeDropsTheOpeningAndClosesItsLease() = drop { it.copy(sourceTitle = anotherEpisode) }

    @Test fun anotherProfileDropsTheOpeningAndClosesItsLease() = drop { it.copy(selectedProfile = "guest") }
}
