package org.viptv.app

import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

class DesktopLocalPlaybackRecoveryTest {
    private val source = SourceCandidate("first", "addon:1", "First", delivery = "direct")
    private val alternate = source.copy(id = "alternate", provider_id = "addon:2")

    private class Server(fixture: LocalSetupFixture, val source: SourceCandidate, val alternate: SourceCandidate, val live: Boolean) {
        val admissions = EngineRequests<JsonObject>()
        val releases = EngineRequests<String>()
        var refused = false
        var expired = false
        private val client = fixture.clock.server { request ->
            val path = request.url.encodedPath
            val headers = headersOf(HttpHeaders.ContentType, "application/json")
            when {
                path == "/api/playback" && request.method == HttpMethod.Post -> {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    admissions += body
                    if (refused) respond(
                        """{"error_code":"delivery_unsupported","error":"This source cannot be played locally."}""",
                        HttpStatusCode.NotAcceptable, headers,
                    ) else {
                        val position = body.getValue("position")
                        respond("""{"id":"lease-${admissions.size}","status":"ready","renew_after_seconds":1,
                            "delivery":{"kind":"direct","url":"https://media.example/original.m3u8","format":"hls",
                            "live":$live,"position":$position,"duration":600.0,"required_audio_index":1,
                            "headers":{"Authorization":"Bearer fixture"}}}""", headers = headers)
                    }
                }
                path.endsWith("/heartbeat") && expired -> {
                    expired = false
                    respond("""{"error_code":"playback_expired","error":"Playback expired."}""", HttpStatusCode.Gone, headers)
                }
                path.startsWith("/api/playback/") && request.method == HttpMethod.Delete -> {
                    releases += path
                    respond("{}", headers = headers)
                }
                path.endsWith("/segments") -> respond("""{"segments":[]}""", headers = headers)
                else -> respond("{}", headers = headers)
            }
        }
        val app = fixture.controller().apply {
            connection = RemoteConnection("https://watch.example", fixture.store, client, browserMode = false)
            capability = { DeviceCapability() }
            clockMillis = { fixture.clock.now.inWholeMilliseconds }
            livePlaybackChannel = "channel".takeIf { live }
            liveAutoFailover = live
            mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile",
                sourceTitle = Card(MediaIdentity("title", if (live) "channel" else "movie", emptyList()),
                    provider_id = "addon:1", title = "Title", badges = emptyList()),
                sources = listOf(source, alternate), preferences = PreferencesSnapshot())
        }

        fun assertOnlyOriginalLocalSource() {
            assertTrue(admissions.isNotEmpty())
            admissions.forEach { body ->
                assertEquals(JsonPrimitive(source.id), body["stream_id"])
                assertEquals(JsonPrimitive(false), body["force_gateway"])
                assertEquals(JsonPrimitive("desktop"), body.getValue("client").jsonObject["platform"])
                assertNull(body["audio_track"])
                assertNull(body["subtitle_track"])
            }
        }
    }

    @Test fun playerRetryKeepsTheSourceAndAbsolutePositionAfterAFailedOpen() {
        val fixture = LocalSetupFixture()
        val server = Server(fixture, source, alternate, live = false)
        val app = server.app
        val clock = fixture.clock
        try {
            clock.act { app.playSource(source) }
            val input = assertNotNull(app.state.value.playback)
            clock.act {
                app.observePlaybackFor(input, PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted))
                app.observePlaybackFor(input, PlayerFact.Progress(48_000, 600_000))
                app.observePlaybackFor(input, PlayerFact.Failed)
            }
            assertEquals(PlaybackFailure.Failed, app.state.value.playbackFailure)

            server.refused = true
            clock.act { app.retrySource(source) }
            assertEquals(PlaybackFailure.Failed, app.state.value.playbackFailure)
            assertNull(app.state.value.playback)

            server.refused = false
            clock.act { app.retrySource(source) }
            assertEquals(listOf(0.0, 48.0, 48.0), server.admissions.map { it.getValue("position").jsonPrimitive.double })
            val reopened = assertNotNull(app.state.value.playback)
            assertEquals(48_000L, reopened.positionMillis)
            assertEquals(1, reopened.requiredAudioIndex)
            assertEquals("Bearer fixture", reopened.headers["Authorization"])
            assertNull(reopened.remoteSeek)
            server.assertOnlyOriginalLocalSource()
        } finally {
            fixture.close(app)
        }
    }

    @Test fun failingLiveSourceDoesNotSwitchProviderOrForceGatewayDuringReconnect() {
        val fixture = LocalSetupFixture()
        val server = Server(fixture, source, alternate, live = true)
        val app = server.app
        val clock = fixture.clock
        try {
            clock.act { app.openSource(source, forceGateway = false) }
            val input = assertNotNull(app.state.value.playback)
            server.refused = true
            clock.act { app.observePlaybackFor(input, PlayerFact.Failed) }
            clock.until("local playback failure", timeout = 6.seconds) { app.state.value.playbackFailure != null }
            assertEquals(source.id, app.state.value.playingSource?.id)
            assertFalse(app.state.value.liveReconnecting)
            assertEquals(2, server.admissions.size)
            assertEquals(listOf("/api/playback/lease-1"), server.releases.filter { it == "/api/playback/lease-1" })
            server.assertOnlyOriginalLocalSource()
        } finally {
            fixture.close(app)
        }
    }
}
