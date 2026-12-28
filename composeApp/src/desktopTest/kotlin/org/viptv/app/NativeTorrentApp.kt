package org.viptv.app

import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import org.viptv.app.connection.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*
import kotlin.time.Duration

internal class NativeTorrentApp(platform: ClientPlatform = ClientPlatform.AndroidPhone, private val accountHasGateway: Boolean = true) : AutoCloseable {
    data class Open(val source: String, val delivery: String, val placeMillis: Long?)
    enum class Runtime { Works, Fails, Hangs }
    enum class Promotion { Native, Gateway, Direct, Failed, Refused, NeverReady }

    val clock = ControllerClock()
    val opens = EngineRequests<Open>()
    val refused = EngineRequests<Open>()
    val prepared = EngineRequests<Open>()
    val promoted = EngineRequests<String>()
    val closed = EngineRequests<String>()
    val reports = EngineRequests<JsonObject>()
    var runtime = Runtime.Works
    var runtimeFailure = RemoteFailure(502, FAILURE, code = NATIVE_TORRENT_FAILURE, detail = "worker_open:TimeoutException")
    var negotiates = true
    var serverPicksNative = true
    var serverAnswers = true
    var refusesTorrents = false
    var gone = emptySet<String>()
    var preparedPlan = "native_torrent"
    var promotion = Promotion.Native
    var preparedHeartbeat = """{"plan":{"kind":"native_torrent"}}""" to HttpStatusCode.OK
    var leaseFailure: RemoteFailure? = null
    var foundAgain = emptyList<SourceCandidate>()
    var releaseTakes = Duration.ZERO
    private var acquired = 0

