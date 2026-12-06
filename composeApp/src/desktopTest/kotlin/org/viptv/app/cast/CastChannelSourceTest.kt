package org.viptv.app.cast

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.runBlocking
import org.viptv.app.EngineRequests
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class CastChannelSourceTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val channel = Card(MediaIdentity("ch2", "channel", emptyList()), provider_id = "iptv", title = "BBC Two", badges = emptyList())
    private val target = CastTarget(channel, channelId = "ch2")
    private val rankings = EngineRequests<String>()

    private fun host(streams: List<String>, selection: String, remembered: String? = null): ApplicationCastHost {
        val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            fun json(text: String) = respond(text, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            when {
                path == "/api/profiles/2/live/ch2/sources" ->
                    json("""{"streams":[${streams.joinToString(",") { """{"id":"$it","provider_id":"iptv","label":"$it"}""" }}]}""")
                path == "/api/profiles/2/source-ranking" -> {
                    rankings += path
                    json("""{"streams":[${streams.joinToString(",") { """{"id":"$it"}""" }}],"best_match_id":"b","best_match_ids":["b"],
                        "best_match_fully_matches":true,"source_reuse_supported":true,"source_reuse_ids":["a"]}""")
                }
                else -> json("{}")
            }
        }) { configureTransport() }
        val controller = ApplicationController(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), store)
        controller.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        controller.capability = { DeviceCapability() }
        controller.sourceMemory = SourceMemoryBook(EmptySourceMemoryStore)
        remembered?.let { id -> controller.sourceMemory.remember("2", channel, SourceCandidate(id, "iptv", id)) }
        controller.mutable.value = ApplicationState(selectedProfile = "2",
            preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = selection)))
        return ApplicationCastHost(controller)
    }

    @Test fun bestMatchProfilesSwitchToTheBestMatchWithoutThePicker() = runBlocking {
        assertEquals("b", host(listOf("a", "b"), "best").channelSource(target)?.id)
    }

    @Test fun aRememberedSourceWinsEvenOnAlwaysAsk() = runBlocking {
        assertEquals("a", host(listOf("a", "b"), "ask", remembered = "a").channelSource(target)?.id)
        assertEquals("a", host(listOf("a", "b"), "best", remembered = "a").channelSource(target)?.id)
    }

    @Test fun onlyAlwaysAskWithoutARememberedSourceOpensThePicker() = runBlocking {
        assertNull(host(listOf("a", "b"), "ask").channelSource(target))
    }

    @Test fun aSingleSourceNeverAsks() = runBlocking {
        val before = rankings.snapshot().size
        assertEquals("a", host(listOf("a"), "ask").channelSource(target)?.id)
        assertEquals(before, rankings.snapshot().size)
    }

    @Test fun aChannelWithNoSourceFailsInsteadOfAsking() {
        assertFailsWith<IllegalStateException> { runBlocking { host(emptyList(), "best").channelSource(target) } }
    }
}
