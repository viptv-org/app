package org.viptv.app.cast

import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*
import org.viptv.app.*
import org.viptv.app.connection.*
import org.viptv.app.downloads.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

class CastPlaceTest {
    private enum class Output { Hls, Mp4 }

    private class Server(val output: Output, val length: Long?) {
        val saved = mapOf("show:1:1" to SAVED, "show:1:2" to SAVED_NEXT)
        val writes = EngineRequests<Pair<String, Long>>()
        val admissions = EngineRequests<String>()
        private val starts = MutableStateFlow(emptyMap<String, Long>())

        fun startOf(playback: String) = starts.value.getValue(playback)
        fun lastSaved() = writes.lastOrNull()?.let { (title, place) -> title to place.clock() }
        fun savedFor(source: String) = saved.getValue(if (source.startsWith("two")) "show:1:2" else "show:1:1")

        fun answer(scope: MockRequestHandleScope, request: HttpRequestData): HttpResponseData = with(scope) {
            val sent = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
            val path = request.url.encodedPath
            val body = when {
                path == "/api/playback" && request.method == HttpMethod.Post -> admit(Json.parseToJsonElement(sent).jsonObject)
                path == "/api/profiles/12/progress" && request.method == HttpMethod.Put -> {
                    val record = Json.parseToJsonElement(sent).jsonObject.getValue("record").jsonObject
                    writes += record.getValue("identity").jsonObject.getValue("id").jsonPrimitive.content to record.getValue("position_millis").jsonPrimitive.long
                    "{}"
                }
                path == "/api/segments" -> """{"segments":[]}"""
                else -> "{}"
            }
            respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }

        private fun admit(request: JsonObject): String {
            val source = request.getValue("stream_id").jsonPrimitive.content
            val place = if (request.getValue("resume").jsonPrimitive.boolean) savedFor(source)
                else (request.getValue("position").jsonPrimitive.double * 1000).toLong()
            admissions += source
            val id = "cast-${admissions.size}"
            starts.value += id to if (output == Output.Hls) place else 0L
            val (position, offset) = if (output == Output.Hls) 0L to place else place to 0L
            val file = if (output == Output.Hls) "index.m3u8" else "film.mp4"
            val duration = length?.let { ""","duration":${it / 1000.0}""" }.orEmpty()
            return """{"id":"$id","status":"ready","renew_after_seconds":20,"cast_token":"tok-$id","delivery":{"kind":"gateway",
                "url":"https://gw.example/media/v/$id/$file","format":"${output.name.lowercase()}","position":${position / 1000.0},
                "timeline_offset_seconds":${offset / 1000.0}$duration}}"""
        }
    }

    private class Television(private val server: Server) : CastSender {
        override val link = MutableStateFlow<CastLink>(CastLink.Available)
        override val events = MutableSharedFlow<CastEvent>(extraBufferCapacity = 64)
        val loaded = MutableStateFlow<CastLoad?>(null)
        var accepting: CompletableDeferred<Unit>? = null
        private val media = MutableStateFlow(0L)
        private val start get() = loaded.value?.let { server.startOf(it.playbackId) } ?: 0L
        val place get() = start + media.value

        fun reports(millis: Long?, playing: Boolean) {
            events.tryEmit(CastEvent.Status(millis, null, playing, volume = 1f, muted = false))
        }

        private fun report() {
            events.tryEmit(CastEvent.Status(media.value, LENGTH - start, playing = true, volume = 1f, muted = false))
        }

        fun plays(millis: Long) {
            loaded.value?.let { events.tryEmit(CastEvent.FirstFrame(it.playbackId)) }
            report()
            media.value += millis
            report()
        }

        override suspend fun load(load: CastLoad) {
            accepting?.await()
            loaded.value = load
            media.value = (load.positionMillis ?: 0L).coerceIn(0, LENGTH - start)
        }

