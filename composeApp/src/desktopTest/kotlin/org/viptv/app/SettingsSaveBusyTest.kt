package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class SettingsSaveBusyTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private fun client(handle: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) =
        HttpClient(MockEngine(handle)) { configureTransport() }

    private fun bootstrapJson() = buildJsonObject {
        put("identity", buildJsonObject { put("profiles", JsonArray(emptyList())); put("profile_id", "2") })
        put("profile_management", Json.encodeToJsonElement(parentFixture(kids = true)))
        put("library", Json.encodeToJsonElement(CatalogPage(emptyList(), null, true)))
    }.toString()

    private fun settingsController(remote: RemoteConnection, scope: CoroutineScope): ApplicationController {
        val controller = ApplicationController(scope, store)
        controller.connection = remote
        controller.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "2",
            parentSettings = parentFixture(), profileManagement = parentFixture())
        return controller
    }

    @Test fun aRestrictionSaveNeverMakesThePageBusy() = runBlocking {
        for (refused in listOf(false, true)) {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val remote = RemoteConnection("https://watch.example", store, client { request ->
                if (request.method == HttpMethod.Put) { started.complete(Unit); release.await() }
                val body = if (request.method == HttpMethod.Put) Json.encodeToString(parentKids(true, 10)) else bootstrapJson()
                respond(body, if (refused && request.method == HttpMethod.Put) HttpStatusCode.InternalServerError else HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"))
            }, browserMode = true)
            val controller = settingsController(remote, this)
            val target = preferenceTarget(kidsPolicyTarget("2"))
            try {
                controller.changeKidsPolicy("2", parentKids(true)); started.await()
                assertTrue(controller.state.value.mutations.isPending(target), "the control that saves says so")
                assertFalse(controller.state.value.busy, "a save on its way disables only its own control")
                release.complete(Unit); controller.finishWork()
                assertFalse(controller.state.value.mutations.isPending(target))
                assertEquals(refused, controller.state.value.mutations.failure(target) != null)
                assertFalse(controller.state.value.busy)
                assertNull(controller.state.value.error)
            } finally { release.complete(Unit); remote.close() }
        }
    }

    @Test fun aPageStillReadingStaysBusyWhenARestrictionIsSaved() = runBlocking {
        val reading = CompletableDeferred<Unit>()
        val remote = RemoteConnection("https://watch.example", store, client { request ->
            val body = if (request.method == HttpMethod.Put) Json.encodeToString(parentKids(true, 10)) else bootstrapJson()
            respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }, browserMode = true)
        val controller = settingsController(remote, this)
        try {
            controller.run { reading.await() }
            controller.changeKidsPolicy("2", parentKids(true))
            controller.writes.jobs { true }.joinAll()
            assertTrue(controller.state.value.busy, "the save ended the busy of a page that is still reading")
            reading.complete(Unit); controller.finishWork()
            assertFalse(controller.state.value.busy)
        } finally { reading.complete(Unit); remote.close() }
    }
}
