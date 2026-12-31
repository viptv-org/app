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

    private inner class Browser(platform: ClientPlatform) {
        val fixture = LocalSetupFixture()
        val clock = fixture.clock
        val requests = EngineRequests<JsonObject>()
        val calls = EngineRequests<String>()
        var tracks = ""
        var videoMode = "copy"
        var deliveryMode = "remux"
        var format = "hls"
        var live = false
        var cast = false
        private val client = clock.server { request ->
            val path = request.url.encodedPath
            val payload = if (path == "/api/playback" && request.method == HttpMethod.Post) {
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                requests += body
                val id = "lease-${requests.size}"
                calls += "open $id"
                val start = if (body.getValue("resume").jsonPrimitive.boolean) 115.0 else body.getValue("position").jsonPrimitive.double
                val mode = if ("conversion" in body) "encode" else videoMode
                """{"id":"$id","status":"ready","delivery":{"kind":"gateway","url":"https://media.example/media/$id/token/index.m3u8",
                    "format":"$format","mode":"$deliveryMode","video_mode":"$mode","audio_mode":"copy","live":$live,
                    "position":0,"timeline_offset_seconds":$start,"duration":3600$tracks}}"""
            } else {
                if (request.method == HttpMethod.Delete) calls += "close $path"
                "{}"
            }
            respond(payload, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val app = ApplicationController(clock.scope, fixture.store, playbackPlatform = platform).apply {
            connection = RemoteConnection("https://watch.example", fixture.store, client, browserMode = true)
            leaseOpener = PlaybackLeaseOpener { remote, candidate, profile, gateway, position, stage ->
                remote.openPlayback(candidate, profile, buildJsonObject {
                    put("platform", "web"); put("can_play_direct", false)
                    if (this@Browser.cast) put("kind", "cast_receiver")
                }, gateway, position, torrents = null, stage = stage)
            }
            mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile", sourceTitle = movie,
                sources = listOf(source, other), preferences = PreferencesSnapshot())
        }
        fun current() = assertNotNull(app.state.value.playback)
    }

    private fun browser(platform: ClientPlatform = ClientPlatform.Web, test: Browser.() -> Unit) {
        val browser = Browser(platform)
        try { browser.test() } finally { browser.fixture.close(browser.app) }
    }

    @Test fun onlyManagedBrowserHlsWithCopiedVideoCanRequestConversion() {
        for (platform in ClientPlatform.entries.filterNot { it == ClientPlatform.Web }) browser(platform) {
            clock.act { app.playSource(source) }
            assertNull(current().retryWithVideoConversion, platform.wire)
        }
        browser {
            fun checkEligibility(allowed: Boolean, why: String) {
                clock.act { app.openSource(source, forceGateway = false) }
                assertEquals(allowed, current().retryWithVideoConversion != null, why)
            }
            live = true
            checkEligibility(false, "live")
            live = false
            cast = true
            checkEligibility(false, "casting")
            cast = false
            format = "mp4"
            checkEligibility(false, "MP4")
            format = "hls"
            for (mode in listOf("encode", "none", "")) {
                videoMode = mode
                checkEligibility(false, "video_mode=$mode")
            }
            videoMode = "copy"
            deliveryMode = "direct"
            checkEligibility(false, "provider passthrough")
            deliveryMode = "transcode"
            checkEligibility(true, "audio encoded with video copied")
        }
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

    @Test fun aLateRefusalKeepsTheEpisodeTitleTimePauseAndInspectedInputTracks() = browser {
        val episode = movie.copy(identity = MediaIdentity("series:2:7", "series", emptyList(), EpisodeCoordinates("aired", 2, 7)))
        tracks = ""","selected_audio":{"input_index":3,"output_audio_ordinal":0,"language":"jpn"},
            "audio_tracks":[{"input_index":3,"selected":true}],
            "selected_subtitle":{"input_index":7,"output_index":0,"output_stream_index":0,"language":"eng"},
            "subtitle_tracks":[{"input_index":7,"selected":true,"supported":true}]"""
        clock.act {
            app.updateState { it.copy(sourceTitle = episode) }
            app.playSource(source)
        }
        val refused = current()
        clock.act {
            refused.reportTimingTracks(PlaybackTracks(subtitles = listOf(PlaybackTrack(0, "Subtitles", true, "en"))))
            app.observePlaybackFor(refused, PlayerFact.Presentation(PresentationProof.BrowserCompositorPresented))
            app.observePlaybackFor(refused, refused.mediaProgress(4_193, 3_600_000))
            app.setPlaybackPaused(true)
            assertNotNull(refused.retryWithVideoConversion).invoke()
        }
        val posted = requests.snapshot().last()
        assertEquals(JsonPrimitive(119.193), posted["position"])
        assertEquals(JsonPrimitive(3), posted["audio_track"])
        assertEquals(JsonPrimitive(7), posted["subtitle_track"])
        assertEquals(119_193L, current().titlePositionMillis)
        assertTrue(app.state.value.paused)
        assertEquals(episode, app.state.value.sourceTitle)
        assertEquals(source, app.state.value.playingSource)
        assertNull(app.state.value.fallbackNotice)
    }
}
