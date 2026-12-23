package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import uniffi.viptv_core.CoreException
import kotlin.test.*

class SourceIntegrationErrorTextTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    @Test fun theThreeSourceIntegrationCodesUseTheCoreTexts() {
        assertEquals("TMDB rejected this API key. Check the key and try again.",
            sourceIntegrationErrorText(TMDB_KEY_REJECTED, null))
        assertEquals("TMDB could not be reached to check this key. Try again shortly.",
            sourceIntegrationErrorText(TMDB_UNAVAILABLE, null))
        assertEquals("VIPTV Sources could not run. Check its TMDB key in Source integrations.",
            sourceIntegrationErrorText(VSOURCES_UNAVAILABLE, null))
        assertNull(sourceIntegrationErrorText("addon_unavailable", "raw provider text"))
        assertNull(sourceIntegrationErrorText(null, "raw provider text"))
    }

    @Test fun localCoreExceptionsUseTheSameTexts() {
        for ((error, text) in listOf(
            CoreException.TmdbKeyRejected() to "TMDB rejected this API key. Check the key and try again.",
            CoreException.TmdbUnavailable() to "TMDB could not be reached to check this key. Try again shortly.",
            CoreException.VsourcesUnavailable() to "VIPTV Sources could not run. Check its TMDB key in Source integrations.",
        )) {
            assertEquals(text, assertIs<LocalFailure>(localSourceIntegrationFailure(error)).message)
        }
        assertNull(localSourceIntegrationFailure(CoreException.InvalidInput()))
    }

    @Test fun remoteSaveFailuresUseTheCoreCodeTextInsteadOfTheRedactingServerFilter() = runBlocking {
        var code = TMDB_KEY_REJECTED
        var status = HttpStatusCode.UnprocessableEntity
        val client = HttpClient(MockEngine {
            respond("""{"error_code":"$code","error":"raw server message"}""", status,
                headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        try {
            val rejected = assertFailsWith<RemoteFailure> {
                remote.configureSourceIntegration("default", 1, "vsources", buildJsonObject { put("tmdb_api_key", "fixture") })
            }
            assertEquals("TMDB rejected this API key. Check the key and try again.", rejected.message)
            assertEquals(TMDB_KEY_REJECTED, rejected.code)
            code = TMDB_UNAVAILABLE
            status = HttpStatusCode.BadGateway
            val unavailable = assertFailsWith<RemoteFailure> {
                remote.configureSourceIntegration("default", 1, "vsources", buildJsonObject { put("tmdb_api_key", "fixture") })
            }
            assertEquals("TMDB could not be reached to check this key. Try again shortly.", unavailable.message)
            assertEquals(TMDB_UNAVAILABLE, unavailable.code)
        } finally { remote.close() }
    }

    @Test fun serverDiscoveryEventsCarryTheSameTextForKeyedCodes() = runBlocking {
        val client = HttpClient(MockEngine { request ->
            val body = if (request.method == HttpMethod.Post) """{"id":"job"}"""
                else """{"events":[{"source":"vsources:3","streams":[],"error_code":"vsources_unavailable"}],"done":true}"""
            respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        try {
            val outcome = remote.sources(org.viptv.engine.wire.Card(
                org.viptv.engine.wire.MediaIdentity("tt1111111", "movie", emptyList()),
                provider_id = "metadata", title = "Fixture", badges = emptyList()))
            val producer = outcome.producers.single { it.providerId == "vsources:3" }
            assertEquals(VSOURCES_UNAVAILABLE, producer.errorCode)
            assertEquals("VIPTV Sources could not run. Check its TMDB key in Source integrations.", producer.errorMessage)
        } finally { remote.close() }
    }

    @Test fun localEventsApplyCodeTextAndKeepProducerLabel() {
        val producers = linkedMapOf("vsources:3" to SourceProducerOutcome("vsources:3", "VIPTV Sources"))
        applyIntegrationEventError(producers, "vsources:3", IntegrationSourceEvent(1, error_code = VSOURCES_UNAVAILABLE))
        val producer = producers.getValue("vsources:3")
        assertEquals("VIPTV Sources", producer.label)
        assertEquals(VSOURCES_UNAVAILABLE, producer.errorCode)
        assertEquals("VIPTV Sources could not run. Check its TMDB key in Source integrations.", producer.errorMessage)
    }
}
