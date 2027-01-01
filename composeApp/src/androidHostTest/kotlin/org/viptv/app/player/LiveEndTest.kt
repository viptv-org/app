package org.viptv.app.player

import android.os.Looper
import androidx.media3.common.util.UnstableApi
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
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
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate

@UnstableApi
class LiveEndTest : SeekingTest() {
    private val served = ConcurrentHashMap<String, ByteArray>()
    private val opened = RecordedList<PlaybackInput>()
    private var watched: PlaybackInput? = null
    private lateinit var scope: CoroutineScope
    private lateinit var viewer: ApplicationController
    private val state get() = viewer.state.value

    @Test fun aChannelWhoseConnectionClosesReconnects() {
        served["channel.ts"] = TransportStreamFile.of(0 until 12)
        tunes("channel.ts", sized = false) {
            repeat(2) { round ->
                watches { state.liveReconnecting || state.playbackEnded || state.paused }
                assertTrue(PlayerFact.Status("Ended") in facts.snapshot())
                assertTrue(state.liveReconnecting && !state.paused && !state.playbackEnded)
                assertEquals(round + 1, viewer.liveRecovery?.attempts)
            }
            assertEquals(2, opened.size)
        }
    }

    @Test fun aChannelWhosePlaylistIsOverReconnectsAndDoesNotPlayTheOldSeconds() {
        served["channel.m3u8"] = playlist(0 until 4)
        (0 until 5).forEach { served["$it.ts"] = TransportStreamFile.of(it * PART_SECONDS until (it + 1) * PART_SECONDS) }
        tunes("channel.m3u8") {
            watches {
                if (facts.snapshot().any { it is PlayerFact.Presentation }) served["channel.m3u8"] = playlist(0 until 5, over = true)
                state.liveReconnecting || state.playbackEnded || state.paused
            }
            assertTrue(PlayerFact.Status("Ended") in facts.snapshot())
            assertTrue(state.liveReconnecting)
            watches { state.playback == null || state.playbackFailure != null }
            assertTrue(state.liveReconnecting)
            assertEquals(2, viewer.liveRecovery?.attempts)
        }
    }

    @Test fun aRecordingListedAsAChannelEndsForGood() {
        served["file.ts"] = TransportStreamFile.of(0 until 72)
        served["list.m3u8"] = playlist(0 until 12, over = true)
        (0 until 12).forEach { served["$it.ts"] = TransportStreamFile.of(it * PART_SECONDS until (it + 1) * PART_SECONDS) }
        for (name in listOf("file.ts", "list.m3u8")) tunes(name) {
            watches(stepMillis = 250) { state.liveReconnecting || state.playbackEnded || state.playbackFailure != null }
            assertEquals(PlaybackFailure.RecordingEnded, state.playbackFailure, name)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(2))
            assertFalse(state.liveReconnecting, name)
            assertEquals(1, opened.size, name)
        }
    }

    private fun playlist(parts: IntRange, over: Boolean = false) = ("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:$PART_SECONDS\n#EXT-X-MEDIA-SEQUENCE:${parts.first}\n" +
        parts.joinToString("") { "#EXTINF:$PART_SECONDS.0,\n$it.ts\n" } + if (over) "#EXT-X-ENDLIST\n" else "").encodeToByteArray()

    private fun watches(stepMillis: Long = 50, until: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000
        while (state.playback.let { it == null || it === watched }) {
            check(System.currentTimeMillis() < deadline) { "$state" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); Thread.sleep(10)
        }
        val input = checkNotNull(state.playback).also { watched = it }
        facts.clear()
        val session = AndroidPlaybackSession(RuntimeEnvironment.getApplication(), input, scope) { facts += it; viewer.observePlaybackFor(input, it) }
        try { session.open(paused = false); Playing(input, session, scope).playsUntil(stepMillis, until) } finally { session.close() }
    }

    private fun tunes(name: String, sized: Boolean = true, check: () -> Unit) = LocalServer(served, sized).use { server ->
        opened.clear(); watched = null
        scope = CoroutineScope(Dispatchers.Main)
        viewer = controller { server.address(name) }
        try { viewer.playSource(source); check() } finally { viewer.releasePlaybackSession(); scope.cancel() }
    }

    private fun controller(address: () -> String): ApplicationController {
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }
        val client = HttpClient(MockEngine { respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json")) }) { configureTransport() }
        return ApplicationController(scope, store).apply {
            connection = RemoteConnection("https://watch.example", store, client, browserMode = false)
            leaseOpener = PlaybackLeaseOpener { remote, _, profile, _, _, _ ->
                RemotePlaybackLease(PlaybackInput("lease-${opened.size}", address(), profileId = profile, live = true).also { opened += it }, 20, remote, gateway = true)
            }
            mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile", sources = listOf(source), sourceTitle = channel, preferences = PreferencesSnapshot())
        }
    }
}

private val source = SourceCandidate("stream", "addon:1", "Fixture")
private val channel = Card(MediaIdentity("channel", "tv", emptyList()), provider_id = "live", title = "Channel", badges = emptyList())
private const val PART_SECONDS = 6
