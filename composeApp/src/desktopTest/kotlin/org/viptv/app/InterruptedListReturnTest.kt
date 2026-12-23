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
                path == "/api/discover" -> {
                    val genre = request.url.parameters["genre"] ?: "all"
                    """{"cards":[${(1..3).joinToString(",") { card("$genre-$it", "$genre $it") }}],"complete":true}"""
                }
                path.startsWith("/api/meta/") -> """{"item":${card("browse-1", "Browse 1")},"episodes":[]}"""
                path.startsWith("/api/profiles/p1/library") -> {
                    val show = request.url.parameters["show"] ?: "all"
                    """{"scope":{"connection_id":"c","account_id":"a","profile_id":"p1","revision":1},"revision":1,
                        "query":{"source":"favorites","offset":0,"limit":100,"sort":"last_watched","show":"$show","type":"all"},
                        "cards":[${card("$show-1", "$show 1")}],"complete":true,"availability":"Available","sources":[],"controls":[],"statistics":[]}"""
                }
                else -> """{}"""
            }
            respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
    }

    private val opened = Card(MediaIdentity("browse-1", "movie", emptyList()), provider_id = "addon:1", title = "Browse 1", badges = emptyList())

    private class Case(
        val screen: Screen, val list: String, val change: (ApplicationController, String) -> Unit,
        val filter: (ApplicationState) -> String, val rows: (ApplicationState) -> List<String>, val choices: Pair<String, String>,
    )

    private val cases = listOf(
        Case(Screen.Discover, "/api/discover", { c, genre -> c.browseFilter("genre", genre) }, { it.browseQuery.genre ?: "all" },
            { s -> s.browseCards.map { it.identity.id } }, "Comedy" to "Drama"),
        Case(Screen.Movies, "/api/discover", { c, genre -> c.browseFilter("genre", genre) }, { it.browseQuery.genre ?: "all" },
            { s -> s.browseCards.map { it.identity.id } }, "Comedy" to "Drama"),
        Case(Screen.Library, "/api/profiles/p1/library", { c, show -> c.libraryQuery(defaultLibraryQuery().copy(show = show)) },
            { it.libraryQuery.show }, { s -> s.libraryPage?.cards.orEmpty().map { it.identity.id } }, "unwatched" to "watched"),
    )

    @Test fun everyListShowsOnlyRowsOfItsFilterAndReloadsWhenLeavingInterruptedItsLoad() = runBlocking<Unit> {
        for (case in cases) for (remembered in listOf(false, true)) {
            val server = Server()
            val controller = ApplicationController(this, MemoryStore(), remoteFactory = { origin, storage ->
                RemoteConnection(origin, storage, server.client, browserMode = false)
            })
            val name = "${case.screen.name}/${if (remembered) "remembered" else "new"}"
            val (wanted, other) = case.choices
            try {
                controller.restore(); requireNotNull(controller.job).join()
                controller.navigate(case.screen); requireNotNull(controller.job).join()
                assertTrue(case.rows(controller.state.value).isNotEmpty(), "$name: the list loads")
                if (remembered) {
                    case.change(controller, wanted); requireNotNull(controller.job).join()
                    case.change(controller, other); requireNotNull(controller.job).join()
                }

                val held = CompletableDeferred<Unit>().also { server.held = it }
                val sent = server.requests.count { it.substringBefore('?') == case.list }
                case.change(controller, wanted)
                awaitState(what = "$name: the changed list request") { server.requests.count { it.substringBefore('?') == case.list } > sent }
                controller.open(opened)
                awaitState(what = "$name: the title opens") { controller.state.value.screen == Screen.Details }

                controller.navigateBack()
                val back = controller.state.value
                assertEquals(case.screen, back.screen, "$name: Back returns to the list")
                assertEquals(wanted, case.filter(back), "$name: Back keeps the chosen filter")
                val rows = case.rows(back)
                assertTrue(rows.all { it.startsWith("$wanted-") }, "$name: every row belongs to the visible filter: $rows")
                if (remembered) assertTrue(rows.isNotEmpty(), "$name: the filter's remembered rows show at once")
                else assertTrue(rows.isEmpty() && back.busy, "$name: placeholders until the filter loads: $rows")

                held.complete(Unit)
                awaitState(what = "$name: the interrupted list reloads in place") {
                    !controller.state.value.listAwaiting(case.screen) && controller.job?.isActive != true
                }
                val loaded = case.rows(controller.state.value)
                assertTrue(loaded.isNotEmpty() && loaded.all { it.startsWith("$wanted-") }, "$name: the reloaded rows show: $loaded")
            } finally { server.held?.complete(Unit); controller.disconnect() }
        }
    }
}
