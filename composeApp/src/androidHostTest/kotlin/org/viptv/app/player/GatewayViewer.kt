package org.viptv.app.player

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.viptv.app.RecordedList
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemotePlaybackLease
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.PlaybackLeaseOpener
import org.viptv.app.state.Screen
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate

internal val gatewaySource = SourceCandidate("stream", "addon:1", "Fixture")

internal fun gatewayViewer(scope: CoroutineScope, lines: RecordedList<String>, saved: RecordedList<Long> = RecordedList(),
    savedMillis: Long = 0, admits: (Long?) -> String): ApplicationController {
    val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    val client = HttpClient(MockEngine { request ->
        if (request.url.encodedPath.endsWith("/progress")) saved += Json.parseToJsonElement((request.body as TextContent).text).jsonObject.getValue("record").jsonObject.getValue("position_millis").jsonPrimitive.long
        respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
    }) { configureTransport() }
    return ApplicationController(scope, store, playbackDiagnostics = { lines += it }).apply {
        connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        leaseOpener = PlaybackLeaseOpener { remote, _, profile, _, position, _ ->
            val from = position ?: savedMillis
            RemotePlaybackLease(PlaybackInput("lease-$from", admits(position), profileId = profile, timelineOffsetMillis = from,
                durationMillis = 3_600_000, mimeType = "application/x-mpegURL"), 20, remote, gateway = true)
        }
        mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile", sources = listOf(gatewaySource), sourceTitle = episode, preferences = PreferencesSnapshot())
    }
}

private val episode = Card(MediaIdentity("show:1:1", "series", emptyList(), EpisodeCoordinates("aired", 1, 1)),
    provider_id = "metadata", title = "Episode 1", badges = emptyList())
