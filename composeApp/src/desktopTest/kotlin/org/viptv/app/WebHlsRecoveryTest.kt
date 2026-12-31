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
import kotlin.time.Duration.Companion.seconds

class WebHlsRecoveryTest {
    private val source = SourceCandidate("chosen", "addon:1", "Chosen")
    private val other = SourceCandidate("other", "addon:2", "Other")
    private val movie = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "addon:1", title = "Movie", badges = emptyList())
    private val series = movie.copy(identity = MediaIdentity("series", "series", emptyList()))
    private fun episode(number: Long) = series.copy(identity = MediaIdentity("episode-$number", "series", emptyList(),
        EpisodeCoordinates("aired", 1, number)), parent_identity = series.identity, direct_play = true)
    private enum class Conversion { Encode, Refuse, Starting, Copy }
    private val inspectedTracks = ""","selected_audio":{"input_index":3,"output_audio_ordinal":0,"language":"jpn"},
        "audio_tracks":[{"input_index":3,"selected":true}],
        "selected_subtitle":{"input_index":7,"output_index":0,"output_stream_index":0,"language":"eng"},
        "subtitle_tracks":[{"input_index":7,"selected":true,"supported":true}]"""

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
        var copyOffset: Double? = null
        var conversion = Conversion.Encode
        var lostLease: HttpStatusCode? = null
        var expiredGrant = false
        var discoveredFingerprint = ""
        private val client = clock.server { request ->
            val path = request.url.encodedPath
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            if (path == "/api/playback/lease-2/heartbeat") lostLease?.let { status ->
                val code = if (status == HttpStatusCode.Gone) "playback_expired" else "playback_not_found"
                return@server respond("""{"error":"Expired","error_code":"$code"}""", status, json)
            }
            if (path == "/api/streams") return@server respond(
                """{"done":true,"streams":[{"id":"fresh","name":"Chosen","source_addon_id":"addon:1","source_fingerprint":"$discoveredFingerprint"}]}""", headers = json)
            if (path.endsWith("/source-ranking")) return@server respond(
                """{"streams":[{"id":"fresh"}],"best_match_id":"fresh","best_match_ids":["fresh"]}""", headers = json)
            val payload = if (path == "/api/playback" && request.method == HttpMethod.Post) {
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                requests += body
                val id = "lease-${requests.size}"
                calls += "open $id"
                if (expiredGrant && body["stream_id"] == JsonPrimitive("chosen"))
                    return@server respond("""{"error":"Expired","error_code":"source_not_found"}""", HttpStatusCode.NotFound, json)
                val start = when {
                    "conversion" !in body && copyOffset != null -> copyOffset
                    body.getValue("resume").jsonPrimitive.boolean -> 115.0
                    else -> body.getValue("position").jsonPrimitive.double
                }
                val mode = if ("conversion" !in body) videoMode else when (conversion) {
                    Conversion.Encode -> "encode"
                    Conversion.Copy -> "copy"
                    Conversion.Refuse -> return@server respond("""{"error":"Unsupported","error_code":"delivery_unsupported"}""", HttpStatusCode.NotAcceptable, json)
                    Conversion.Starting -> return@server respond("""{"id":"$id","status":"starting"}""", headers = json)
                }
                """{"id":"$id","status":"ready","delivery":{"kind":"gateway","url":"https://media.example/media/$id/token/index.m3u8",
                    "format":"$format","mode":"$deliveryMode","video_mode":"$mode","audio_mode":"copy","live":$live,
                    "position":0,"timeline_offset_seconds":$start,"duration":3600$tracks}}"""
            } else if (request.method == HttpMethod.Get && path == "/api/playback/lease-${requests.size}") {
                """{"id":"lease-${requests.size}","status":"starting"}"""
            } else {
                if (request.method == HttpMethod.Delete) calls += "close $path"
                "{}"
            }
            respond(payload, headers = json)
        }
        val app = ApplicationController(clock.scope, fixture.store, playbackPlatform = platform).apply {
            connection = RemoteConnection("https://watch.example", fixture.store, client, browserMode = true)
            capability = { DeviceCapability() }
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
        fun switchEpisode(refuseOutgoing: Boolean = false, convertPrevious: Boolean = false): PlaybackInput {
            clock.act {
                app.updateState { it.copy(sourceTitle = episode(1)) }
                app.playSource(source)
            }
            if (convertPrevious) clock.act { assertNotNull(current().retryWithVideoConversion).invoke() }
            val previous = current()
            clock.act {
                app.observePlaybackFor(previous, PlayerFact.Presentation(PresentationProof.BrowserCompositorPresented))
                app.observePlaybackFor(previous, previous.mediaProgress(36_500, 3_600_000))
                app.setPlaybackPaused(true)
                app.updateState { it.copy(detail = DetailSnapshot(series, episodes = listOf(episode(1), episode(2)))) }
                app.choosePlayerEpisode(episode(2))
                if (refuseOutgoing) assertNotNull(previous.retryWithVideoConversion).invoke()
            }
            assertEquals(episode(2), app.state.value.sourceTitle)
            assertEquals(if (convertPrevious) "lease-3" else "lease-2", current().id)
            assertEquals(EpisodeSwitchPhase.Starting, app.episodeSwitch.value?.phase)
            return previous
        }
        fun playBestMatch() = clock.act {
            val rows = listOf(source, other)
            app.startBestMatch(RankedSources(rows, interimSourceGroups(rows)), source)
        }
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
        tracks = inspectedTracks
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

    @Test fun beforeFirstFrameTheRequestedSeekSurvivesAnEarlierCopyKeyframe() = browser {
        copyOffset = 115.0
        clock.act { app.openSource(source, forceGateway = true, positionMillis = 119_193L, pausedAfterOpen = true) }
        val copy = current()
        assertEquals(115_000L, copy.titlePositionMillis)
        clock.act {
            app.observePlaybackFor(copy, copy.mediaProgress(0, 3_600_000))
            assertNotNull(copy.retryWithVideoConversion).invoke()
        }
        assertEquals(JsonPrimitive(119.193), requests.last().getValue("position"))
        assertEquals(JsonPrimitive(false), requests.last().getValue("resume"))
        assertEquals(119_193L, current().titlePositionMillis)
        assertTrue(app.state.value.paused)
    }

    @Test fun aRefusedOrTimedOutConversionGoesBackToOrdinaryBestMatchFallback() {
        for (failure in listOf(Conversion.Refuse, Conversion.Starting)) browser {
            conversion = failure
            playBestMatch()
            clock.act { assertNotNull(current().retryWithVideoConversion).invoke() }
            clock.until("next source after $failure", 65.seconds) { app.state.value.playback?.id == "lease-3" }
            assertEquals(other, app.state.value.playingSource)
            assertEquals(listOf("chosen", "chosen", "other"), requests.map { it.getValue("stream_id").jsonPrimitive.content })
            assertEquals(listOf(null, JsonPrimitive("video"), null), requests.map { it["conversion"] })
            if (failure == Conversion.Starting) assertTrue("close /api/playback/lease-2" in calls)
        }
    }

    @Test fun switchingOrClosingDuringConversionReleasesThePendingLeaseAndIgnoresOldErrors() {
        for (switch in listOf(true, false)) browser {
            conversion = Conversion.Starting
            clock.act { app.playSource(source) }
            val retry = assertNotNull(current().retryWithVideoConversion)
            clock.act { retry(); retry() }
            assertEquals(2, requests.size)
            clock.act { if (switch) app.playSource(other) else app.closePlayer() }
            clock.act { retry() }
            assertTrue("close /api/playback/lease-2" in calls)
            assertEquals(1, requests.count { "conversion" in it })
            if (switch) {
                assertEquals("lease-3", current().id)
                assertEquals(other, app.state.value.playingSource)
            } else assertNull(app.state.value.playback)
            assertNull(app.state.value.playbackFailure)
        }
    }

    @Test fun aServerThatReturnsAnotherCopyCannotCauseAConversionLoop() = browser {
        conversion = Conversion.Copy
        playBestMatch()
        val retry = assertNotNull(current().retryWithVideoConversion)
        clock.act { retry() }
        assertEquals(source, app.state.value.playingSource)
        assertNull(current().retryWithVideoConversion)
        clock.act { retry(); app.observePlaybackFor(current(), PlayerFact.Failed) }
        clock.until("ordinary fallback") { app.state.value.playback?.id == "lease-3" }
        assertEquals(other, app.state.value.playingSource)
        assertEquals(1, requests.count { "conversion" in it })
    }

    @Test fun anOutgoingRefusalCannotSupersedeTheEpisodeTheViewerJustPicked() = browser {
        switchEpisode(refuseOutgoing = true)
        assertTrue(requests.none { "conversion" in it })
        assertEquals("fresh", app.state.value.playingSource?.id)
    }

    @Test fun rollbackOfAnExpiredParkedLeaseKeepsTheConversion() = browser {
        switchEpisode(convertPrevious = true)
        clock.act {
            lostLease = HttpStatusCode.Gone
            app.observePlaybackFor(current(), PlayerFact.Failed)
        }
        assertEquals(episode(1), app.state.value.sourceTitle)
        assertEquals(JsonPrimitive("video"), requests.last()["conversion"])
        assertEquals(151_500L, current().titlePositionMillis)
        assertNull(current().retryWithVideoConversion)
    }

    @Test fun aNewGrantForADifferentReleaseCannotInheritTheConversion() = browser {
        clock.act { app.playSource(source) }
        clock.act { assertNotNull(current().retryWithVideoConversion).invoke() }
        clock.act {
            discoveredFingerprint = "unrelated"
            lostLease = HttpStatusCode.NotFound
            app.playbackInFront(true)
        }
        clock.until("loss of the original release") { app.state.value.screen == Screen.Sources || requests.size > 2 }
        assertEquals(2, requests.size)
        assertNull(app.state.value.playback)
    }

    @Test fun anExpiredGrantWhileReacquiringConvertedPlaybackIsRefreshedOnce() = browser {
        clock.act { app.playSource(source) }
        clock.act { assertNotNull(current().retryWithVideoConversion).invoke() }
        clock.act {
            expiredGrant = true
            lostLease = HttpStatusCode.Gone
            app.playbackInFront(true)
        }
        assertEquals(listOf("chosen", "chosen", "chosen", "fresh"), requests.map { it.getValue("stream_id").jsonPrimitive.content })
        assertEquals(JsonPrimitive("video"), requests.last()["conversion"])
        assertNull(current().retryWithVideoConversion)
    }

    @Test fun aLostConvertedLeaseKeepsItsDeliveryAndTracksEvenWhenTheStreamGrantChanges() {
        for (loss in listOf(HttpStatusCode.Gone, HttpStatusCode.NotFound)) browser {
            tracks = inspectedTracks
            clock.act { app.playSource(source) }
            clock.act { assertNotNull(current().retryWithVideoConversion).invoke() }
            val converted = current()
            clock.act {
                converted.reportTimingTracks(PlaybackTracks(subtitles = listOf(PlaybackTrack(0, "Subtitles", true, "en"))))
                app.observePlaybackFor(converted, PlayerFact.Presentation(PresentationProof.BrowserCompositorPresented))
                app.observePlaybackFor(converted, converted.mediaProgress(4_193, 3_600_000))
                app.setPlaybackPaused(true)
                lostLease = loss
                app.playbackInFront(true)
            }
            clock.until("replacement lease after $loss") { app.state.value.playback?.id == "lease-3" }
            val replacement = requests.last()
            assertEquals(JsonPrimitive(if (loss == HttpStatusCode.Gone) "chosen" else "fresh"), replacement["stream_id"])
            assertEquals(JsonPrimitive("video"), replacement["conversion"])
            assertEquals(JsonPrimitive(3), replacement["audio_track"])
            assertEquals(JsonPrimitive(7), replacement["subtitle_track"])
            assertEquals(JsonPrimitive(119.193), replacement["position"])
            assertNull(current().retryWithVideoConversion)
            assertTrue(app.state.value.paused)
        }
    }

    @Test fun leavingDuringAnEpisodeConversionReleasesBothEpisodesAndCancelsTheRequest() {
        for (close in listOf(true, false)) browser {
            switchEpisode()
            conversion = Conversion.Starting
            clock.act { assertNotNull(current().retryWithVideoConversion).invoke() }
            clock.act { if (close) app.closePlayer() else app.openSource(other, forceGateway = false) }
            assertNull(app.episodeSwitch.value)
            for (lease in 1..3) assertEquals(1, calls.count { it == "close /api/playback/lease-$lease" })
            if (close) assertNull(app.state.value.playback) else assertEquals("lease-4", current().id)
        }
    }

    @Test fun onlyTheConvertedEpisodesFirstPictureReleasesTheParkedLease() = browser {
        switchEpisode()
        val copy = current()
        clock.act { assertNotNull(copy.retryWithVideoConversion).invoke() }
        val converted = current()
        assertEquals("lease-3", converted.id)
        val frame = PlayerFact.Presentation(PresentationProof.BrowserCompositorPresented)
        clock.act { app.observePlaybackFor(copy, frame) }
        assertFalse("close /api/playback/lease-1" in calls)
        clock.act { app.observePlaybackFor(converted, frame) }
        assertEquals(1, calls.count { it == "close /api/playback/lease-1" })
        assertNull(app.episodeSwitch.value)
        assertEquals(episode(2), app.state.value.sourceTitle)
        assertSame(converted, current())
    }

    @Test fun aConversionBeforeTheNewEpisodePresentsKeepsTheOldOneAvailableForRollback() {
        for (result in listOf(Conversion.Refuse, Conversion.Starting, Conversion.Encode)) browser {
            val previous = switchEpisode()
            conversion = result
            clock.act { assertNotNull(current().retryWithVideoConversion).invoke() }
            assertTrue("close /api/playback/lease-2" in calls)
            assertFalse("close /api/playback/lease-1" in calls)
            if (result == Conversion.Starting) clock.act { app.cancelEpisodeSwitch() }
            if (result == Conversion.Encode) clock.act { app.observePlaybackFor(current(), PlayerFact.Failed) }
            assertSame(previous, current())
            assertEquals(episode(1), app.state.value.sourceTitle)
            assertEquals(151_500L, current().titlePositionMillis)
            assertTrue(app.state.value.paused)
            assertNull(app.state.value.fallbackNotice)
            if (result != Conversion.Refuse) assertTrue("close /api/playback/lease-3" in calls)
        }
    }

}
