package org.viptv.app

import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.viptv.app.connection.DeviceCapability
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.openPlayback
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.downloadId
import org.viptv.app.features.player.UpNext
import org.viptv.app.features.player.nextEpisodeAutoplays
import org.viptv.app.features.player.upNextTerms
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Freshness
import org.viptv.app.state.NextEpisodePreparationStatus
import org.viptv.app.state.NextSourcePreparer
import org.viptv.app.state.PlaybackLeaseOpener
import org.viptv.app.state.Screen
import org.viptv.app.state.SourceMemoryBook
import org.viptv.app.state.downloadId
import org.viptv.app.state.nextEpisodePlayable
import org.viptv.app.state.observePlayback
import org.viptv.app.state.playDownload
import org.viptv.app.state.playEpisode
import org.viptv.app.state.playSource
import org.viptv.app.state.playTitle
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.ContinuationStatus
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.EpisodeSeason
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.NextEpisodeResult
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class NextEpisodeResumeTest {
    private enum class Copy(val selection: String, val remembered: Boolean = false, val prepared: Boolean = false, val downloaded: Boolean = false,
        val network: DownloadNetwork = DownloadNetwork.Unmetered) {
        BestMatch("best"),
        PreparedBestMatch("best", prepared = true),
        RememberedSource("ask", remembered = true),
        PreparedRememberedSource("ask", remembered = true, prepared = true),
        PickedSource("ask"),
        Download("best", downloaded = true),
        OfflineDownload("best", downloaded = true, network = DownloadNetwork.None),
    }

    private class Store : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private class Server(private val network: StateFlow<DownloadNetwork>) {
        val places = mutableMapOf(second.identity.id to HALF)
        val finished = mutableSetOf<String>()
        private var opened = 0

        suspend fun answer(scope: MockRequestHandleScope, request: HttpRequestData): HttpResponseData {
            if (network.value == DownloadNetwork.None) throw IOException("no connection")
            val sent = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString()?.takeIf(String::isNotBlank)
                ?.let { Json.parseToJsonElement(it).jsonObject } ?: JsonObject(emptyMap())
            return scope.respond(answer(request.method, request.url.encodedPath, sent), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }

        private fun answer(method: HttpMethod, path: String, sent: JsonObject): String = when {
            path == "/api/profiles/12/progress" && method == HttpMethod.Put -> {
                val record = sent.getValue("record").jsonObject
                val episode = record.getValue("identity").jsonObject.text("id")
                if (sent.getValue("ended").jsonPrimitive.boolean) { finished += episode; places -= episode }
                else places[episode] = record.getValue("position_millis").jsonPrimitive.long
                "{}"
            }
            path == "/api/resume" -> {
                val place = places[sent.getValue("card").jsonObject.getValue("identity").jsonObject.text("id")]
                """{"position_seconds":${(place ?: 0) / 1000.0},"reason":"${if (place == null) "no_record" else "found"}"}"""
            }
            path == "/api/playback" && method == HttpMethod.Post -> {
                val asked = sent.getValue("position").jsonPrimitive.double
                val place = if (sent.getValue("resume").jsonPrimitive.boolean) (places[sent.text("stream_id").removePrefix(STREAM)] ?: 0) / 1000.0 else asked
                """{"id":"playback-${++opened}","status":"ready","renew_after_seconds":30,
                    "delivery":{"kind":"direct","url":"https://media.example/$opened.mkv","position":$place,"duration":${LENGTH / 1000.0}}}"""
            }
            path == "/api/profiles/12/continue/next" -> {
                val next = second.takeIf { sent.getValue("identity").jsonObject.text("id") == first.identity.id }
                Json.encodeToString(NextEpisodeResult.serializer(),
                    NextEpisodeResult(if (next == null) ContinuationStatus.UNAVAILABLE else ContinuationStatus.NEXT, next))
            }
            path == "/api/streams" -> """{"done":true,"streams":[{"id":"$STREAM${sent.text("id")}","source_addon_id":"addon","name":"1080p","quality_height":1080}]}"""
            path == "/api/profiles/12/source-ranking" -> {
                val rows = sent.getValue("ids").jsonArray
                val row = rows.first()
                """{"streams":[{"id":$row}],"best_match_id":$row,"best_match_ids":$rows,"best_match_fully_matches":true,"automatic_source_ids":$rows,
                    "source_reuse_supported":true,"source_reuse_ready":true,"source_reuse_preferred":true,"source_reuse_fully_matches":true,"source_reuse_ids":$rows}"""
            }
            path == "/api/meta/series/show" -> Json.encodeToString(DetailSnapshot.serializer(), detail)
            path == "/api/segments" -> """{"segments":[]}"""
            else -> "{}"
        }

        private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    }

    private class Device(private val clock: ControllerClock, private val copy: Copy) {
        private val network = MutableStateFlow(copy.network)
        private val server = Server(network)
        private val client = clock.server { request -> server.answer(this, request) }
        private val files = MemoryDownloadFiles()
        private val engine: DownloadEngine
        private val controller: ApplicationController
        private val state get() = controller.state.value

        init {
            val records = if (copy.downloaded) listOf(record(first), record(second, if (copy.network == DownloadNetwork.None) HALF else EARLIER)) else emptyList()
            records.forEach { files.write(it.fileName, ByteArray(10)) }
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records)))
            engine = DownloadEngine(files, client, network, clock.scope, clock = ::now, retryDelays = listOf(10), saveDelayMillis = 10)
            controller = ApplicationController(clock.scope, Store(), downloads = engine, freshness = Freshness(clock.timeSource)).also {
                it.clockMillis = ::now
                it.capability = { DeviceCapability() }
                it.sourceMemory = SourceMemoryBook()
                if (copy.remembered) it.sourceMemory.remember("12", first, SourceCandidate("earlier", "addon", "1080p"))
                it.connection = RemoteConnection("https://watch.example", Store(), client, browserMode = false)
                it.leaseOpener = PlaybackLeaseOpener { remote, source, profile, forceGateway, position, stage ->
                    remote.openPlayback(source, profile, buildJsonObject { put("platform", "desktop"); put("can_play_direct", true) },
                        forceGateway, position, torrents = null, stage = stage)
                }
                if (!copy.prepared) it.nextSourcePreparer = NextSourcePreparer { _, _, _, _, _, _ -> null }
                it.mutable.value = ApplicationState(screen = Screen.Home, selectedProfile = "12", preferences = PreferencesSnapshot(
                    preferences = ProfilePreferences(source_selection = copy.selection, remembered_source_reuse = copy.remembered)))
            }
            clock.settle()
        }

        private fun now() = FakeDownloads.NOW + clock.now.inWholeMilliseconds

        private fun does(action: ApplicationController.() -> Unit) = clock.act { controller.action() }

        private fun plays(position: Long) = does { observePlayback(PlayerFact.Progress(position, LENGTH)) }

        private fun picks() {
            if (copy != Copy.PickedSource) return
            clock.until("the source list") { state.screen == Screen.Sources && state.sources.isNotEmpty() }
            does { playSource(state.value.sources.single()) }
        }

        fun opensTheFirst() {
            does { if (copy.downloaded) playDownload(downloadId("12", first)) else playTitle(first) }
            picks()
            clock.until("the first episode for $copy") { state.playback != null }
            clock.until("the next episode after $copy") { state.nextEpisode != null }
            plays(1_000)
            plays(LENGTH - 90_000)
            if (copy.prepared) clock.until("the prepared source for $copy") { state.nextEpisodePreparation?.status == NextEpisodePreparationStatus.Ready }
        }

        fun takesTheButton() = does { playEpisode(requireNotNull(state.value.nextEpisode)) }

        fun waitsForTheCountdown() {
            plays(LENGTH)
            does { observePlayback(PlayerFact.Status("Ended")) }
            val upNext = UpNext()
            upNext.terms = upNextTerms(state.nextEpisode, emptyList(), skipCredits = true, LENGTH, LENGTH, stopped = false,
                autoplays = nextEpisodeAutoplays(true, state.sourceTitle, live = false) && controller.nextEpisodePlayable(state.nextEpisode), stillWatchingEpisodes = 0)
            upNext.status(ended = true)
            upNext.offer()
            assertNotNull(upNext.episode, "$copy offers the next episode")
            clock.scope.launch { upNext.count({ delay(100); clock.now.inWholeMilliseconds }) { controller.playEpisode(it) } }
            clock.until("the end of the countdown for $copy") { upNext.episode == null }
        }

        fun goesOn(way: Device.() -> Unit): PlaybackInput {
            val before = requireNotNull(state.playback)
            way()
            picks()
            clock.until("the next episode for $copy") { state.playback != null && state.playback !== before }
            assertEquals(second.identity, state.sourceTitle?.identity, "$copy")
            return state.playback!!
        }

        fun finishedTheFirst() = first.identity.id in server.finished || engine.pendingProgress().any { it.card.identity == first.identity && it.ended }

        fun accountPlace() = server.places[second.identity.id]
    }

    private fun opensEveryCopyAtItsPlace(way: Device.() -> Unit) = assertEquals(Copy.entries.associateWith { HALF }, Copy.entries.associateWith { copy ->
        ControllerClock().use { clock ->
            with(Device(clock, copy)) {
                opensTheFirst()
                val next = goesOn(way)
                assertEquals(copy.downloaded, next.downloadId() != null, "which copy plays for $copy")
                clock.until("the end of the first episode for $copy") { finishedTheFirst() }
                assertEquals(HALF, accountPlace(), "the account's place after $copy")
                next.positionMillis
            }
        }
    })

    @Test fun theNextEpisodeButtonOpensAHalfWatchedEpisodeAtItsPlace() = opensEveryCopyAtItsPlace { takesTheButton() }

    @Test fun theCountdownOpensAHalfWatchedEpisodeAtItsPlace() = opensEveryCopyAtItsPlace { waitsForTheCountdown() }

    private companion object {
        const val LENGTH = 1_440_000L
        const val HALF = 720_000L
        const val EARLIER = 300_000L
        const val STREAM = "stream-"
        val show = MediaIdentity("show", "series", emptyList())
        val first = episode(1)
        val second = episode(2)
        val detail = DetailSnapshot(Card(show, provider_id = "catalog", title = "Show", badges = emptyList()), episodes = listOf(first, second),
            seasons = listOf(EpisodeSeason(1, 2, 0)))

        fun episode(number: Long) = Card(MediaIdentity("show:1:$number", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, number)),
            provider_id = "catalog", title = "Episode $number", badges = emptyList(), parent_identity = show)

        fun record(card: Card, positionMillis: Long = 0) = DownloadRecord(downloadId("12", card), "12", card, "Show", DownloadState.Completed,
            bytesDone = 10, bytesTotal = 10, url = "https://cdn.test/1", addedAtMillis = 1, positionMillis = positionMillis, durationMillis = LENGTH,
            subtitlesFetched = true, segments = emptyList())
    }
}
