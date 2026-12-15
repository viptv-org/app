package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.*
import kotlinx.coroutines.runBlocking
import org.viptv.app.connection.*
import kotlin.test.*

class RemoteLiveSourcesTest {
    @Test fun liveSourceCreationUsesTheCurrentMutationRoute() = runBlocking {
        val client = HttpClient(MockEngine { request ->
            if (request.method != HttpMethod.Post || request.url.encodedPath != "/api/profiles/1/live/channel-1/sources") {
                respond("""{"error":"method_not_allowed"}""", HttpStatusCode.MethodNotAllowed,
                    headersOf(HttpHeaders.ContentType, "application/json"))
            } else respond("""{"streams":[{"id":"stream-1","provider_id":"m3u:7","label":"Owned live channel","quality_height":1080,"audio_languages":["eng"]}]}""",
                headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val source = connection.liveSources("1", "channel-1").single()
        assertEquals("stream-1", source.id)
        assertEquals("Owned live channel", source.label)
        assertEquals(1080L, source.quality_height)
        assertEquals(listOf("eng"), source.audio_languages)
        connection.close()
    }

    @Test fun mergedLineupSourcesDecodeProviderNameQualityAndHealth() = runBlocking {
        val client = HttpClient(MockEngine { _ ->
            respond(
                """{"streams":[
                    {"id":"s-1","provider_id":"iptv:1","source_name":"Provider Alpha","name":"Provider Alpha","title":"USA Cartoon Network UHD","quality":"4K","quality_height":2160,"health":"alive","presentation":{"provider_name":"Provider Alpha","source_id":"iptv:1"}},
                    {"id":"s-2","source_id":"iptv:2","source_name":"Provider Beta","name":"Provider Beta","title":"Cartoon Network FHD","quality":"1080p","health":"dead"}
                ]}""",
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }) { configureTransport() }
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val sources = connection.liveSources("1", "lineup:US_Combined:506")
        assertEquals(2, sources.size)
        assertEquals("iptv:1", sources[0].provider_id)
        assertEquals("Provider Alpha", sources[0].presentation?.provider_name)
        assertEquals(2160L, sources[0].quality_height)
        assertEquals("USA Cartoon Network UHD", sources[0].detail)

        assertEquals("iptv:2", sources[1].provider_id)
        assertEquals("Provider Beta", sources[1].presentation?.provider_name)
        assertEquals(1080L, sources[1].quality_height)
        assertEquals("Offline · Cartoon Network FHD", sources[1].detail)
        connection.close()
    }
}
