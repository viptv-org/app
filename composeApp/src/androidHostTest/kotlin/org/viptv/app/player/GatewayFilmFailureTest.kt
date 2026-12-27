package org.viptv.app.player

import android.os.Looper
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.viptv.app.RecordedList
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemotePlaybackLease
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.PlaybackLeaseOpener
import org.viptv.app.state.Screen
import org.viptv.app.state.observePlaybackFor
import org.viptv.app.state.playSource
import org.viptv.app.state.releasePlaybackSession
import org.viptv.app.state.saveLeavingProgress
import org.viptv.app.state.tryPlaybackAgain
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate

@UnstableApi
class GatewayFilmFailureTest : SeekingTest() {
    private val served = ConcurrentHashMap<String, ByteArray>()
    private val asked = RecordedList<Long?>()
    private val saved = RecordedList<Long>()
    private val source = SourceCandidate("stream", "addon:1", "Fixture")
    private val episode = Card(MediaIdentity("show:1:1", "series", emptyList(), EpisodeCoordinates("aired", 1, 1)),
        provider_id = "metadata", title = "Episode 1", badges = emptyList())

    @Test fun aDecoderErrorShowsThePageAndTryAgainOpensThatPlace() = LocalServer(served).use { server ->
        val decoder = FailingDecoder()
        val scope = CoroutineScope(Dispatchers.Main)
        val controller = controller(scope, server)
        try {
            (0 until PARTS).forEach { served["$it.ts"] = TransportStreamFile.of(it * PART_SECONDS until (it + 1) * PART_SECONDS) }
            controller.playSource(source)
            val place = controller.watches(scope) {
                var dropped = 0
                fun makes() { served["0.m3u8"] = playlist(dropped until minOf(PARTS, (controller.shown / 1_000 / PART_SECONDS).toInt() + 7)) }
                playsUntil { makes(); controller.shown >= 40_000 }
                dropped = 4
                playsUntil { makes(); droppedMillis() == 24_000L }
                decoder.fails()
                playsUntil { makes(); player.playerError != null || restarts().isNotEmpty() }
                val place = player.currentPosition + droppedMillis()
                repeat(20) { settles() }
                assertEquals(PlaybackFailure.DeviceStalled, controller.state.value.playbackFailure, "restarts at ${restarts()}, now at ${controller.shown}")
                assertEquals(place, controller.shown)
                controller.saveLeavingProgress()
                idleUntil { saved.snapshot().isNotEmpty() }
                assertEquals(place, saved.snapshot().last())
                place
            }
            controller.tryPlaybackAgain()
            controller.watches(scope) {
                assertEquals(listOf(null, place), asked.snapshot())
                playsUntil { controller.shown >= place + 3_000 }
                assertEquals(null, controller.state.value.playbackFailure)
            }
        } finally { controller.releasePlaybackSession(); scope.cancel() }
    }

    private val ApplicationController.shown get() = lastProgress?.positionMillis ?: 0
    private fun Playing.settles() { session.progress(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)) }
    private fun Playing.droppedMillis() = player.currentTimeline.getWindow(0, Timeline.Window()).positionInFirstPeriodMs

    private fun playlist(parts: IntRange, whole: Boolean = false) = ("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:$PART_SECONDS\n#EXT-X-MEDIA-SEQUENCE:${parts.first}\n" +
        parts.joinToString("") { "#EXTINF:$PART_SECONDS.0,\n$it.ts\n" } + if (whole) "#EXT-X-ENDLIST\n" else "").encodeToByteArray()

    private fun <T> ApplicationController.watches(scope: CoroutineScope, check: Playing.() -> T): T {
        val deadline = System.currentTimeMillis() + 20_000
        while (state.value.playback == null) {
            check(System.currentTimeMillis() < deadline) { "nothing opened: ${state.value.openFailure}" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); Thread.sleep(10)
        }
        val input = checkNotNull(state.value.playback)
        val session = AndroidPlaybackSession(RuntimeEnvironment.getApplication(), input, scope) { observePlaybackFor(input, it) }
        return try { session.open(paused = false); Playing(input, session, scope).check() } finally { session.close() }
    }

    private fun controller(scope: CoroutineScope, server: LocalServer): ApplicationController {
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val client = HttpClient(MockEngine { request ->
            if (request.url.encodedPath.endsWith("/progress")) saved += Json.parseToJsonElement((request.body as TextContent).text).jsonObject.getValue("record").jsonObject.getValue("position_millis").jsonPrimitive.long
            respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        return ApplicationController(scope, store, playbackDiagnostics = { lines += it }).apply {
            connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
            leaseOpener = PlaybackLeaseOpener { remote, _, profile, _, position, _ ->
                asked += position
                val from = position ?: 0
                served["$from.m3u8"] = playlist(0 until if (position == null) 7 else PARTS, whole = position != null)
                RemotePlaybackLease(PlaybackInput("lease-$from", server.address("$from.m3u8"), profileId = profile, timelineOffsetMillis = from,
                    durationMillis = 3_600_000, mimeType = "application/x-mpegURL"), 20, remote, gateway = true)
            }
            mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile", sources = listOf(source), sourceTitle = episode, preferences = PreferencesSnapshot())
        }
    }
}

private const val PARTS = 20
private const val PART_SECONDS = 6
