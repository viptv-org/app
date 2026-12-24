package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedConnection
import org.viptv.app.connection.SavedNavigation
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.HomeScreenOwner
import org.viptv.app.state.Screen
import org.viptv.app.state.disconnect
import org.viptv.app.state.navigate
import org.viptv.app.state.navigateBack
import org.viptv.app.state.open
import org.viptv.app.state.openHomeScreenTitle
import org.viptv.app.state.restore
import org.viptv.app.state.updateState
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.Scope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HomeScreenTitleTest {
    private class Store(private val saved: SavedNavigation? = null) : RemoteSessionStore {
        var connection: SavedConnection = SavedConnection.Remote(SavedRemoteSession("https://fixture.example", "r1"))
        override suspend fun read() = (connection as? SavedConnection.Remote)?.session
        override suspend fun savedConnection() = connection
        override suspend fun save(session: SavedRemoteSession) { connection = SavedConnection.Remote(session) }
        override suspend fun clear() { connection = SavedConnection.None }
        override suspend fun navigation(profile: String) = saved
    }

    private val owner = HomeScreenOwner("https://fixture.example", "a1", "p1")
    private val show = Card(MediaIdentity("show", "series", emptyList()), provider_id = "addon:1", title = "The Show", badges = emptyList())
    private val other = show.copy(identity = MediaIdentity("other", "series", emptyList()), title = "Another Show")
    private val card = Card(MediaIdentity("show:1:2", "series", emptyList(), EpisodeCoordinates("aired", 1, 2)), provider_id = "addon:1",
        title = "The Show", badges = emptyList(), parent_identity = show.identity)
    private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val home = codec.encodeToString(HomeSnapshot(Scope("viptv:remote", "a1", "p1", 1), 1, rows = emptyList(), complete = true))
    private var gone = false
    private var forbidden = false

    private fun client() = HttpClient(MockEngine { request ->
        val path = request.url.encodedPath
        if (gone && path.startsWith("/api/meta/")) return@MockEngine respond("""{"error":"This title is no longer available."}""",
            HttpStatusCode.NotFound, headersOf(HttpHeaders.ContentType, "application/json"))
        if (forbidden && path.startsWith("/api/meta/")) return@MockEngine respond("""{"error":"Forbidden"}""",
            HttpStatusCode.Forbidden, headersOf(HttpHeaders.ContentType, "application/json"))
        val body = when {
            path == "/api/auth/device/refresh" -> """{"access_token":"a2","refresh_token":"r2"}"""
            path == "/api/bootstrap" -> """{"identity":{"profiles":[{"id":"p1","name":"Member"}],"profile_id":"p1"},"home":$home}"""
            path.startsWith("/api/meta/") -> codec.encodeToString(DetailSnapshot(show, episodes = listOf(card)))
            path.endsWith("/library") -> """{"cards":[],"complete":true}"""
            path.endsWith("/membership") -> """{"identities":[],"revision":1,"complete":true}"""
            else -> "{}"
        }
        respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
    }) { configureTransport() }

    private fun launch(scope: CoroutineScope, store: Store = Store()) = ApplicationController(scope, store,
        remoteFactory = { origin, storage -> RemoteConnection(origin, storage, client(), browserMode = false) })

    private suspend fun ApplicationController.started() = apply { restore(); requireNotNull(job).join() }

    private suspend fun ApplicationController.showsTheTitle() {
        awaitState(what = "the title's Details") { state.value.let { it.screen == Screen.Details && !it.detailShell && it.detail?.item?.identity?.id == "show" } }
        assertEquals(2L, state.value.detailFocus?.episode)
        assertEquals(Screen.Home, state.value.detailReturnScreen)
    }

    private fun ApplicationController.backLeadsHome() {
        navigateBack()
        assertEquals(Screen.Home, state.value.screen)
        assertTrue(state.value.navBack.isEmpty())
    }

    @Test fun aColdStartOpensTheCardInsteadOfTheLastPage() = runBlocking<Unit> {
        val app = launch(this, Store(SavedNavigation(Screen.Library.name)))
        try {
            app.openHomeScreenTitle(owner, card)
            assertEquals(Screen.Connect, app.state.value.screen, "waits for the saved session")
            app.started()
            app.showsTheTitle()
            app.backLeadsHome()
        } finally { app.disconnect() }
    }

    @Test fun aWarmStartOpensTheCardFromAnyPageAndForgetsThatPagesHistory() = runBlocking<Unit> {
        val app = launch(this)
        try {
            app.started()
            for (leave in listOf<ApplicationController.() -> Unit>({ navigate(Screen.Library); navigate(Screen.Settings) },
                { navigate(Screen.Library); open(other) },
                { updateState { it.copy(screen = Screen.Player, sourceTitle = other, playback = PlaybackInput("lease", "https://media.example/a.m3u8")) } })) {
                app.leave()
                app.openHomeScreenTitle(owner, card)
                app.showsTheTitle()
                assertNull(app.state.value.playback)
                app.backLeadsHome()
            }
        } finally { app.disconnect() }
    }

    @Test fun aTitleThatIsGoneShowsTheNormalErrorAndBackLeadsHome() = runBlocking<Unit> {
        gone = true
        val app = launch(this)
        try {
            app.openHomeScreenTitle(owner, card)
            app.started()
            awaitState(what = "the error") { app.state.value.let { it.screen == Screen.Details && !it.busy && it.error != null } }
            assertEquals("This title is no longer available.", app.state.value.error)
            app.backLeadsHome()
        } finally { app.disconnect() }
    }

    @Test fun aCardTheProfileMayNoLongerWatchShowsTheRefusalAndNothingToPlay() = runBlocking<Unit> {
        forbidden = true
        val app = launch(this)
        try {
            app.openHomeScreenTitle(owner, card)
            app.started()
            awaitState(what = "the refusal") { app.state.value.let { it.screen == Screen.Details && !it.busy && it.error != null } }
            val state = app.state.value
            assertTrue(state.detailShell, "the title shows no episodes and nothing to play")
            assertTrue(state.detail?.episodes.isNullOrEmpty())
            assertNull(state.playback)
            app.backLeadsHome()
        } finally { app.disconnect() }
    }

    @Test fun anotherProfilesCardOnlyOpensTheApp() = runBlocking<Unit> {
        for (foreign in listOf(owner.copy(profile = "p2"), owner.copy(account = "a2"), owner.copy(server = "https://other.example"))) {
            val app = launch(this)
            try {
                app.openHomeScreenTitle(foreign, card)
                app.started()
                app.navigationRestoreJob?.join()
                assertEquals(Screen.Home, app.state.value.screen)
                assertNull(app.pendingHomeScreenTitle)
            } finally { app.disconnect() }
        }
    }
}
