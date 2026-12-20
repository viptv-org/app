package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

class InterruptedListReturnTest {
    private class MemoryStore(var connection: SavedConnection = SavedConnection.Remote(SavedRemoteSession("https://fixture.example", "r1"))) : RemoteSessionStore {
        override suspend fun read() = (connection as? SavedConnection.Remote)?.session
        override suspend fun savedConnection() = connection
        override suspend fun save(session: SavedRemoteSession) { connection = SavedConnection.Remote(session) }
        override suspend fun clear() { connection = SavedConnection.None }
    }

    private fun card(id: String, title: String) =
        """{"identity":{"id":"$id","kind":"movie","ids":[]},"provider_id":"addon:1","title":"$title","badges":[]}"""

    private inner class Server {
        val requests = EngineRequests<String>()
        @Volatile var held: CompletableDeferred<Unit>? = null
        val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            requests += path
            if (path == "/api/discover" || path.startsWith("/api/profiles/p1/library")) held?.await()
            val body = when {
                path == "/api/auth/device/refresh" -> """{"access_token":"a2","refresh_token":"r2"}"""
                path == "/api/bootstrap" -> """{"identity":{"profiles":[{"id":"p1","name":"Member"}],"profile_id":"p1"},"home":null}"""
                path == "/api/discovery-controls" ->
                    """{"provider_id":"stremio","media_types":["movie"],"controls":[],
                        "catalogs":[{"id":"top","name":"Top","type":"movie"}],"discovery":{"availability":"Available"},
                        "search":{"availability":"Available"},"filters":{"availability":"Available"},
                        "calendar":{"availability":"Unsupported"}}"""
                path == "/api/discover" -> """{"cards":[${(1..3).joinToString(",") { card("browse-$it", "Browse $it") }}],"complete":true}"""
                path.startsWith("/api/meta/") -> """{"item":${card("browse-1", "Browse 1")},"episodes":[]}"""
                path.startsWith("/api/profiles/p1/library") -> {
                    val show = request.url.parameters["show"] ?: "all"
                    """{"scope":{"connection_id":"c","account_id":"a","profile_id":"p1","revision":1},"revision":1,
                        "query":{"source":"favorites","offset":0,"limit":100,"sort":"last_watched","show":"$show","type":"all"},
                        "cards":[${card("browse-1", "Browse 1")}],"complete":true,"availability":"Available","sources":[],"controls":[],"statistics":[]}"""
                }
                else -> """{}"""
            }
            respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
    }

    private val opened = Card(MediaIdentity("browse-1", "movie", emptyList()), provider_id = "addon:1", title = "Browse 1", badges = emptyList())

    private class Case(val screen: Screen, val list: String, val change: (ApplicationController) -> Unit, val rows: (ApplicationState) -> Int)

    private val cases = listOf(
        Case(Screen.Discover, "/api/discover", { it.browseFilter("genre", "Comedy") }, { it.browseCards.size }),
        Case(Screen.Movies, "/api/discover", { it.browseFilter("genre", "Comedy") }, { it.browseCards.size }),
        Case(Screen.Library, "/api/profiles/p1/library", { it.libraryQuery(defaultLibraryQuery().copy(show = "unwatched")) },
            { it.libraryPage?.cards?.size ?: 0 }),
    )

    @Test fun everyListShowsItsRowsAtOnceAndReloadsWhenLeavingInterruptedItsLoad() = runBlocking<Unit> {
        for (case in cases) {
            val server = Server()
            val controller = ApplicationController(this, MemoryStore(), remoteFactory = { origin, storage ->
                RemoteConnection(origin, storage, server.client, browserMode = false)
            })
            val name = case.screen.name
            try {
                controller.restore(); requireNotNull(controller.job).join()
                controller.navigate(case.screen); requireNotNull(controller.job).join()
                assertTrue(case.rows(controller.state.value) > 0, "$name: the list loads")

                val held = CompletableDeferred<Unit>().also { server.held = it }
                val sent = server.requests.count { it.startsWith(case.list) }
                case.change(controller)
                awaitState(what = "$name: the changed list request") { server.requests.count { it.startsWith(case.list) } > sent }
                controller.open(opened)
                awaitState(what = "$name: the title opens") { controller.state.value.screen == Screen.Details }

                controller.navigateBack()
                val back = controller.state.value
                assertEquals(case.screen, back.screen, "$name: Back returns to the list")
                assertTrue(case.rows(back) > 0, "$name: Back shows the last rows at once, never an empty list")

                held.complete(Unit)
                awaitState(what = "$name: the interrupted list reloads in place") {
                    !controller.state.value.listAwaiting(case.screen) && controller.job?.isActive != true
                }
                assertTrue(case.rows(controller.state.value) > 0, "$name: the reloaded rows show")
            } finally { server.held?.complete(Unit); controller.disconnect() }
        }
    }
}
