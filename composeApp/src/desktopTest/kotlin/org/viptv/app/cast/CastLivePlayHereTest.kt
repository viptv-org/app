package org.viptv.app.cast

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.viptv.app.EngineRequests
import org.viptv.app.connection.*
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CastLivePlayHereTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val ch1Card = Card(MediaIdentity("ch1", "live", emptyList()), provider_id = "iptv", title = "News One", badges = emptyList())
    private val ch2Card = Card(MediaIdentity("ch2", "live", emptyList()), provider_id = "iptv", title = "News Two", badges = emptyList())
    private val livePage = LivePage(
        channels = listOf(LiveChannel("ch1", "iptv", ch1Card), LiveChannel("ch2", "iptv", ch2Card)),
        groups = emptyList(), complete = true, availability = Availability.AVAILABLE,
        connections = listOf(IntegrationConnection("iptv", "m3u", "7", name = "IPTV", enabled = true, revision = 1, capabilities = emptyList())),
    )
    private val film = Card(MediaIdentity("film", "movie", emptyList()), provider_id = "addon:7", title = "A Film", badges = emptyList())
    private val episode = Card(MediaIdentity("series:1:1", "series", emptyList(), EpisodeCoordinates("aired", 1, 1)),
        provider_id = "addon:7", title = "Episode 1", badges = emptyList(), parent_identity = MediaIdentity("series", "series", emptyList()))
    private val filmSource = SourceCandidate("film-1", "addon:7", "1080p Film")
    private val episodeSource = SourceCandidate("episode-1", "addon:7", "1080p Film")
    private val android = buildJsonObject { put("platform", "android"); put("can_play_direct", true) }

    private class Server {
        val liveSources = EngineRequests<String>()
        val filmSearches = EngineRequests<String>()
        val opens = EngineRequests<String>()
        val failedOpens = EngineRequests<String>()
        var expired = false
        var emptyLiveSources = false
        var heartbeat: (String) -> HttpStatusCode = { HttpStatusCode.OK }

        private fun granted(base: String) = if (expired) "$base#2" else base
        private val knownIds = setOf("live-1", "live-2", "live-1#2", "live-2#2", "film-1", "film-2", "film-2#2", "episode-1", "episode-2", "episode-2#2")
        private val staleIds = setOf("live-1", "live-2", "film-1", "episode-1")

        private fun isExpired(id: String) = expired && id in staleIds

        private fun liveStreams(channel: String): String = when (channel) {
            "ch1" -> """{"streams":[{"id":"${granted("live-1")}","provider_id":"m3u:1","label":"News One"}]}"""
            "ch2" -> if (emptyLiveSources) """{"streams":[]}"""
                    else """{"streams":[{"id":"${granted("live-2")}","provider_id":"m3u:2","label":"News Two"}]}"""
            else -> """{"streams":[]}"""
        }

        suspend fun answer(scope: MockRequestHandleScope, request: HttpRequestData): HttpResponseData = with(scope) {
            val path = request.url.encodedPath
            fun json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
                respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
            val sent = (request.body as? TextContent)?.text.orEmpty()
            when {
                path.matches(Regex("/api/profiles/[^/]+/live/[^/]+/sources")) -> {
                    val channel = path.substringAfterLast("/live/").substringBefore("/sources")
                    liveSources += channel
                    json(liveStreams(channel))
                }
                path == "/api/streams" && request.method == HttpMethod.Post -> {
                    val kind = Json.parseToJsonElement(sent).jsonObject["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    filmSearches += kind
                    if (kind == "live" || kind == "channel") json("""{"error":"This title has no sources."}""", HttpStatusCode.BadRequest)
                    else json("""{"done":true,"streams":[{"id":"${granted(if (kind == "series") "episode-2" else "film-2")}","source_addon_id":"addon:7","name":"1080p Film"}]}""")
                }
                path.endsWith("/source-ranking") -> {
                    val ids = Json.parseToJsonElement(sent).jsonObject.getValue("ids").jsonArray.map { it.jsonPrimitive.content }
                    val best = ids.first()
                    json("""{"streams":[${ids.joinToString(",") { """{"id":"$it"}""" }}],"best_match_id":"$best"}""")
                }
                path == "/api/playback" && request.method == HttpMethod.Post -> {
                    val body = Json.parseToJsonElement(sent).jsonObject
                    val stream = body["stream_id"]?.jsonPrimitive?.contentOrNull ?: body["source_id"]?.jsonPrimitive?.contentOrNull
                        ?: error("no stream id in $sent")
                    if (stream !in knownIds || isExpired(stream)) {
                        failedOpens += stream
                        json("""{"error":"This source or playback session is unavailable in your account. Refresh the sources.","error_code":"source_not_found"}""", HttpStatusCode.NotFound)
                    } else {
                        opens += stream
                        val n = opens.size
                        json("""{"id":"lease-$n","status":"ready","renew_after_seconds":20,"cast_token":"tok-$n",""" +
                            """"delivery":{"kind":"direct","url":"https://media.example/$stream-$n.m3u8","format":"hls","live":${stream.startsWith("live")},"position":0}}""")
                    }
                }
                path.endsWith("/heartbeat") -> {
                    val lease = path.removePrefix("/api/playback/").removeSuffix("/heartbeat")
                    val status = heartbeat(lease)
                    json(if (status == HttpStatusCode.OK) "{}" else """{"error":"Playback ended.","error_code":"playback_expired"}""", status)
                }
                request.method == HttpMethod.Delete -> json("{}")
                path.endsWith("/progress") -> json("{}")
                else -> json("{}")
            }
        }
    }

    private class Sender : CastSender {
        override val link = MutableStateFlow<CastLink>(CastLink.Available)
        override val events = MutableSharedFlow<CastEvent>(extraBufferCapacity = 32)
        override suspend fun load(load: CastLoad) = Unit
        override fun choose() {}
        override fun send(message: JsonObject) {}
        override fun play() {}
        override fun pause() {}
        override fun seek(positionMillis: Long) {}
        override fun volume(level: Float) {}
        override fun mute(muted: Boolean) {}
        override fun tracks(active: List<Long>) {}
        override fun unload() {}
        override fun end() {}
        override fun leave() {}
        override fun reconnect() {}
    }

    private inner class Room(private val test: TestScope, val server: Server, connect: Boolean) {
        val sender = Sender()
        private val client = HttpClient(MockEngine) {
            engine { dispatcher = StandardTestDispatcher(test.testScheduler); addHandler { server.answer(this, it) } }
            configureTransport()
        }
        private val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(test.backgroundScope, store, playbackPlatform = ClientPlatform.Web)

        init {
            controller.connection = remote
            controller.capability = { DeviceCapability() }
            controller.sourceMemory = SourceMemoryBook(EmptySourceMemoryStore)
            controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
                connection.openPlayback(candidate, profile, android, forceGateway, position, torrents = null, stage = stage)
            }
            controller.mutable.value = ApplicationState(screen = Screen.Live, sourceReturnScreen = Screen.Live, selectedProfile = "2",
                livePage = livePage, preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")))
            controller.cast.attach(sender)
            test.runCurrent()
            if (connect) {
                sender.link.value = CastLink.Connected(CastDevice("Living Room TV"))
                test.runCurrent()
                sender.events.tryEmit(CastEvent.Facts(defaultReceiverFacts))
                settle()
            }
        }

        val state get() = controller.state.value
        val session get() = controller.cast.state.value.session

        fun settle() { repeat(12) { test.advanceTimeBy(100); test.runCurrent() } }

        fun castChannelOne() {
            controller.playLive("ch1")
            settle()
            assertNotNull(session)
            assertEquals("ch1", session?.target?.channelId)
        }

        fun tvChangesChannel() {
            assertTrue(sender.events.tryEmit(CastEvent.ChannelStep(1)))
            settle()
            assertEquals("ch2", session?.target?.channelId)
            assertEquals("live-2", session?.target?.source?.id)
        }

        fun listsSources(title: Card, source: SourceCandidate) {
            controller.mutable.value = state.copy(screen = Screen.Sources, sourceReturnScreen = Screen.Details, sourceTitle = title)
                .withSourceList(title, rows = listOf(source), complete = true)
        }

        fun current() = test.runCurrent()
        fun advance(millis: Long) { test.advanceTimeBy(millis); test.runCurrent() }

        fun close() {
            controller.job?.cancel()
            controller.releaseRemotePlayback()
            remote.close()
        }
    }

    private fun liveTest(connect: Boolean = true, story: Room.() -> Unit) = runTest {
        val room = Room(this, Server(), connect)
        try { room.story() } finally { room.close() }
    }

    @Test fun anExpiredSourceOfTheChannelIsFoundAgainThroughTheLiveRoute() = liveTest {
        castChannelOne()
        tvChangesChannel()
        server.expired = true
        controller.cast.playHere()
        settle()
        val input = assertNotNull(state.playback, "Playing here opens the channel: ${state.error}")
        assertTrue(input.live)
        assertEquals("ch2", state.sourceTitle?.identity?.id)
        assertEquals("ch2", controller.livePlaybackChannel)
        assertEquals("ch2", controller.liveSurf.playing?.id)
        assertEquals("live-2#2", state.playingSource?.id)
        assertEquals(listOf("live-1", "live-2", "live-2#2"), server.opens.snapshot())
        assertEquals(listOf("live-2"), server.failedOpens.snapshot())
        assertEquals(listOf("ch1", "ch2", "ch2"), server.liveSources.snapshot())
        assertEquals(emptyList(), server.filmSearches.snapshot(), "the film search never sees a channel")
    }

    @Test fun aChannelChangedOnTheTvIsTheOnePlayHerePlays() = liveTest {
        castChannelOne()
        tvChangesChannel()
        controller.cast.playHere()
        settle()
        val input = assertNotNull(state.playback)
        assertTrue(input.live)
        assertEquals("ch2", state.sourceTitle?.identity?.id)
        assertEquals("ch2", controller.livePlaybackChannel)
        assertEquals("ch2", controller.liveSurf.playing?.id)
        assertEquals("live-2", state.playingSource?.id)
        assertEquals(listOf("live-1", "live-2", "live-2"), server.opens.snapshot())
        assertEquals(emptyList(), server.filmSearches.snapshot())
    }

    @Test fun tryAgainAfterAFailedPlayHereFindsTheChannelAgain() = liveTest {
        castChannelOne()
        tvChangesChannel()
        server.expired = true
        server.emptyLiveSources = true
        controller.cast.playHere()
        settle()
        assertNull(state.playback)
        assertEquals(PlaybackFailure.Failed, state.playbackFailure)
        assertNotNull(state.openFailure)
        assertEquals("ch2", controller.livePlaybackChannel)
        assertEquals(listOf("live-2"), server.failedOpens.snapshot())
        assertEquals(emptyList(), server.filmSearches.snapshot())

        server.emptyLiveSources = false
        sender.link.value = CastLink.Available
        settle()
        controller.retrySource(assertNotNull(state.playingSource))
        settle()
        val input = assertNotNull(state.playback, "Try again opens the channel: ${state.error}")
        assertTrue(input.live)
        assertEquals("live-2#2", state.playingSource?.id)
        assertEquals("ch2", state.sourceTitle?.identity?.id)
        assertEquals("ch2", controller.livePlaybackChannel)
        assertEquals(emptyList(), server.filmSearches.snapshot())
    }

    @Test fun aLostPlaybackAfterPlayHereReopensTheChannelsStream() = liveTest {
        castChannelOne()
        tvChangesChannel()
        controller.cast.playHere()
        settle()
        val input = assertNotNull(state.playback)
        assertEquals("lease-3", input.id)
        assertEquals("ch2", controller.livePlaybackChannel)
        controller.observePlaybackFor(input, PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted))
        current()

        controller.suspendPlayback()
        controller.appForeground(false)
        current()
        advance(5 * 60_000)
        server.heartbeat = { lease -> if (lease == "lease-3") HttpStatusCode.Gone else HttpStatusCode.OK }
        controller.resumePlayback()
        controller.appForeground(true)
        settle()

        assertNotEquals("lease-3", state.playback?.id)
        assertEquals("live-2", state.playingSource?.id)
        assertEquals("ch2", state.sourceTitle?.identity?.id)
        assertEquals("ch2", controller.livePlaybackChannel)
        assertEquals(listOf("ch1", "ch2", "ch2"), server.liveSources.snapshot())
        assertEquals(listOf("live-1", "live-2", "live-2", "live-2"), server.opens.snapshot())
    }

    @Test fun filmsAndEpisodesStillFindAnExpiredSourceThroughTheFilmSearch() = liveTest(connect = false) {
        server.expired = true
        listsSources(film, filmSource)
        controller.playSource(filmSource)
        settle()
        assertNotNull(state.playback, "the film plays: ${state.error}")
        assertEquals("film-2#2", state.playingSource?.id)
        assertNull(controller.livePlaybackChannel)
        assertEquals(listOf("movie"), server.filmSearches.snapshot())
        assertEquals(emptyList(), server.liveSources.snapshot())

        controller.closePlayer()
        settle()
        listsSources(episode, episodeSource)
        controller.playSource(episodeSource)
        settle()
        assertNotNull(state.playback, "the episode plays: ${state.error}")
        assertEquals("episode-2#2", state.playingSource?.id)
        assertNull(controller.livePlaybackChannel)
        assertEquals(listOf("movie", "series"), server.filmSearches.snapshot())
        assertEquals(emptyList(), server.liveSources.snapshot())
    }
}