    val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val facts = buildJsonObject {
        put("platform", if (platform == ClientPlatform.AndroidTv) "android_tv" else "android"); put("can_play_direct", true)
    }
    private val torrents = object : LocalTorrents {
        override val capability = buildJsonObject { put("version", 2); put("network_policy", NATIVE_TORRENT_POLICY) }
        override suspend fun negotiate(remote: RemoteConnection) = negotiates
        override suspend fun acquire(remote: RemoteConnection, id: String, request: JsonObject, stage: (String) -> Unit): LocalTorrentPlayback {
            acquired++
            when (runtime) {
                Runtime.Works -> Unit
                Runtime.Fails -> throw runtimeFailure
                Runtime.Hangs -> awaitCancellation()
            }
            return object : LocalTorrentPlayback {
                override val mediaUrl = "http://127.0.0.1:40123/media/$id"
                override val positionSeconds = startSeconds(request)
                override suspend fun renew(stats: JsonObject?) { leaseFailure?.let { throw it } }
                override suspend fun firstFrame() = Unit
                override suspend fun close() = Unit
            }
        }
    }
    private val client = clock.server { request ->
        val path = request.url.encodedPath
        fun json(body: String, status: HttpStatusCode = HttpStatusCode.OK) = respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
        when {
            path == "/api/playback" && request.method == HttpMethod.Post -> {
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                val source = body.getValue("stream_id").jsonPrimitive.content
                val delivery = when {
                    body.getValue("force_gateway").jsonPrimitive.boolean -> "gateway"
                    serverPicksNative && body.getValue("client").jsonObject["native_torrent"] != null -> "native_torrent"
                    source == direct.id -> "direct"
                    else -> "gateway"
                }
                val leftToTheServer = body.getValue("resume").jsonPrimitive.boolean
                val asked = Open(source, delivery, (startSeconds(body) * 1000).toLong().takeUnless { leftToTheServer })
                if (body["prepare"] != null) {
                    prepared += asked
                    return@server json("""{"id":"prepared-${prepared.size}","status":"prepared","delivery":null,"renew_after_seconds":20,"plan":{"kind":"$preparedPlan"}}""")
                }
                if (source in gone) return@server json("""{"code":"source_not_found","error":"This source is no longer available."}""", HttpStatusCode.NotFound)
                if (refusesTorrents && source != direct.id) {
                    refused += asked
                    return@server json("""{"code":"source_format_unsupported","error":"$REFUSAL"}""", HttpStatusCode.UnprocessableEntity)
                }
                opens += asked
                if (!serverAnswers) awaitCancellation()
                if (delivery == "gateway" && !accountHasGateway) json("""{"code":"gateway_required","error":"$GATEWAY_REQUIRED_MESSAGE"}""", HttpStatusCode.Conflict)
                else json("""{"id":"lease-${opens.size}","status":"ready","renew_after_seconds":20,"delivery":{"kind":"$delivery",
                    "url":"https://media.example/${opens.size}.mp4","format":"mp4","position":${startSeconds(body)}}}""")
            }
            path.endsWith("/promote") -> {
                val id = path.removePrefix("/api/playback/").removeSuffix("/promote")
                promoted += id
                when (promotion) {
                    Promotion.Refused -> json("""{"error":"The server could not start this source."}""", HttpStatusCode.BadGateway)
                    Promotion.Failed -> json("""{"id":"$id","status":"failed","error_code":"source_unavailable"}""")
                    else -> json("""{"id":"$id","status":"starting","delivery":null}""")
                }
            }
            path.startsWith("/api/playback/prepared-") && path.endsWith("/heartbeat") -> preparedHeartbeat.let { (body, status) -> json(body, status) }
            path.startsWith("/api/playback/prepared-") && request.method == HttpMethod.Get -> {
                val id = path.removePrefix("/api/playback/")
                val kind = when (promotion) { Promotion.Gateway -> "gateway"; Promotion.Direct -> "direct"; else -> "native_torrent" }
                if (promotion == Promotion.NeverReady) json("""{"id":"$id","status":"starting","delivery":null}""")
                else json("""{"id":"$id","status":"ready","renew_after_seconds":20,"delivery":{"kind":"$kind","url":"https://media.example/$id.mp4","format":"mp4","position":0}}""")
            }
            path.startsWith("/api/playback/") && request.method == HttpMethod.Delete -> { delay(releaseTakes); closed += path.removePrefix("/api/playback/"); json("{}") }
            path == "/api/streams" -> json("""{"id":"job"}""")
            path == "/api/streams/job" -> json("""{"done":true,"events":[{"seq":1,"source":"${torrent.provider_id}","streams":[${foundAgain.joinToString(",") {
                """{"id":"${it.id}","name":"${it.label}","source_fingerprint":"${it.source_fingerprint}","source_binge_group":"${it.binge_group}"}""" }}]}]}""")
            path.endsWith("/source-ranking") -> json("""{"streams":[${foundAgain.joinToString(",") { """{"id":"${it.id}"}""" }}]}""")
            path == PLAYBACK_FAILURES_PATH -> { reports += Json.parseToJsonElement((request.body as TextContent).text).jsonObject; json("{}") }
            else -> json("{}")
        }
    }
    val app = ApplicationController(clock.scope, store, playbackPlatform = platform).apply {
        connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
        clockMillis = { clock.now.inWholeMilliseconds }
        capability = { DeviceCapability() }
        leaseOpener = object : PlaybackLeaseOpener {
            override suspend fun open(remote: RemoteConnection, source: SourceCandidate, profile: String, forceGateway: Boolean,
                positionMillis: Long?, stage: (String) -> Unit) =
                remote.openPlayback(source, profile, facts, forceGateway, positionMillis, torrents = torrents, stage = stage)

            override suspend fun reopenNative(remote: RemoteConnection, source: SourceCandidate, profile: String, positionMillis: Long?,
                stage: (String) -> Unit) =
                remote.openPlayback(source, profile, facts, positionMillis = positionMillis, torrents = torrents, nativeOnly = true, stage = stage)
        }
        nextEpisodeDeliveryPreparer = NextEpisodeDeliveryPreparer { remote, source, profile ->
            requireNotNull(remote).preparePlayback(source, profile, facts, torrents = torrents)
        }
        mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile", sourceTitle = film, preferences = PreferencesSnapshot(
            preferences = ProfilePreferences(source_selection = "best", remembered_source_reuse = false)))
            .withSourceList(film, rows = listOf(torrent, direct, otherTorrent), complete = true)
    }
    val state get() = app.state.value
    val acquisitions get() = acquired

    fun open(source: SourceCandidate = torrent): PlaybackInput? { clock.act { app.playSource(source) }; return state.playback }

    fun playing(): PlaybackInput = assertNotNull(state.playback, "nothing is playing: ${state.openFailure?.message ?: state.error}")

    fun shows(input: PlaybackInput, positionMillis: Long) = clock.act {
        app.observePlaybackFor(input, PlayerFact.Presentation(PresentationProof.NativeRendererPresented))
        app.observePlaybackFor(input, PlayerFact.Status("Playing"))
        app.observePlaybackFor(input, PlayerFact.Progress(positionMillis - 1_000, LENGTH))
        app.observePlaybackFor(input, PlayerFact.Progress(positionMillis, LENGTH))
    }

    fun fails(input: PlaybackInput) = clock.act { app.observePlaybackFor(input, PlayerFact.Failed) }

    fun leave() = clock.act { app.closePlayer() }

    fun retry() = clock.act { app.retrySource(assertNotNull(state.playingSource)) }

    override fun close() {
        clock.act { app.closePlayer() }
        clock.close()
    }

    companion object {
        const val FAILURE = "This torrent could not be played on this device."
        const val REFUSAL = "This source format is not supported."
        const val GATEWAY_REQUIRED_MESSAGE = "This source requires a playback gateway."
        const val SAVED = 720_000L
        const val LATER = 1_500_000L
        const val LENGTH = 2_400_000L
        val film = Card(MediaIdentity("movie", "tt1727587", emptyList()), provider_id = "addon", title = "Sintel", badges = emptyList())
        val torrent = SourceCandidate("sintel", "addon:1", "Sintel 1080p", delivery = "torrent", source_fingerprint = "sintel-file", binge_group = "sintel")
        val direct = SourceCandidate("direct", "addon:2", "Sintel 720p", delivery = "direct")
        val otherTorrent = SourceCandidate("other", "addon:3", "Sintel 480p", delivery = "torrent")

        private val series = film.copy(identity = MediaIdentity("series", "tt1", emptyList()), title = "Series")
        val episodes = (1L..2L).map { number ->
            series.copy(identity = MediaIdentity("episode-$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
                parent_identity = series.identity, direct_play = true)
        }
        val seasonDetail = DetailSnapshot(series, episodes = episodes)

        fun startSeconds(asked: JsonObject): Double =
            if (asked.getValue("resume").jsonPrimitive.boolean) SAVED / 1000.0 else asked.getValue("position").jsonPrimitive.double
    }
}
