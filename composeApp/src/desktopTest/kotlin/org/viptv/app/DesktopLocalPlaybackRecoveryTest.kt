package org.viptv.app

import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.player.PlaybackTrack
import org.viptv.app.player.PlaybackTracks
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

class DesktopLocalPlaybackRecoveryTest {
    private val source = SourceCandidate("first", "addon:1", "First", delivery = "direct")
    private val alternate = source.copy(id = "alternate", provider_id = "addon:2")

    private class Server(fixture: LocalSetupFixture, val source: SourceCandidate, alternate: SourceCandidate, val live: Boolean,
        torrents: LocalTorrents? = null) {
        val admissions = EngineRequests<JsonObject>()
        val releases = EngineRequests<String>()
        var refused = false
        var expired = false
        var gatewaySourceId: String? = null
        private val client = fixture.clock.server { request ->
            val path = request.url.encodedPath
            val headers = headersOf(HttpHeaders.ContentType, "application/json")
            when {
                path == "/api/playback" && request.method == HttpMethod.Post -> {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    admissions += body
                    if (body["stream_id"]?.jsonPrimitive?.content == gatewaySourceId) {
                        respond("""{"id":"unexpected-gateway","status":"ready","delivery":{"kind":"gateway",
                            "url":"https://gw.example/stream.m3u8"}}""", headers = headers)
                    } else if (refused) respond(
                        """{"error_code":"delivery_unsupported","error":"This source cannot be played locally."}""",
                        HttpStatusCode.NotAcceptable, headers,
                    ) else if (body.getValue("client").jsonObject["native_torrent"] != null) {
                        respond("""{"id":"lease-${admissions.size}","status":"ready","delivery":{"kind":"native_torrent","grant":{}}}""",
                            headers = headers)
                    } else {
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
            if (torrents != null) leaseOpener = PlaybackLeaseOpener { remote, candidate, profile, forceGateway, position, stage ->
                remote.openPlayback(candidate, profile, forceGateway = forceGateway, positionMillis = position, torrents = torrents,
                    capability = { DeviceCapability() }, stage = stage)
            }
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

    @Test fun bestMatchContinuesToTheNextLocalSourceWhenAnAlternativeOffersAGateway() {
        val fixture = LocalSetupFixture()
        val server = Server(fixture, source, alternate, live = false).apply { gatewaySourceId = alternate.id }
        val app = server.app
        val clock = fixture.clock
        val finalSource = source.copy(id = "final", provider_id = "addon:3")
        val rows = listOf(source, alternate, finalSource)
        try {
            clock.act {
                app.updateState { it.copy(sources = rows) }
                app.startBestMatch(RankedSources(rows, interimSourceGroups(rows)), source)
            }
            val first = assertNotNull(app.state.value.playback)
            clock.act { app.observePlaybackFor(first, PlayerFact.Undecodable) }
            assertEquals(alternate.id, app.state.value.fallbackNotice?.next?.id)
            clock.until("the final ranked source opens locally") {
                app.state.value.playingSource?.id == finalSource.id && app.state.value.playback?.id == "lease-3"
            }
            assertEquals(rows.map { it.id }, server.admissions.map { it.getValue("stream_id").jsonPrimitive.content })
            assertTrue(server.admissions.all { it["force_gateway"] == JsonPrimitive(false) })
            assertTrue("/api/playback/unexpected-gateway" in server.releases)
            assertFalse(assertNotNull(app.remotePlayback).gateway)
        } finally {
            fixture.close(app)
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

    @Test fun rejectedLeaseReacquisitionKeepsTheLocalRetryAndSettingsReturnUsesNoNewLease() {
        val fixture = LocalSetupFixture()
        val server = Server(fixture, source, alternate, live = false)
        val app = server.app
        val clock = fixture.clock
        try {
            clock.act {
                app.mutable.value = app.state.value.withPreferences(PreferencesSnapshot(preferences = ProfilePreferences(preferred_audio_language = "en")))
                app.playSource(source)
            }
            val input = assertNotNull(app.state.value.playback)
            val confirmed = PlaybackTrack(1, "English", selected = true, language = "en")
            clock.act {
                val tracks = PlaybackTracks(audio = listOf(confirmed))
                input.reportTimingTracks(tracks)
                app.observePlaybackFor(input, PlayerFact.Tracks(tracks))
                app.observePlaybackFor(input, PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted))
                app.observePlaybackFor(input, PlayerFact.Progress(72_000, 600_000))
                app.setPlaybackPaused(true)
                app.openPlayerSettings()
                app.mutable.value = app.state.value.withPreferences(PreferencesSnapshot(preferences = ProfilePreferences(preferred_audio_language = "ja")))
                app.navigateBack()
            }
            assertEquals(1, server.admissions.size)
            assertTrue(app.state.value.paused)
            assertSame(input, app.state.value.playback)
            assertEquals(72_000L, input.positionMillis)
            assertEquals("ja", app.state.value.preferences?.preferences?.preferred_audio_language)
            assertEquals("en", input.preferences.preferred_audio_language)
            assertEquals(confirmed, input.lastTimingTracks.audio.single())
            assertNull(input.remoteSeek)

            server.expired = true
            server.refused = true
            clock.until("retry after lease expiry", timeout = 3.seconds) { app.state.value.playbackFailure != null }
            assertEquals(Screen.Player, app.state.value.screen)
            assertEquals(source.id, app.state.value.playingSource?.id)
            server.refused = false
            clock.act { app.retrySource(source) }
            assertEquals(listOf(0.0, 72.0, 72.0), server.admissions.map { it.getValue("position").jsonPrimitive.double })
            assertTrue(app.state.value.paused)
            assertEquals("ja", app.state.value.playback?.preferences?.preferred_audio_language)
            server.assertOnlyOriginalLocalSource()
        } finally {
            fixture.close(app)
        }
    }

    @Test fun aSessionThatEndsBehindTheFailurePageWaitsForTryAgain() {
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
            server.expired = true
            clock.pass(60.seconds)
            assertFalse(server.expired)
            assertEquals(1, server.admissions.size)
            assertEquals(PlaybackFailure.Failed, app.state.value.playbackFailure)

            clock.act { app.retrySource(source) }
            assertEquals(listOf(0.0, 48.0), server.admissions.map { it.getValue("position").jsonPrimitive.double })
            assertNull(app.state.value.playbackFailure)
            server.assertOnlyOriginalLocalSource()
        } finally {
            fixture.close(app)
        }
    }

    @Test fun nativeTorrentAcquisitionFailureClosesTheLeaseWithoutOpeningAGateway() {
        val fixture = LocalSetupFixture()
        val torrents = object : LocalTorrents {
            override val capability = buildJsonObject { put("version", 2); put("network_policy", NATIVE_TORRENT_POLICY) }
            override suspend fun negotiate(remote: RemoteConnection) = true
            override suspend fun acquire(remote: RemoteConnection, id: String, request: JsonObject, stage: (String) -> Unit): LocalTorrentPlayback =
                throw RemoteFailure(502, "This torrent could not be played on this device.", code = NATIVE_TORRENT_FAILURE)
        }
        val torrent = source.copy(delivery = "torrent")
        val server = Server(fixture, torrent, alternate, live = false, torrents = torrents)
        try {
            fixture.clock.act { server.app.playSource(torrent) }
            assertEquals(PlaybackFailure.Failed, server.app.state.value.playbackFailure)
            assertNull(server.app.state.value.playback)
            assertNotNull(server.admissions.single().getValue("client").jsonObject["native_torrent"])
            assertEquals(listOf("/api/playback/lease-1"), server.releases)
            server.assertOnlyOriginalLocalSource()
        } finally {
            fixture.close(server.app)
        }
    }
}