        override fun seek(positionMillis: Long) { media.value = positionMillis.coerceIn(0, LENGTH - start) }
        override fun choose() {}
        override fun send(message: JsonObject) {}
        override fun play() {}
        override fun pause() {}
        override fun volume(level: Float) {}
        override fun mute(muted: Boolean) {}
        override fun tracks(active: List<Long>) {}
        override fun unload() {}
        override fun end() {}
        override fun leave() {}
        override fun reconnect() {}
    }

    private class Room(val clock: ControllerClock, output: Output, defaultReceiver: Boolean, length: Long?, downloaded: Boolean) {
        val server = Server(output, length)
        val tv = Television(server)
        val opened = EngineRequests<Pair<String, Long?>>()
        var phoneGateway = false
        private val files = MemoryDownloadFiles().apply {
            if (!downloaded) return@apply
            write(download.fileName, ByteArray(10))
            writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(download))))
        }
        private val client = clock.server { request -> server.answer(this, request) }
        private val phone = ApplicationController(clock.scope, object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }, downloads = DownloadEngine(files, client, MutableStateFlow(DownloadNetwork.Unmetered), clock.scope, clock = ::now, retryDelays = listOf(10), saveDelayMillis = 10),
            playbackPlatform = ClientPlatform.AndroidPhone, freshness = Freshness(clock.timeSource)).also { phone ->
            phone.clockMillis = ::now
            phone.capability = { DeviceCapability() }
            phone.connection = RemoteConnection("https://watch.example", object : RemoteSessionStore {
                override suspend fun read(): SavedRemoteSession? = null
                override suspend fun save(session: SavedRemoteSession) = Unit
                override suspend fun clear() = Unit
            }, client, browserMode = false)
            phone.leaseOpener = PlaybackLeaseOpener { remote, source, profile, _, position, _ ->
                opened += source.id to position
                val place = position ?: server.savedFor(source.id)
                RemotePlaybackLease(PlaybackInput("phone-${opened.size}", "https://cdn.test/stream", positionMillis = if (phoneGateway) 0 else place,
                    timelineOffsetMillis = if (phoneGateway) place else 0, profileId = profile, durationMillis = length), 3_600, remote, gateway = phoneGateway)
            }
            phone.mutable.value = ApplicationState(screen = Screen.Details, sourceReturnScreen = Screen.Details, selectedProfile = "12",
                sourceTitle = first, detail = detail, sources = listOf(one, another), preferences = PreferencesSnapshot())
            phone.cast.attach(tv, defaultReceiver)
        }
        val state get() = phone.state.value
        val session get() = phone.cast.state.value.session

        private fun now() = FakeDownloads.NOW + clock.now.inWholeMilliseconds

        fun does(action: ApplicationController.() -> Unit) = clock.act { phone.action() }

        fun opens(action: ApplicationController.() -> Unit): PlaybackInput {
            val before = state.playback
            does(action)
            clock.until("the player on the phone") { state.playback != null && state.playback !== before }
            return state.playback!!
        }

        fun lists(card: Card, vararg rows: SourceCandidate) =
            does { updateState { it.copy(screen = Screen.Sources, sourceTitle = card, sources = rows.toList()) } }

        fun streams(card: Card = first, source: SourceCandidate = one): PlaybackInput {
            lists(card, source, another)
            return opens { playSource(source) }
        }

        fun reaches(place: Long) = does {
            val input = state.value.playback!!
            observePlaybackFor(input, PlayerFact.Presentation(PresentationProof.NativeRendererPresented))
            observePlaybackFor(input, PlayerFact.Status("Playing"))
            for (at in listOf(place - 1_000, place)) observePlaybackFor(input, PlayerFact.Progress(at, server.length))
        }

        fun connects() {
            clock.act { tv.link.value = CastLink.Connected(CastDevice("Living Room TV")) }
            clock.act { tv.events.tryEmit(CastEvent.Facts(defaultReceiverFacts)) }
            clock.pass(1.seconds)
        }

        fun loses() = clock.act { tv.link.value = CastLink.Available }

        fun tvPlays(millis: Long) {
            clock.act { tv.plays(millis) }
            clock.settle()
        }

        fun tvReached(place: Long) {
            lists(first, one, another)
            does { playSource(one) }
            clock.pass(1.seconds)
            tvPlays(place - tv.place)
        }
    }

    private class Start(val name: String, val place: Long, val title: Card = first, val length: Long? = LENGTH, val downloaded: Boolean = false, val run: Room.() -> Unit)

    private val starts = listOf(
        Start("the player, playing", AT) { streams(); reaches(AT); connects() },
        Start("the player, paused", AT) { streams(); reaches(AT); does { pausePlayback() }; connects() },
        Start("the player, during a skip", SOUGHT) {
            streams(); reaches(AT)
            does { state.value.playback!!.place.sought(SOUGHT, chosen = true) }
            connects()
        },
        Start("the player, before its first picture", SAVED) { streams(); connects() },
        Start("the player on server output", AT) { phoneGateway = true; streams(); reaches(AT); connects() },
        Start("the player on server output, right after a skip", SOUGHT) {
            phoneGateway = true; streams(); reaches(AT)
            does { state.value.playback!!.run { place.sought(SOUGHT, chosen = true); remoteSeek!!.invoke(SOUGHT) } }
            connects()
        },
        Start("a finished download", AT, downloaded = true) { opens { playDownload(download.id) }; reaches(AT); connects() },
        Start("the player, no known length", AT, length = null) { streams(); reaches(AT); connects() },
        Start("the player, after the next episode began", NEXT, second) {
            streams(); reaches(AT)
            streams(second, two); reaches(NEXT)
            connects()
        },
        Start("the player's own source list while the TV prepares", AT) {
            streams(); reaches(AT); connects()
            does { updateState { it.copy(playerSources = true, sources = listOf(one, another)) }; pickPlayerSource(another) }
            clock.pass(1.seconds)
        },
        Start("the source list", SAVED) { connects(); lists(first, one); does { playSource(one) }; clock.pass(1.seconds) },
        Start("the source list, from the beginning", 0) {
            connects(); lists(first, one)
            does { updateState { it.copy(sourcesStartOver = true) }; playSource(one) }
            clock.pass(1.seconds)
        },
        Start("another source for the TV", TV) {
            connects(); tvReached(TV)
            does { updateState { it.copy(sourcesForCast = true) } }
            lists(first, one, another)
            does { playSource(another) }
            clock.pass(1.seconds)
        },
        Start("another episode for the TV", SAVED_NEXT, second) {
            connects(); tvReached(TV); lists(second, two); does { playSource(two) }; clock.pass(1.seconds)
        },
        Start("another episode, while the TV still plays the last one", SAVED_NEXT, second) {
            connects(); tvReached(TV); lists(second, two)
            val accepted = CompletableDeferred<Unit>().also { tv.accepting = it }
            does { playSource(two) }
            clock.act { tv.reports(TV, playing = true) }
            clock.act { accepted.complete(Unit) }
            clock.pass(1.seconds)
        },
        Start("Try again after the TV failed", TV) {
            connects(); tvReached(TV)
            clock.act { tv.events.tryEmit(CastEvent.LoadFailed(null)) }
            does { cast.retry() }
            clock.pass(1.seconds)
        },
        Start("Reconnect", TV) {
            connects(); tvReached(TV); loses()
            does { cast.reconnect() }
            connects()
        },
    )

    private fun room(output: Output, defaultReceiver: Boolean = true, length: Long? = LENGTH, downloaded: Boolean = false, test: Room.() -> Unit) =
        ControllerClock().use { clock -> Room(clock, output, defaultReceiver, length, downloaded).apply { clock.settle() }.test() }

    private fun rows(receivers: List<Boolean> = listOf(true, false), check: Room.(Start) -> Unit) {
        val wrong = starts.flatMap { start ->
            Output.entries.flatMap { output ->
                receivers.mapNotNull { defaultReceiver ->
                    runCatching { room(output, defaultReceiver, start.length, start.downloaded) { start.run(this); check(start) } }.exceptionOrNull()
                        ?.let { "${start.name} · $output · ${if (defaultReceiver) "Google's receiver" else "our receiver"}: ${it.message ?: it.stackTraceToString().take(400)}" }
                }
            }
        }
        if (wrong.isNotEmpty()) fail(wrong.joinToString("\n", "${wrong.size} of ${starts.size * Output.entries.size * receivers.size}:\n"))
    }

    private fun each(test: Room.() -> Unit) = Output.entries.forEach { output ->
        room(output) { connects(); tvReached(AT); test() }
    }

    private fun Room.assertPlace(place: Long, what: String) {
        assertEquals(place.clock(), tv.place.clock(), "$what on the TV (${server.output})")
        assertEquals(place.clock(), session?.positionMillis?.clock(), "$what on the phone (${server.output})")
    }

    @Test fun everyCastStartsAtThePlaceOnTheScreen() = rows { start ->
        assertNotNull(tv.loaded.value, "nothing was sent to the TV")
        assertEquals(start.title.identity.id, session?.target?.card?.identity?.id, "title")
        assertPlace(start.place, "starts")
        tvPlays(WATCHED)
        assertPlace(start.place + WATCHED, "plays")
        assertNull(state.playback, "the phone still plays")
    }

    @Test fun playHereGoesOnAtThePlaceOfTheTv() = rows { start ->
        tvPlays(WATCHED)
        val place = tv.place
        val before = opened.size
        val input = opens { cast.playHere() }
        assertEquals(place.clock(), (input.positionMillis + input.timelineOffsetMillis).clock())
        assertEquals(start.title.identity.id, state.sourceTitle?.identity?.id)
        assertEquals(before + 1, opened.size, "opened once")
    }

    @Test fun thePlaceOfTheTvIsTheOneThatIsSaved() = rows(receivers = listOf(true)) { start ->
        tvPlays(WATCHED)
        clock.pass(15.seconds)
        assertEquals(start.title.identity.id to tv.place.clock(), server.lastSaved(), "while it plays")
        tvPlays(WATCHED)
        val place = tv.place
        does { cast.stop() }
        clock.pass(1.seconds)
        assertEquals(start.title.identity.id to place.clock(), server.lastSaved(), "after Stop")
    }

    @Test fun everyJumpFromThePhoneLandsWhereTheBarSays() = each {
        fun jump(what: String, place: Long, act: CastController.() -> Unit) {
            does { cast.act() }
            clock.pass(1.seconds)
            assertPlace(place, what)
            tvPlays(WATCHED)
            assertPlace(place + WATCHED, "after $what")
        }
        jump("+10 s", AT + 10_000) { seekBy(10_000) }
        jump("−10 s", AT + WATCHED) { seekBy(-10_000) }
        jump("the bar, forward", SOUGHT) { seekTo(SOUGHT) }
        jump("the bar, before the TV's start", EARLY) { seekTo(EARLY) }
        jump("−10 s right after a start", EARLY + WATCHED - 10_000) { seekBy(-10_000) }
        does { cast.stop() }
        clock.pass(1.seconds)
        assertEquals("show:1:1" to (EARLY + 2 * WATCHED - 10_000).clock(), server.lastSaved())
    }

    @Test fun theBarIsAsLongAsTheTitle() = each {
        assertEquals(LENGTH.clock(), session?.durationMillis?.clock(), "on the phone (${server.output})")
        val load = assertNotNull(tv.loaded.value)
        assertEquals((LENGTH - server.startOf(load.playbackId)).clock(), load.durationMillis?.clock(), "on the TV (${server.output})")
    }

    @Test fun aTvThatStillLoadsKeepsTheAskedPlace() = Output.entries.forEach { output ->
        for (stop in listOf(false, true)) room(output) {
            streams(); reaches(AT); connects()
            clock.act { tv.reports(0, playing = false) }
            assertEquals(AT.clock(), session?.positionMillis?.clock(), "$output")
            if (stop) {
                does { cast.stop() }
                clock.pass(1.seconds)
                assertTrue(server.writes.all { it == "show:1:1" to AT }, "$output saved ${server.writes.toList()}")
            } else assertEquals(AT.clock(), opens { cast.playHere() }.run { positionMillis + timelineOffsetMillis }.clock(), "$output")
        }
    }

    @Test fun startingOverSavesNothingBeforeTheFirstPicture() = Output.entries.forEach { output ->
        room(output) {
            connects(); lists(first, one)
            does { updateState { it.copy(sourcesStartOver = true) }; playSource(one) }
            clock.pass(1.seconds)
            clock.act { tv.reports(0, playing = false) }
            does { cast.stop() }
            clock.pass(1.seconds)
            assertEquals(emptyList(), server.writes.toList(), "$output")
        }
    }

    @Test fun aTvThatStopsByItselfKeepsItsPlaceAndIsSavedOnce() = each {
        clock.pass(15.seconds)
        clock.act { tv.reports(null, playing = false) }
        clock.pass(60.seconds)
        assertEquals(listOf("show:1:1" to AT.clock()), server.writes.map { it.first to it.second.clock() }, "${server.output}")
        assertEquals(AT.clock(), session?.positionMillis?.clock())
    }

    @Test fun aTvThatPlaysSomethingWeDidNotStartIsNeverSaved() = Output.entries.forEach { output ->
        room(output) {
            connects()
            clock.act { tv.reports(EARLY, playing = true) }
            clock.pass(60.seconds)
            tv.accepting = CompletableDeferred()
            lists(first, one)
            does { playSource(one) }
            clock.pass(1.seconds)
            clock.act { tv.reports(EARLY, playing = true) }
            clock.pass(60.seconds)
            assertEquals(SAVED.clock(), session?.positionMillis?.clock(), "$output")
            assertEquals(CastPhase.Preparing, session?.phase)
            does { cast.stop() }
            clock.pass(1.seconds)
            assertEquals(emptyList(), server.writes.toList(), "$output")
        }
    }

    private companion object {
        const val MINUTE = 60_000L
        const val LENGTH = 100 * MINUTE
        const val SAVED = 30 * MINUTE
        const val SAVED_NEXT = 12 * MINUTE
        const val AT = 40 * MINUTE
        const val SOUGHT = 55 * MINUTE
        const val NEXT = 20 * MINUTE
        const val EARLY = 2 * MINUTE
        const val TV = 50 * MINUTE
        const val WATCHED = 5_000L
        val show = MediaIdentity("show", "series", emptyList())
        val first = episode(1)
        val second = episode(2)
        val one = SourceCandidate("one", "addon", "1080p")
        val another = SourceCandidate("one-more", "addon", "720p")
        val two = SourceCandidate("two", "addon", "1080p")
        val detail = DetailSnapshot(Card(show, provider_id = "catalog", title = "Show", badges = emptyList()), episodes = listOf(first, second),
            seasons = listOf(EpisodeSeason(1, 2, 0)))
        val download = DownloadRecord(downloadId("12", first), "12", first, "Show", DownloadState.Completed, bytesDone = 10, bytesTotal = 10,
            url = "https://cdn.test/1", addedAtMillis = 1, positionMillis = SAVED, durationMillis = LENGTH, subtitlesFetched = true, segments = emptyList(), source = one)

        fun episode(number: Long) = Card(MediaIdentity("show:1:$number", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, number)),
            provider_id = "catalog", title = "Episode $number", badges = emptyList(), parent_identity = show)

        fun Long.clock() = "${this / MINUTE}:${(this % MINUTE / 1000).toString().padStart(2, '0')}"
    }
}
