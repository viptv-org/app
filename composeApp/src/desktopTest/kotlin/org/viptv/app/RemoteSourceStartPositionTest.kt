package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.connection.openPlayback
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.PlaybackLeaseOpener
import org.viptv.app.state.Screen
import org.viptv.app.state.openSource
import org.viptv.app.state.releaseRemotePlayback
import org.viptv.app.state.titlePositionMillis
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class RemoteSourceStartPositionTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val movie = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "metadata", title = "Movie", badges = emptyList())
    private val source = SourceCandidate("opaque-stream", "addon:1", "Fixture")
    private val start = 115_000L
    private val facts = buildJsonObject { put("platform", "desktop"); put("can_play_direct", false) }

    private inner class Host(private val delivery: (Double) -> String) {
        val requests = EngineRequests<JsonObject>()
        private val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            fun json(body: String) = respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            when {
                path == "/api/playback" && request.method == HttpMethod.Post -> {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    requests += body
                    json("""{"id":"lease","status":"ready","renew_after_seconds":20,"delivery":${delivery(body.getValue("position").jsonPrimitive.double)}}""")
                }
                path == "/api/playback/lease/segments" -> json("""{"segments":[]}""")
                else -> json("{}")
            }
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)

        fun controller(scope: CoroutineScope): ApplicationController {
            val controller = ApplicationController(scope, store)
            controller.connection = remote
            controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
                connection.openPlayback(candidate, profile, facts, forceGateway, position, torrents = null, stage = stage)
            }
            controller.mutable.value = ApplicationState(
                screen = Screen.Sources,
                selectedProfile = "profile",
                sources = listOf(source),
                sourceTitle = movie,
                preferences = PreferencesSnapshot(),
            )
            return controller
        }

        fun close(controller: ApplicationController, scope: CoroutineScope) {
            controller.job?.cancel()
            controller.releaseRemotePlayback()
            remote.close()
            scope.cancel()
        }
    }

    @Test fun aGatewayTimelineOffsetIsNotAddedToTheRequestedStartTwice() = runBlocking<Unit> {
        val host = Host { seconds -> """{"kind":"gateway","format":"hls","url":"https://media.example/gateway/index.m3u8","position":0,"timeline_offset_seconds":$seconds,"duration":3600}""" }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = host.controller(scope)
        try {
            controller.openSource(source, forceGateway = false, positionMillis = start)
            awaitState(what = "the player") { controller.state.value.playback != null && !controller.state.value.busy }
            val input = assertNotNull(controller.state.value.playback)
            val request = host.requests.snapshot().single()
            assertEquals(start / 1000.0, request.getValue("position").jsonPrimitive.double)
            assertFalse(request.getValue("resume").jsonPrimitive.boolean)
            assertEquals(0L, input.positionMillis)
            assertEquals(start, input.timelineOffsetMillis)
            assertEquals(start, input.titlePositionMillis)
        } finally { host.close(controller, scope) }
    }

    @Test fun aRemoteLeaseKeepsTheMp4PositionTheServerSent() = runBlocking<Unit> {
        val host = Host { seconds -> """{"kind":"gateway","format":"mp4","url":"https://media.example/gateway/index.mp4","position":$seconds}""" }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = host.controller(scope)
        try {
            controller.openSource(source, forceGateway = false, positionMillis = start)
            awaitState(what = "the player") { controller.state.value.playback != null && !controller.state.value.busy }
            val input = assertNotNull(controller.state.value.playback)
            assertEquals(start, input.positionMillis)
            assertEquals(0L, input.timelineOffsetMillis)
            assertEquals(start, input.titlePositionMillis)
        } finally { host.close(controller, scope) }
    }
}
