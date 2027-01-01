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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.viptv.app.RecordedList
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemotePlaybackLease
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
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
abstract class ChannelTest : SeekingTest() {
    internal val opened = RecordedList<PlaybackInput>()
    private var watched: PlaybackInput? = null
    private lateinit var scope: CoroutineScope
    internal lateinit var viewer: ApplicationController
    internal lateinit var session: AndroidPlaybackSession
    internal val state get() = viewer.state.value

    protected fun watches(stepMillis: Long = 50, until: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000
        while (state.playback.let { it == null || it === watched }) {
            check(System.currentTimeMillis() < deadline) { "$state" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); Thread.sleep(10)
        }
        val input = checkNotNull(state.playback).also { watched = it }
        facts.clear()
        if (::session.isInitialized) session.close()
        session = AndroidPlaybackSession(RuntimeEnvironment.getApplication(), input, scope) { facts += it; viewer.observePlaybackFor(input, it) }
        session.open(paused = false)
        watchesOn(stepMillis, until)
    }

    protected fun watchesOn(stepMillis: Long = 100, until: () -> Boolean) =
        Playing(checkNotNull(watched), session, scope).playsUntil(stepMillis, until)

    internal fun tunesTo(vararg answers: LiveAnswer, check: (LiveServer) -> Unit) =
        LiveServer(answers.toList()).use { server -> tunesTo({ server.address }) { check(server) } }

    protected fun tunesTo(address: () -> String, check: () -> Unit) {
        opened.clear(); watched = null
        scope = CoroutineScope(Dispatchers.Main)
        viewer = controller(address)
        try { viewer.playSource(source); check() } finally { if (::session.isInitialized) session.close(); viewer.releasePlaybackSession(); scope.cancel() }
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
