package org.viptv.app.cast

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*
import org.viptv.app.EngineRequests
import org.viptv.app.GlobalBack
import org.viptv.app.connection.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class CastSourceSwitchTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val movie = Card(MediaIdentity("tt0111161", "movie", emptyList()), provider_id = "library", title = "A Movie", badges = emptyList())
    private val vod1 = SourceCandidate("vod-1", "addon:7", "1080p Primary")
    private val vod2 = SourceCandidate("vod-2", "addon:7", "720p Backup")
    private val liveCard = Card(MediaIdentity("ch-1", "live", emptyList()), provider_id = "m3u:1", title = "News One", badges = emptyList())
    private val liveChannel = LiveChannel("ch-1", "m3u:1", liveCard)
    private val livePage = LivePage(
        channels = listOf(liveChannel),
        groups = emptyList(),
        complete = true,
        availability = Availability.AVAILABLE,
        connections = listOf(IntegrationConnection("m3u:1", "m3u", "7", name = "IPTV", enabled = true, revision = 1, capabilities = emptyList())),
    )
    private val live1 = SourceCandidate("live-1", "m3u:1", "News 1080p")
    private val live2 = SourceCandidate("live-2", "m3u:1", "News 720p")

    private class FakeSender(initial: CastLink = CastLink.Connected(CastDevice("Living Room TV"))) : CastSender {
        override val link = MutableStateFlow(initial)
        override val events = MutableSharedFlow<CastEvent>(extraBufferCapacity = 32)
        val loads = mutableListOf<CastLoad>()
        val sent = mutableListOf<JsonObject>()
        override fun choose() {}
        override suspend fun load(load: CastLoad) { loads += load }
        override fun send(message: JsonObject) { sent += message }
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

    private inner class Fixture(
        private val scope: CoroutineScope,
        initialLink: CastLink = CastLink.Connected(CastDevice("Living Room TV")),
    ) {
        val playbacks = EngineRequests<JsonObject>()
        val deletes = EngineRequests<String>()
        val liveSourceRequests = EngineRequests<String>()
        var refuseSourceId: String? = null
        var refuseStatus: HttpStatusCode = HttpStatusCode.TooManyRequests
        var refuseCode: String? = null
        var refuseMessage: String = "Playback limit reached."
        private var castCount = 0
        private var localCount = 0

        private val vodStreamsJson =
            """[{"id":"vod-1","provider_id":"addon:7","label":"1080p Primary","name":"1080p Primary","quality":"1080p"},""" +
                """{"id":"vod-2","provider_id":"addon:7","label":"720p Backup","name":"720p Backup","quality":"720p"}]"""
        private val liveStreamsJson =
            """{"streams":[{"id":"live-1","provider_id":"m3u:1","label":"News 1080p","name":"News 1080p","quality":"1080p"},""" +
                """{"id":"live-2","provider_id":"m3u:1","label":"News 720p","name":"News 720p","quality":"720p"}]}"""

        private val client = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            fun json(text: String, status: HttpStatusCode = HttpStatusCode.OK) =
                respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))
            when {
                path == "/api/streams" && request.method == HttpMethod.Post -> json("""{"id":"job-1"}""")
                path == "/api/streams/job-1" && request.method == HttpMethod.Get ->
                    json("""{"done":true,"events":[{"source":"addon:7","streams":$vodStreamsJson}]}""")
                path.endsWith("/source-ranking") ->
                    json("""{"streams":$vodStreamsJson,"best_match_id":"vod-1"}""")
                path == "/api/profiles/2/live/ch-1/sources" -> {
                    liveSourceRequests += path
                    json(liveStreamsJson)
                }
                path == "/api/playback" && request.method == HttpMethod.Post -> {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    playbacks += body
                    val sourceId = body["source_id"]?.jsonPrimitive?.content ?: body["stream_id"]?.jsonPrimitive?.content
                    val isCast = body["client"]?.jsonObject?.get("kind")?.jsonPrimitive?.content == "cast_receiver"
                    if (isCast && refuseSourceId != null && sourceId == refuseSourceId) {
                        val codePart = refuseCode?.let { ""","code":"$it"""" }.orEmpty()
                        json("""{"error":"$refuseMessage"$codePart}""", refuseStatus)
                    } else if (isCast) {
                        val id = "cast-${++castCount}"
                        json("""{"id":"$id","status":"ready","renew_after_seconds":20,"cast_token":"tok-$id",""" +
                            """"delivery":{"kind":"gateway","url":"https://gw.example/media/v/$id/index.m3u8","format":"hls"}}""")
                    } else {
                        val id = "local-${++localCount}"
                        json("""{"id":"$id","status":"ready","renew_after_seconds":20,""" +
                            """"delivery":{"kind":"direct","url":"https://media.example/$id.mp4","position":0}}""")
                    }
                }
                request.method == HttpMethod.Delete -> {
                    deletes += path
                    json("{}")
                }
                else -> json("{}")
            }
        }) { configureTransport() }

        val remote = RemoteConnection("https://watch.example", store, client, browserMode = false)
        val controller = ApplicationController(scope, store)
        val sender = FakeSender(initialLink)

        init {
            controller.connection = remote
            controller.leaseOpener = PlaybackLeaseOpener { connection, candidate, profile, forceGateway, position, stage ->
                connection.openPlayback(
                    candidate,
                    profile,
                    buildJsonObject { put("platform", "browser"); put("can_play_direct", true) },
                    forceGateway,
                    position,
                    torrents = null,
                    stage = stage,
                )
            }
            controller.mutable.value = ApplicationState(
                screen = Screen.Details,
                detailReturnScreen = Screen.Home,
                sourceReturnScreen = Screen.Details,
                selectedProfile = "2",
                livePage = livePage,
                preferences = PreferencesSnapshot(preferences = ProfilePreferences()),
            )
        }

        suspend fun attachAndConnect() {
            controller.cast.attach(sender)
            if (sender.link.value is CastLink.Connected) {
                until("hello") { sender.sent.isNotEmpty() }
                sender.events.emit(CastEvent.Facts(defaultReceiverFacts))
                yield()
            }
        }

        fun close() {
            controller.job?.cancel()
            controller.releaseRemotePlayback()
            remote.close()
        }
    }

    private suspend fun until(what: String, condition: () -> Boolean) {
        try {
            withTimeout(5_000) { while (!condition()) delay(5) }
        } catch (_: TimeoutCancellationException) {
            fail("timed out waiting for $what")
        }
    }

    private fun JsonObject.sourceId(): String? =
        this["source_id"]?.jsonPrimitive?.content ?: this["stream_id"]?.jsonPrimitive?.content

    private fun JsonObject.isCastAdmission(): Boolean =
        this["client"]?.jsonObject?.get("kind")?.jsonPrimitive?.content == "cast_receiver" &&
            this["force_gateway"]?.jsonPrimitive?.boolean == true

    @Test fun vodCastSourceSwitchStaysInCastAndCastsChosenSource() = runBlocking<Unit> {
        val fx = Fixture(this)
        try {
            fx.attachAndConnect()
            fx.controller.mutable.value = fx.controller.state.value.copy(
                screen = Screen.Details,
                sourceTitle = movie,
                sources = listOf(vod1, vod2),
            )
            fx.controller.playSource(vod1)
            until("initial cast load") { fx.sender.loads.size == 1 }
            fx.sender.events.emit(CastEvent.Status(positionMillis = 420_000, durationMillis = 3_600_000, playing = true, volume = 1f, muted = false))
            fx.sender.events.emit(CastEvent.FirstFrame("cast-1"))
            until("playing on tv") { fx.controller.cast.state.value.session?.phase == CastPhase.Playing }

            fx.controller.cast.chooseAnotherSource()
            until("vod cast sources loaded") {
                fx.controller.state.value.let { it.screen == Screen.Sources && it.sourcesForCast && !it.findingSources && it.sources.size == 2 }
            }
            assertTrue(fx.controller.cast.state.value.expanded, "opening Streams keeps CastExpandedController expanded")
            assertEquals(1, fx.playbacks.snapshot().size, "opening Streams does not start playback before a pick")

            fx.controller.playSource(vod2)
            until("second cast load") { fx.sender.loads.size == 2 }

            assertTrue(fx.controller.cast.state.value.expanded, "selecting a source stays on CastExpandedController")
            assertFalse(fx.controller.state.value.sourcesForCast)
            assertEquals(Screen.Details, fx.controller.state.value.screen)
            assertNull(fx.controller.state.value.playback, "never starts local playback")
            assertEquals("vod-2", fx.controller.cast.state.value.session?.target?.source?.id)
            val admission = fx.playbacks.snapshot().last()
            assertTrue(admission.isCastAdmission())
            assertEquals("vod-2", admission.sourceId())
            assertEquals(420_000L, fx.sender.loads.last().positionMillis)
        } finally {
            fx.close()
            coroutineContext.cancelChildren()
        }
    }

    @Test fun liveCastSourceSwitchListsAllChannelSourcesWithoutAutoReplayingFirst() = runBlocking<Unit> {
        val fx = Fixture(this)
        try {
            fx.attachAndConnect()
            fx.controller.mutable.value = fx.controller.state.value.copy(
                screen = Screen.Live,
                sourceReturnScreen = Screen.Live,
                sourceTitle = liveCard,
                sources = listOf(live1, live2),
            )
            fx.controller.playSource(live1)
            until("initial live cast load") { fx.sender.loads.size == 1 }
            fx.sender.events.emit(CastEvent.FirstFrame("cast-1"))
            until("live playing on tv") { fx.controller.cast.state.value.session?.phase == CastPhase.Playing }
            assertEquals("ch-1", fx.controller.cast.state.value.session?.target?.channelId)

            val admissionsBefore = fx.playbacks.snapshot().size
            fx.controller.cast.chooseAnotherSource()
            until("all live sources listed") {
                fx.controller.state.value.let { it.screen == Screen.Sources && it.sourcesForCast && !it.findingSources && it.sources.size == 2 }
            }
            assertTrue(fx.controller.cast.state.value.expanded, "Live Streams keeps CastExpandedController expanded")
            assertEquals(listOf("live-1", "live-2"), fx.controller.state.value.sources.map { it.id })
            assertEquals(admissionsBefore, fx.playbacks.snapshot().size, "does not auto-replay source #1")
            assertEquals(1, fx.liveSourceRequests.snapshot().size)

            fx.controller.playSource(live2)
            until("second live cast load") { fx.sender.loads.size == 2 }

            assertTrue(fx.controller.cast.state.value.expanded)
            assertFalse(fx.controller.state.value.sourcesForCast)
            assertEquals(Screen.Live, fx.controller.state.value.screen)
            assertNull(fx.controller.state.value.playback)
            assertEquals("ch-1", fx.controller.cast.state.value.session?.target?.channelId)
            assertEquals("live-2", fx.controller.cast.state.value.session?.target?.source?.id)
            assertTrue(fx.sender.loads.last().live)
            val admission = fx.playbacks.snapshot().last()
            assertTrue(admission.isCastAdmission())
            assertEquals("live-2", admission.sourceId())
        } finally {
            fx.close()
            coroutineContext.cancelChildren()
        }
    }

    @Test fun liveCastSourceSwitchStillWorksWhenLivePageNoLongerListsChannel() = runBlocking<Unit> {
        val fx = Fixture(this)
        try {
            fx.attachAndConnect()
            fx.controller.mutable.value = fx.controller.state.value.copy(
                screen = Screen.Home,
                sourceTitle = liveCard,
                sources = listOf(live1, live2),
            )
            fx.controller.cast.cast(CastTarget(liveCard, live1, channelId = "ch-1", number = "101"))
            until("initial live cast load") { fx.sender.loads.size == 1 }
            fx.controller.mutable.value = fx.controller.state.value.copy(livePage = null)

            fx.controller.cast.chooseAnotherSource()
            until("live sources listed without livePage") {
                fx.controller.state.value.let { it.screen == Screen.Sources && it.sourcesForCast && !it.findingSources && it.sources.size == 2 }
            }
            fx.controller.playSource(live2)
            until("second live cast load") { fx.sender.loads.size == 2 }

            assertEquals("ch-1", fx.controller.cast.state.value.session?.target?.channelId)
            assertEquals("101", fx.controller.cast.state.value.session?.target?.number)
            assertEquals("live-2", fx.controller.cast.state.value.session?.target?.source?.id)
            assertNull(fx.controller.state.value.playback)
            assertEquals(Screen.Home, fx.controller.state.value.screen)
        } finally {
            fx.close()
            coroutineContext.cancelChildren()
        }
    }

    @Test fun castFromPlayerSwitchBeforeFirstFrameCastsToTvAndRetiresLocalPlayback() = runBlocking<Unit> {
        val fx = Fixture(this, initialLink = CastLink.Available)
        try {
            fx.attachAndConnect()
            fx.controller.mutable.value = fx.controller.state.value.copy(
                screen = Screen.Sources,
                sourceReturnScreen = Screen.Details,
                sourceTitle = movie,
                sources = listOf(vod1, vod2),
            )
            fx.controller.playSource(vod1)
            until("local player active") { fx.controller.state.value.let { it.screen == Screen.Player && it.playback != null } }

            fx.sender.link.value = CastLink.Connected(CastDevice("Living Room TV"))
            until("hello sent") { fx.sender.sent.isNotEmpty() }
            fx.sender.events.emit(CastEvent.Facts(defaultReceiverFacts))
            until("cast from player preparing") {
                fx.controller.cast.state.value.let { it.expanded && it.session?.phase == CastPhase.Preparing } && fx.sender.loads.size == 1
            }
            assertNotNull(fx.controller.state.value.playback, "local playback is still held prior to FirstFrame")

            fx.controller.cast.chooseAnotherSource()
            until("cast source picker open") {
                fx.controller.state.value.let { it.screen == Screen.Sources && it.sourcesForCast && !it.findingSources && it.sources.size == 2 }
            }
            assertTrue(fx.controller.cast.state.value.expanded)

            fx.controller.playSource(vod2)
            until("new source cast to tv") { fx.sender.loads.size == 2 }
            until("stale local lease closed") { fx.deletes.snapshot().contains("/api/playback/local-1") }

            assertNull(fx.controller.state.value.playback, "stale local playback is retired")
            assertNotEquals(Screen.Player, fx.controller.state.value.screen, "never falls back to Screen.Player")
            assertTrue(fx.controller.cast.state.value.expanded)
            assertEquals("vod-2", fx.controller.cast.state.value.session?.target?.source?.id)
            assertTrue(fx.playbacks.snapshot().last().isCastAdmission())
            assertEquals("vod-2", fx.playbacks.snapshot().last().sourceId())
        } finally {
            fx.close()
            coroutineContext.cancelChildren()
        }
    }

    @Test fun castFromPlayerSwitchAfterUnplayableCastsToTvInsteadOfLocalBrowser() = runBlocking<Unit> {
        val fx = Fixture(this, initialLink = CastLink.Available)
        try {
            fx.attachAndConnect()
            fx.controller.mutable.value = fx.controller.state.value.copy(
                screen = Screen.Sources,
                sourceReturnScreen = Screen.Details,
                sourceTitle = movie,
                sources = listOf(vod1, vod2),
            )
            fx.controller.playSource(vod1)
            until("local player active") { fx.controller.state.value.let { it.screen == Screen.Player && it.playback != null } }

            fx.sender.link.value = CastLink.Connected(CastDevice("Living Room TV"))
            until("hello sent") { fx.sender.sent.isNotEmpty() }
            fx.sender.events.emit(CastEvent.Facts(defaultReceiverFacts))
            until("initial cast load") { fx.sender.loads.size == 1 }
            fx.sender.events.emit(CastEvent.LoadFailed("cast-1"))
            until("unplayable phase") { fx.controller.cast.state.value.session?.phase == CastPhase.Unplayable }
            assertNotNull(fx.controller.state.value.playback, "local playback still held after Unplayable")

            fx.controller.cast.chooseAnotherSource()
            until("cast source picker open") {
                fx.controller.state.value.let { it.screen == Screen.Sources && it.sourcesForCast && !it.findingSources && it.sources.size == 2 }
            }
            fx.controller.playSource(vod2)
            until("replacement cast loaded") { fx.sender.loads.size == 2 }
            until("stale local lease deleted") { fx.deletes.snapshot().contains("/api/playback/local-1") }

            assertNull(fx.controller.state.value.playback)
            assertNotEquals(Screen.Player, fx.controller.state.value.screen)
            assertTrue(fx.controller.cast.state.value.expanded)
            assertEquals(CastPhase.Preparing, fx.controller.cast.state.value.session?.phase)
            assertEquals("vod-2", fx.controller.cast.state.value.session?.target?.source?.id)
            assertTrue(fx.playbacks.snapshot().last().isCastAdmission())
        } finally {
            fx.close()
            coroutineContext.cancelChildren()
        }
    }

    @Test fun castFromPlayerSwitchAfterRefusedCastsToTvInsteadOfLocalBrowser() = runBlocking<Unit> {
        val fx = Fixture(this, initialLink = CastLink.Available)
        try {
            fx.refuseSourceId = "vod-1"
            fx.attachAndConnect()
            fx.controller.mutable.value = fx.controller.state.value.copy(
                screen = Screen.Sources,
                sourceReturnScreen = Screen.Details,
                sourceTitle = movie,
                sources = listOf(vod1, vod2),
            )
            fx.controller.playSource(vod1)
            until("local player active") { fx.controller.state.value.let { it.screen == Screen.Player && it.playback != null } }

            fx.sender.link.value = CastLink.Connected(CastDevice("Living Room TV"))
            until("hello sent") { fx.sender.sent.isNotEmpty() }
            fx.sender.events.emit(CastEvent.Facts(defaultReceiverFacts))
            until("refused phase") { fx.controller.cast.state.value.session?.phase is CastPhase.Refused }
            assertNotNull(fx.controller.state.value.playback)

            fx.controller.cast.chooseAnotherSource()
            until("cast source picker open") {
                fx.controller.state.value.let { it.screen == Screen.Sources && it.sourcesForCast && !it.findingSources && it.sources.size == 2 }
            }
            fx.controller.playSource(vod2)
            until("replacement cast loaded") { fx.sender.loads.size == 1 }
            until("stale local lease deleted") { fx.deletes.snapshot().contains("/api/playback/local-1") }

            assertNull(fx.controller.state.value.playback)
            assertNotEquals(Screen.Player, fx.controller.state.value.screen)
            assertTrue(fx.controller.cast.state.value.expanded)
            assertEquals("vod-2", fx.controller.cast.state.value.session?.target?.source?.id)
            assertTrue(fx.playbacks.snapshot().last().isCastAdmission())
        } finally {
            fx.close()
            coroutineContext.cancelChildren()
        }
    }

    @Test fun castFromPlayerLiveSwitchAfterChannelFailedListsAllSourcesAndCastsToTv() = runBlocking<Unit> {
        val fx = Fixture(this, initialLink = CastLink.Available)
        try {
            fx.attachAndConnect()
            fx.controller.mutable.value = fx.controller.state.value.copy(
                screen = Screen.Live,
                sourceReturnScreen = Screen.Live,
            )
            fx.controller.playLive("ch-1")
            until("local live player active") { fx.controller.state.value.let { it.screen == Screen.Player && it.playback != null } }

            fx.sender.link.value = CastLink.Connected(CastDevice("Living Room TV"))
            until("hello sent") { fx.sender.sent.isNotEmpty() }
            fx.sender.events.emit(CastEvent.Facts(defaultReceiverFacts))
            until("initial live cast load") { fx.sender.loads.size == 1 }
            fx.sender.events.emit(CastEvent.LoadFailed("cast-1"))
            until("channel failed phase") { fx.controller.cast.state.value.session?.phase == CastPhase.ChannelFailed }
            assertNotNull(fx.controller.state.value.playback)

            fx.controller.cast.chooseAnotherSource()
            until("live sources listed") {
                fx.controller.state.value.let { it.screen == Screen.Sources && it.sourcesForCast && !it.findingSources && it.sources.size == 2 }
            }
            fx.controller.playSource(live2)
            until("second live cast load") { fx.sender.loads.size == 2 }
            until("stale local live lease deleted") { fx.deletes.snapshot().contains("/api/playback/local-1") }

            assertNull(fx.controller.state.value.playback)
            assertNotEquals(Screen.Player, fx.controller.state.value.screen)
            assertTrue(fx.controller.cast.state.value.expanded)
            assertEquals("ch-1", fx.controller.cast.state.value.session?.target?.channelId)
            assertEquals("live-2", fx.controller.cast.state.value.session?.target?.source?.id)
            assertTrue(fx.playbacks.snapshot().last().isCastAdmission())
            assertEquals("live-2", fx.playbacks.snapshot().last().sourceId())
        } finally {
            fx.close()
            coroutineContext.cancelChildren()
        }
    }

    @Test fun dismissingCastSourcePickerReturnsToExpandedCastWithoutLocalPlayback() = runBlocking<Unit> {
        val fx = Fixture(this)
        try {
            fx.attachAndConnect()
            fx.controller.mutable.value = fx.controller.state.value.copy(
                screen = Screen.Home,
                sourceReturnScreen = Screen.Home,
                sourceTitle = movie,
                sources = listOf(vod1, vod2),
            )
            fx.controller.playSource(vod1)
            until("initial cast load") { fx.sender.loads.size == 1 }

            fx.controller.cast.chooseAnotherSource()
            until("picker open") { fx.controller.state.value.let { it.screen == Screen.Sources && it.sourcesForCast } }
            fx.controller.backSources()
            assertEquals(Screen.Home, fx.controller.state.value.screen)
            assertFalse(fx.controller.state.value.sourcesForCast)
            assertTrue(fx.controller.cast.state.value.expanded, "backSources keeps CastExpandedController expanded")
            assertNull(fx.controller.state.value.playback)

            fx.controller.cast.chooseAnotherSource()
            until("picker reopened for navigateBack") { fx.controller.state.value.let { it.screen == Screen.Sources && it.sourcesForCast } }
            fx.controller.navigateBack()
            assertEquals(Screen.Home, fx.controller.state.value.screen)
            assertFalse(fx.controller.state.value.sourcesForCast)
            assertTrue(fx.controller.cast.state.value.expanded, "navigateBack closes only the picker, not Cast")

            fx.controller.cast.chooseAnotherSource()
            until("picker reopened for navigateSystemBack") { fx.controller.state.value.let { it.screen == Screen.Sources && it.sourcesForCast } }
            fx.controller.navigateSystemBack()
            assertEquals(Screen.Home, fx.controller.state.value.screen)
            assertFalse(fx.controller.state.value.sourcesForCast)
            assertTrue(fx.controller.cast.state.value.expanded, "navigateSystemBack closes only the picker, not Cast")

            val globalBack = GlobalBack(fx.controller)
            fx.controller.cast.chooseAnotherSource()
            until("picker reopened for GlobalBack") { fx.controller.state.value.let { it.screen == Screen.Sources && it.sourcesForCast } }
            globalBack.back()
            assertEquals(Screen.Home, fx.controller.state.value.screen)
            assertFalse(fx.controller.state.value.sourcesForCast)
            assertTrue(fx.controller.cast.state.value.expanded, "GlobalBack closes only the picker, not Cast")
            assertEquals(1, fx.playbacks.snapshot().size, "dismissing never starts local playback")
        } finally {
            fx.close()
            coroutineContext.cancelChildren()
        }
    }

    @Test fun disconnectWhileCastPickerOpenNeverFallsBackToLocalAndPlayHereTransfersLocally() = runBlocking<Unit> {
        val fx = Fixture(this)
        try {
            fx.attachAndConnect()
            fx.controller.mutable.value = fx.controller.state.value.copy(
                screen = Screen.Details,
                sourceTitle = movie,
                sources = listOf(vod1, vod2),
            )
            fx.controller.playSource(vod1)
            until("initial cast load") { fx.sender.loads.size == 1 }
            fx.sender.events.emit(CastEvent.Status(positionMillis = 180_000, durationMillis = 3_600_000, playing = true, volume = 1f, muted = false))
            fx.sender.events.emit(CastEvent.FirstFrame("cast-1"))
            until("playing on tv") { fx.controller.cast.state.value.session?.phase == CastPhase.Playing }

            fx.controller.cast.chooseAnotherSource()
            until("picker open") {
                fx.controller.state.value.let { it.screen == Screen.Sources && it.sourcesForCast && !it.findingSources && it.sources.size == 2 }
            }
            fx.sender.link.value = CastLink.Available
            until("cast disconnected") { fx.controller.cast.state.value.session?.phase == CastPhase.Disconnected }

            fx.controller.playSource(vod2)
            assertFalse(fx.controller.state.value.sourcesForCast)
            assertTrue(fx.controller.cast.state.value.expanded)
            assertNull(fx.controller.state.value.playback, "picking while disconnected never silently starts local playback")
            assertEquals(1, fx.playbacks.snapshot().size)

            fx.controller.cast.playHere()
            until("explicit play here opens local player") { fx.controller.state.value.let { it.screen == Screen.Player && it.playback != null } }
            assertNull(fx.controller.cast.state.value.session)
            assertFalse(fx.controller.cast.state.value.expanded)
            assertFalse(fx.playbacks.snapshot().last().isCastAdmission())
            assertEquals(180_000L, fx.playbacks.snapshot().last()["position"]?.jsonPrimitive?.double?.times(1000)?.toLong())
        } finally {
            fx.close()
            coroutineContext.cancelChildren()
        }
    }
}
