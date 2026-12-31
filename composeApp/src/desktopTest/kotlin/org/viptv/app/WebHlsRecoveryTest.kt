package org.viptv.app

import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.player.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class WebHlsRecoveryTest {
    private val source = SourceCandidate("chosen", "addon:1", "Chosen")
    private val other = SourceCandidate("other", "addon:2", "Other")
    private val movie = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "addon:1", title = "Movie", badges = emptyList())

    private inner class Browser {
        val fixture = LocalSetupFixture()
        val clock = fixture.clock
        val requests = EngineRequests<JsonObject>()
        val calls = EngineRequests<String>()
        private val client = clock.server { request ->
            val path = request.url.encodedPath
            val payload = if (path == "/api/playback" && request.method == HttpMethod.Post) {
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                requests += body
                val id = "lease-${requests.size}"
                calls += "open $id"
                val start = if (body.getValue("resume").jsonPrimitive.boolean) 115.0 else body.getValue("position").jsonPrimitive.double
                val mode = if ("conversion" in body) "encode" else "copy"
                """{"id":"$id","status":"ready","delivery":{"kind":"gateway","url":"https://media.example/media/$id/token/index.m3u8",
                    "format":"hls","mode":"remux","video_mode":"$mode","audio_mode":"copy","live":false,
                    "position":0,"timeline_offset_seconds":$start,"duration":3600}}"""
            } else {
                if (request.method == HttpMethod.Delete) calls += "close $path"
                "{}"
            }
            respond(payload, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val app = ApplicationController(clock.scope, fixture.store, playbackPlatform = ClientPlatform.Web).apply {
            connection = RemoteConnection("https://watch.example", fixture.store, client, browserMode = true)
            leaseOpener = PlaybackLeaseOpener { remote, candidate, profile, gateway, position, stage ->
                remote.openPlayback(candidate, profile, buildJsonObject {
                    put("platform", "web"); put("can_play_direct", false)
                }, gateway, position, torrents = null, stage = stage)
            }
            mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile", sourceTitle = movie,
                sources = listOf(source, other), preferences = PreferencesSnapshot())
        }
        fun current() = assertNotNull(app.state.value.playback)
    }

    private fun browser(test: Browser.() -> Unit) {
        val browser = Browser()
        try { browser.test() } finally { browser.fixture.close(browser.app) }
    }

    @Test fun aRefusedPlaylistBeforeTheFirstFrameReopensTheChosenSourceAtItsResumePoint() = browser {
        clock.act { app.playSource(source) }
        val refused = current()
        clock.act { assertNotNull(refused.retryWithVideoConversion).invoke() }
        assertEquals(listOf("open lease-1", "close /api/playback/lease-1", "open lease-2"), calls.snapshot())
        val (original, replacement) = requests.snapshot()
        assertNull(original["conversion"])
        assertNotEquals(original["request_id"], replacement["request_id"])
        assertEquals(original["client"], replacement["client"])
        assertEquals(JsonPrimitive("chosen"), replacement["stream_id"])
        assertEquals(JsonPrimitive("video"), replacement["conversion"])
        assertEquals(JsonPrimitive(true), replacement["force_gateway"])
        assertEquals(JsonPrimitive(false), replacement["resume"])
        assertEquals(JsonPrimitive(115.0), replacement["position"])
        assertEquals(115_000L, current().titlePositionMillis)
        assertEquals("profile", current().profileId)
        assertEquals(movie, app.state.value.sourceTitle)
        assertNull(app.state.value.playbackFailure)
        assertTrue(app.state.value.failedOpens.isEmpty())
        assertNull(current().retryWithVideoConversion)
    }
}
