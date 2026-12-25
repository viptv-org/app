package org.viptv.app

import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import org.viptv.app.connection.Bootstrap
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.accept
import org.viptv.app.state.enrichSummary
import org.viptv.app.state.summaryCards
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.Scope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HomeSummaryEnrichmentTest {
    private class Host(clock: ControllerClock) : AutoCloseable {
        private val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val detailPaths = EngineRequests<String>()
        var logo = "logo-A"
        var fail = false
        var gate: CompletableDeferred<Unit>? = null
        private val headers = headersOf(HttpHeaders.ContentType, "application/json")
        private val client = clock.server { request ->
            val path = request.url.encodedPath
            if (!path.startsWith("/api/meta/")) {
                respond("{}", HttpStatusCode.NotFound, headers)
            } else {
                detailPaths += path
                gate?.await()
                if (fail) {
                    respond("{\"error\":\"boom\"}", HttpStatusCode.InternalServerError, headers)
                } else {
                    val item = Card(MediaIdentity(path.substringAfterLast('/'), "movie", emptyList()),
                        provider_id = "simkl", title = "Title", logo = logo, description = "A description", badges = emptyList())
                    respond(Json.encodeToString(DetailSnapshot(item, episodes = emptyList())), HttpStatusCode.OK, headers)
                }
            }
        }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val sessionStore: RemoteSessionStore get() = store
        fun home(profile: String) = HomeSnapshot(Scope("viptv:remote", "account", profile, 1), 1, rows = emptyList(), complete = true)
        override fun close() = remote.close()
    }

    private val profiles = listOf(Profile("A", "A", null), Profile("B", "B", null))

    private fun ControllerClock.controller(host: Host) = ApplicationController(scope, host.sessionStore).also {
        it.connection = host.remote
        it.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "A", profiles = profiles, home = host.home("A"))
    }

    private fun ControllerClock.switch(controller: ApplicationController, host: Host, profile: String) {
        act { controller.accept(Bootstrap(profiles = profiles, selected = profile, home = host.home(profile), library = emptyList())) }
    }

    private fun sparseCard() = Card(MediaIdentity("tt1", "movie", emptyList()), provider_id = "simkl", title = "Title", badges = emptyList())

    @Test fun aProfileSwitchBackFetchesASparseCardAgain() = ControllerClock().use { clock ->
        Host(clock).use { host ->
            val controller = clock.controller(host)
            val card = sparseCard()
            controller.enrichSummary(card)
            clock.until("A's summary") { controller.state.value.summaryCards["tt1"]?.logo == "logo-A" }

            clock.switch(controller, host, "B")
            clock.switch(controller, host, "A")
            assertTrue(controller.state.value.summaryCards.isEmpty())

            controller.enrichSummary(card)
            clock.until("A's summary again") { controller.state.value.summaryCards["tt1"]?.logo == "logo-A" }
            assertEquals(2, host.detailPaths.size)
        }
    }

    @Test fun theSameSparseCardIsFetchedForTheOtherProfile() = ControllerClock().use { clock ->
        Host(clock).use { host ->
            val controller = clock.controller(host)
            val card = sparseCard()
            controller.enrichSummary(card)
            clock.until("A's summary") { controller.state.value.summaryCards["tt1"]?.logo == "logo-A" }

            clock.switch(controller, host, "B")
            host.logo = "logo-B"
            controller.enrichSummary(card)
            clock.until("B's summary") { controller.state.value.summaryCards["tt1"]?.logo == "logo-B" }
            assertEquals("logo-B", controller.state.value.summaryCards["tt1"]?.logo)
            assertEquals(2, host.detailPaths.size)
        }
    }

    @Test fun aLateAnswerDoesNotLandInTheNewProfilesState() = ControllerClock().use { clock ->
        Host(clock).use { host ->
            val controller = clock.controller(host)
            val card = sparseCard()
            host.gate = CompletableDeferred()
            controller.enrichSummary(card)
            clock.settle()
            assertEquals(1, host.detailPaths.size)
            controller.enrichSummary(card)
            clock.settle()
            assertEquals(1, host.detailPaths.size, "a running request is not sent twice")

            clock.switch(controller, host, "B")
            host.gate!!.complete(Unit)
            clock.finish()
            assertTrue(controller.state.value.summaryCards.isEmpty(), "the old answer does not land in B")
        }
    }

    @Test fun aFailedSummaryRequestCanBeAskedAgain() = ControllerClock().use { clock ->
        Host(clock).use { host ->
            val controller = clock.controller(host)
            val card = sparseCard()
            host.fail = true
            controller.enrichSummary(card)
            clock.until("the failed attempt") { host.detailPaths.size == 1 }
            clock.finish()
            assertTrue(controller.state.value.summaryCards.isEmpty())

            host.fail = false
            controller.enrichSummary(card)
            clock.until("the retry") { controller.state.value.summaryCards["tt1"]?.logo == "logo-A" }
            assertEquals(2, host.detailPaths.size)
        }
    }
}
