package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class NativeTorrentGatewayFallbackTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val title = Card(MediaIdentity("movie", "tt1727587", emptyList()), provider_id = "addon", title = "Sintel", badges = emptyList())
    private val torrent = SourceCandidate("sintel", "addon:1", "Sintel 1080p", delivery = "torrent")
    private val facts = buildJsonObject { put("platform", "android"); put("can_play_direct", true) }

    private data class GatewayStart(val placeMillis: Long, val leftToTheServer: Boolean)

    private class Server {
        val requests = mutableListOf<String>()
        val failures = mutableListOf<JsonObject>()
        var gatewayFails = false
        var gatewayStart: GatewayStart? = null

        fun answersAt(asked: JsonObject): Double =
            if (asked.getValue("resume").jsonPrimitive.boolean) SAVED / 1000.0 else asked.getValue("position").jsonPrimitive.double
    }

    private class Torrents(var acquireFails: Boolean, private val server: Server = Server()) : LocalTorrents {
        var acquired = 0
        var leaseLost = false
        override val capability = buildJsonObject { put("version", 2); put("network_policy", NATIVE_TORRENT_POLICY) }
        override suspend fun negotiate(remote: RemoteConnection) = true
        override suspend fun acquire(remote: RemoteConnection, id: String, request: JsonObject, stage: (String) -> Unit): LocalTorrentPlayback {
            acquired++
            if (acquireFails) throw RemoteFailure(502, "This torrent could not be played on this device.", code = NATIVE_TORRENT_FAILURE, detail = "bridge:InvalidInput")
            return object : LocalTorrentPlayback {
                override val mediaUrl = "http://127.0.0.1:40123/media/$id"
                override val positionSeconds = server.answersAt(request)
                override suspend fun renew(stats: JsonObject?) { if (leaseLost) throw RemoteFailure(410, "This playback has ended.") }
                override suspend fun firstFrame() = Unit
                override suspend fun close() = Unit
            }
        }
    }

    private class Observed(val failures: MutableList<PlaybackFailure?> = mutableListOf())

    private fun TestScope.controller(server: Server, torrents: Torrents, observed: Observed = Observed()): ApplicationController {
        var opens = 0
        val client = HttpClient(MockEngine) {
            engine {
                dispatcher = StandardTestDispatcher(testScheduler)
                addHandler { request ->
                    val path = request.url.encodedPath
                    fun json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
                        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
                    when {
                        path == "/api/playback" && request.method == HttpMethod.Post -> {
                            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                            val gateway = body.getValue("force_gateway").jsonPrimitive.boolean
                            val native = body.getValue("client").jsonObject["native_torrent"] != null
                            server.requests += if (gateway) "open:gateway" else if (native) "open:native" else "open:direct"
                            if (gateway && server.gatewayFails)
                                return@addHandler json("""{"error":"delivery_unsupported"}""", HttpStatusCode.BadGateway)
                            opens++
                            val position = server.answersAt(body)
                            if (gateway) server.gatewayStart = GatewayStart((position * 1000).toLong(), body.getValue("resume").jsonPrimitive.boolean)
                            val delivery = when {
                                gateway -> """{"kind":"gateway","url":"https://media.example/sintel-$opens.mp4","format":"mp4","position":$position}"""
                                native -> """{"kind":"native_torrent","position":$position}"""
                                else -> """{"kind":"direct","url":"https://media.example/sintel-$opens.mp4","position":$position}"""
                            }
                            json("""{"id":"lease-$opens","status":"ready","renew_after_seconds":20,"delivery":$delivery}""")
                        }
                        path.startsWith("/api/playback/") && request.method == HttpMethod.Delete -> {
                            server.requests += "close:${path.removePrefix("/api/playback/")}"
                            json("{}")
                        }
                        path == PLAYBACK_FAILURES_PATH -> {
                            server.failures += Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                            json("{}")
                        }
                        path == "/api/streams" ->
                            json("""{"done":true,"streams":[{"id":"next","source_addon_id":"addon:1","name":"1080p","quality_height":1080,"delivery":"torrent"}]}""")
                        path.endsWith("/source-ranking") -> json("""{"streams":[{"id":"next"}],"best_match_id":"next","best_match_ids":["next"],
                            "best_match_fully_matches":true,"automatic_source_ids":["next"]}""")
                        else -> json("{}")
                    }
                }
            }
            configureTransport()
        }
        val controller = ApplicationController(backgroundScope, store)
        controller.connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        controller.clockMillis = { testScheduler.currentTime }
        controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
            connection.openPlayback(candidate, profile, facts, forceGateway, position, torrents = torrents, stage = stage)
        }
        controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile", sources = listOf(torrent),
            sourceTitle = title, preferences = PreferencesSnapshot())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.state.collect { observed.failures += it.playbackFailure }
        }
        return controller
    }

    @Test fun aNativeOpenFailureReopensTheSameSourceThroughTheGatewayOnce() = runTest {
        val server = Server()
        val torrents = Torrents(acquireFails = true)
        val observed = Observed()
        val controller = controller(server, torrents, observed)
        controller.playSource(torrent); runCurrent()
        assertEquals(listOf("open:native", "close:lease-1", "open:gateway"), server.requests)
        assertEquals(1, torrents.acquired)
        val input = assertNotNull(controller.state.value.playback)
        assertTrue(input.uri.endsWith("sintel-2.mp4"))
        assertFalse(input.localTorrent)
        assertTrue(observed.failures.all { it == null }, "No failure is shown across the fallback")
        val report = server.failures.single()
        assertEquals("open_failed", report.getValue("cause").jsonPrimitive.content)
        assertEquals(NATIVE_TORRENT_FAILURE, report.getValue("operation").jsonPrimitive.content)
        assertEquals("bridge:InvalidInput", report.getValue("detail").jsonPrimitive.content)
        controller.closePlayer()
    }

    @Test fun aNativeStreamThatFailsBeforeItsFirstFrameReopensThroughTheGateway() = runTest {
        val server = Server()
        val torrents = Torrents(acquireFails = false)
        val controller = controller(server, torrents)
        controller.playSource(torrent); runCurrent()
        val native = assertNotNull(controller.state.value.playback)
        assertTrue(native.localTorrent)
        controller.observePlaybackFor(native, PlayerFact.Failed); runCurrent()
        assertEquals(listOf("open:native", "close:lease-1", "open:gateway"), server.requests)
        assertFalse(assertNotNull(controller.state.value.playback).localTorrent)
        assertNull(controller.state.value.playbackFailure)
        controller.closePlayer()
    }

    @Test fun aGatewayRetryThatAlsoFailsShowsTheFailureWithoutAnotherRetry() = runTest {
        val server = Server().apply { gatewayFails = true }
        val torrents = Torrents(acquireFails = true)
        val controller = controller(server, torrents)
        controller.playSource(torrent); runCurrent()
        assertEquals(listOf("open:native", "close:lease-1", "open:gateway"), server.requests)
        assertEquals(PlaybackFailure.Failed, controller.state.value.playbackFailure)
        controller.closePlayer()
    }

    @Test fun aNativeStreamThatFailsAfterItsFirstFrameIsNotReopened() = runTest {
        val server = Server()
        val torrents = Torrents(acquireFails = false)
        val controller = controller(server, torrents)
        controller.playSource(torrent); runCurrent()
        val native = assertNotNull(controller.state.value.playback)
        controller.observePlaybackFor(native, PlayerFact.Presentation(PresentationProof.NativeRendererPresented))
        controller.observePlaybackFor(native, PlayerFact.Status("Playing")); runCurrent()
        controller.observePlaybackFor(native, PlayerFact.Failed); runCurrent()
        assertEquals(listOf("open:native"), server.requests)
        controller.closePlayer()
    }

    private enum class Asked(val placeMillis: Long?) {
        WhereItWasLeft(null),
        FromTheBeginning(0),
        BestMatchFromTheBeginning(0),
        AnotherSource(LATER),
        TheSameSourceAgain(LATER),
        TheNextEpisode(null),
    }

    private fun ApplicationController.plays(input: PlaybackInput, positionMillis: Long) {
        observePlaybackFor(input, PlayerFact.Presentation(PresentationProof.NativeRendererPresented))
        observePlaybackFor(input, PlayerFact.Status("Playing"))
        observePlaybackFor(input, PlayerFact.Progress(positionMillis, LENGTH))
    }

    private fun TestScope.playing(controller: ApplicationController): PlaybackInput {
        runCurrent()
        return assertNotNull(controller.state.value.playback)
    }

    private fun gatewayStarts(opens: Boolean): Map<Asked, GatewayStart?> = Asked.entries.associateWith { asked ->
        val server = Server()
        runTest {
            val torrents = Torrents(acquireFails = false, server)
            val controller = controller(server, torrents)
            controller.capability = { DeviceCapability() }
            val preferences = ProfilePreferences(source_selection = "best", remembered_source_reuse = false)
            controller.updateState { it.copy(sourceTitle = first, preferences = PreferencesSnapshot(preferences = preferences))
                .withSourceList(first, rows = listOf(torrent, direct), complete = true) }
            val before = when (asked) {
                Asked.AnotherSource, Asked.TheNextEpisode -> direct
                Asked.TheSameSourceAgain -> torrent
                else -> null
            }
            if (before != null) {
                controller.playSource(before)
                val input = playing(controller)
                controller.plays(input, LATER)
                if (asked == Asked.TheSameSourceAgain) controller.observePlaybackFor(input, PlayerFact.Failed)
                runCurrent()
            }
            assertNull(server.gatewayStart, "$asked")
            torrents.acquireFails = !opens
            when (asked) {
                Asked.WhereItWasLeft -> controller.playSource(torrent)
                Asked.FromTheBeginning -> { controller.updateState { it.copy(sourcesStartOver = true) }; controller.playSource(torrent) }
                Asked.BestMatchFromTheBeginning ->
                    controller.startBestMatch(RankedSources(listOf(torrent), interimSourceGroups(listOf(torrent))), torrent, startOver = true)
                Asked.AnotherSource, Asked.TheSameSourceAgain -> { controller.chooseAnotherSource(); controller.pickPlayerSource(torrent) }
                Asked.TheNextEpisode -> {
                    controller.updateState { it.copy(nextEpisode = second, nextEpisodeStatus = ContinuationStatus.NEXT) }
                    controller.playEpisode(second)
                    advanceTimeBy(BEST_MATCH_CAP_MILLIS)
                }
            }
            if (opens) {
                val native = playing(controller)
                assertTrue(native.localTorrent, "$asked")
                controller.observePlaybackFor(native, PlayerFact.Failed)
            }
            val gateway = playing(controller)
            assertFalse(gateway.localTorrent, "$asked")
            assertEquals(server.gatewayStart?.placeMillis, gateway.positionMillis, "$asked")
            controller.closePlayer()
        }
        server.gatewayStart
    }

    private val wanted = Asked.entries.associateWith { GatewayStart(it.placeMillis ?: SAVED, leftToTheServer = it.placeMillis == null) }

    @Test fun theGatewayStartsWhereATorrentThatCouldNotOpenWasAskedFor() = assertEquals(wanted, gatewayStarts(opens = false))

    @Test fun theGatewayStartsWhereATorrentThatShowedNothingWasAskedFor() = assertEquals(wanted, gatewayStarts(opens = true))

    @Test fun aTorrentOpenedAgainAfterItsLeaseWasLostTakesItsPlaceToTheGateway() = runTest {
        val server = Server()
        val torrents = Torrents(acquireFails = false, server)
        val controller = controller(server, torrents)
        controller.playSource(torrent)
        val lost = playing(controller)
        controller.plays(lost, LATER)
        torrents.leaseLost = true
        advanceTimeBy(21_000)
        torrents.leaseLost = false
        val again = playing(controller)
        assertNotSame(lost, again)
        assertEquals(LATER, again.positionMillis)
        controller.observePlaybackFor(again, PlayerFact.Failed); runCurrent()
        assertEquals(GatewayStart(LATER, leftToTheServer = false), server.gatewayStart)
        controller.closePlayer()
    }

    @Test fun aSkipBeforeTheFirstPictureGoesAlongToTheGateway() = runTest {
        val server = Server()
        val controller = controller(server, Torrents(acquireFails = false, server))
        controller.playSource(torrent)
        val native = playing(controller)
        native.place.sought(LATER, chosen = true)
        controller.observePlaybackFor(native, PlayerFact.Failed); runCurrent()
        assertEquals(GatewayStart(LATER, leftToTheServer = false), server.gatewayStart)
        controller.closePlayer()
    }

    private companion object {
        const val SAVED = 720_000L
        const val LATER = 1_500_000L
        const val LENGTH = 2_400_000L
        val direct = SourceCandidate("direct", "addon:1", "Sintel 720p", delivery = "direct")
        val show = MediaIdentity("show", "series", emptyList())
        val first = episode(1)
        val second = episode(2)

        fun episode(number: Long) = Card(MediaIdentity("show:1:$number", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, number)),
            provider_id = "addon", title = "Episode $number", badges = emptyList(), parent_identity = show)
    }
}
