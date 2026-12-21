package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

class WebDeepLinkTest {
    private class Store(var profile: Boolean) : RemoteSessionStore {
        val profileId get() = if (profile) ""","profile_id":"p1"""" else ""
        override suspend fun read() = SavedRemoteSession("https://fixture.example", "r1")
        override suspend fun savedConnection() = SavedConnection.Remote(SavedRemoteSession("https://fixture.example", "r1"))
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private val film = Card(MediaIdentity("tt1", "movie", emptyList()), provider_id = "stremio", title = "The Film", badges = emptyList())
    private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun client(store: Store, requests: EngineRequests<String>) = HttpClient(MockEngine { request ->
        val path = request.url.encodedPath
        requests += path
        if (path == "/api/auth/profile") store.profile = true
        val (body, status) = when {
            path == "/api/auth/device/refresh" -> """{"access_token":"a2","refresh_token":"r2"}""" to HttpStatusCode.OK
            path == "/api/bootstrap" -> """{"identity":{"profiles":[{"id":"p1","name":"Member"},{"id":"p2","name":"Other"}]${store.profileId}},"home":null}""" to HttpStatusCode.OK
            path == "/api/meta/movie/tt1" -> codec.encodeToString(DetailSnapshot.serializer(), DetailSnapshot(film, episodes = emptyList())) to HttpStatusCode.OK
            path.startsWith("/api/meta/") -> """{"error":"Not found"}""" to HttpStatusCode.NotFound
            path.endsWith("/library") -> """{"cards":[],"complete":true}""" to HttpStatusCode.OK
            path.endsWith("/membership") -> """{"identities":[],"revision":1,"complete":true}""" to HttpStatusCode.OK
            else -> """{}""" to HttpStatusCode.OK
        }
        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
    }) { configureTransport() }

    private suspend fun opened(scope: CoroutineScope, path: String, profile: Boolean = true,
        requests: EngineRequests<String> = EngineRequests(), check: suspend (ApplicationController) -> Unit) {
        val store = Store(profile)
        val controller = ApplicationController(scope, store, remoteFactory = { origin, storage ->
            RemoteConnection(origin, storage, client(store, requests), browserMode = false)
        })
        try {
            controller.openWebLocation(WebRoutes.parse(path.substringBefore('?'), path.substringAfter('?', "")))
            controller.restore(); requireNotNull(controller.job).join()
            check(controller)
        } finally { controller.disconnect() }
    }

    @Test fun aTitleLinkOpensThatTitleAndBackGoesHome() = runBlocking<Unit> {
        opened(this, "/title/movie/tt1?provider=stremio") { controller ->
            val shown = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.screen == Screen.Details && it.detail?.item?.title == "The Film" } }
            assertEquals("/title/movie/tt1?provider=stremio", shown.webPath(controller.pendingWebLocation))
            controller.navigateBack()
            assertEquals(Screen.Home, controller.state.value.screen)
        }
    }

    @Test fun aWatchLinkOpensItsTitle() = runBlocking<Unit> {
        opened(this, "/watch/movie/tt1?provider=stremio") { controller ->
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.screen == Screen.Details && it.detail?.item?.title == "The Film" } }
        }
    }

    @Test fun anUnknownTitleFallsBackToHome() = runBlocking<Unit> {
        val requests = EngineRequests<String>()
        opened(this, "/title/movie/missing?provider=stremio", requests = requests) { controller ->
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.screen == Screen.Home && "/api/meta/movie/missing" in requests.snapshot() } }
            assertEquals("/", controller.state.value.webPath(controller.pendingWebLocation))
        }
    }

    @Test fun pageLinksOpenTheirPage() = runBlocking<Unit> {
        for ((path, check) in listOf<Pair<String, (ApplicationState) -> Boolean>>(
            "/movies" to { it.screen == Screen.Movies },
            "/calendar" to { it.screen == Screen.Calendar },
            "/my-list" to { it.screen == Screen.Library },
            "/search?q=dune" to { it.screen == Screen.Search && it.searchTerm == "dune" },
            "/settings/about" to { it.screen == Screen.Settings && it.settingsEntrySection == "About" },
            "/nowhere" to { it.screen == Screen.Home },
        )) opened(this, path) { controller ->
            val state = withTimeout(WAIT_TIMEOUT) { controller.state.first(check) }
            if (path != "/nowhere") assertEquals(path, state.webPath(controller.pendingWebLocation))
        }
    }

    @Test fun aLinkWaitsForTheProfilePickerAndKeepsItsAddress() = runBlocking<Unit> {
        opened(this, "/movies", profile = false) { controller ->
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.screen == Screen.Profiles } }
            assertEquals("/movies", controller.state.value.webPath(controller.pendingWebLocation))
            controller.selectProfile("p1")
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.screen == Screen.Movies } }
        }
    }
}
