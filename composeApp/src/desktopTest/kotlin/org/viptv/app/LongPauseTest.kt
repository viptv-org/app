package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.*
import org.viptv.app.connection.*
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PlayerRestart
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class LongPauseTest {
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
    private val film = Card(MediaIdentity("film", "movie", emptyList()), provider_id = "metadata", title = "Film", badges = emptyList())
    private val channel = Card(MediaIdentity("channel", "news", emptyList()), provider_id = "live", title = "News", badges = emptyList())
    private val source = SourceCandidate("stream", "addon:1", "Fixture")
    private val start = 754_000L
    private val second = 1_000L
    private val leaseLasts = 60 * second
    private val gives = 10 * second
    private val holds = 30 * second
    private val awhile = 600 * second

    private inner class Viewer(private val test: TestScope, private val live: Boolean) {
        val opened = mutableListOf<Long?>()
        val refusals = ArrayDeque<Exception>()
        private val renewedAt = mutableMapOf<String, Long>()
        private val now get() = test.testScheduler.currentTime
        private fun ended(lease: String) = now - renewedAt.getValue(lease) > leaseLasts

        private val client = HttpClient(MockEngine) {
            engine {
                dispatcher = StandardTestDispatcher(test.testScheduler)
                addHandler { request ->
                    val path = request.url.encodedPath
                    val refused = path.endsWith("/heartbeat") && path.removePrefix("/api/playback/").removeSuffix("/heartbeat").let { lease ->
                        ended(lease).also { if (!it) renewedAt[lease] = now }
                    }
                    respond(if (refused) """{"error":"playback_expired"}""" else "{}", if (refused) HttpStatusCode.Gone else HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"))
                }
            }
            configureTransport()
        }
        val app = ApplicationController(test.backgroundScope, store, seekCapacityRetryDelays = listOf(500L)).apply {
            connection = RemoteConnection("https://watch.example", store, client, browserMode = true)
            clockMillis = { now }
            leaseOpener = PlaybackLeaseOpener { remote, _, profile, _, position, _ ->
                opened += position
                val lease = "lease-${opened.size}"
                delay(3 * second)
                refusals.removeFirstOrNull()?.let { throw it }
                renewedAt[lease] = now
                RemotePlaybackLease(PlaybackInput(lease, "https://media.example/$lease.m3u8", positionMillis = if (live) 0 else position ?: start,
                    profileId = profile, durationMillis = if (live) null else 6_000 * second, live = live), 20, remote, gateway = true)
            }
            mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "profile", sources = listOf(source),
                sourceTitle = if (live) channel else film, preferences = PreferencesSnapshot())
        }
        val state get() = app.state.value

        private var input: PlaybackInput? = null
        private var restart: PlayerRestart? = null
        private var paused = false
        private var ahead = 0L
        private var silent = 0L
        var place = 0L
            private set

        private fun tells(fact: PlayerFact) = app.observePlaybackFor(input, fact)

        private fun looks() {
            val shown = state.playback
            if (shown !== input) {
                input = shown
                restart = shown?.let { opened -> PlayerRestart(opened) { app.observePlaybackFor(opened, it) } }
                paused = state.paused
                ahead = holds
                silent = 0
                if (shown != null) {
                    place = shown.positionMillis
                    tells(PlayerFact.Presentation(PresentationProof.BrowserCompositorPresented))
                    tells(PlayerFact.Status(if (paused) "Paused" else "Playing"))
                }
            } else if (shown != null && state.paused != paused) {
                paused = state.paused
                if (paused || restart?.played() != true) tells(PlayerFact.Status(if (paused) "Paused" else "Playing"))
            }
            test.runCurrent()
        }

        private fun goesOn() {
            val shown = input ?: return
            if (ended(shown.id)) {
                silent += second
                if (silent == gives) breaks()
            } else ahead = holds
            if (state.playback !== shown || state.paused || ahead <= 0) return
            ahead -= second
            place += second
            tells(PlayerFact.Progress(place, shown.durationMillis))
        }

        fun does(action: ApplicationController.() -> Unit) { app.action(); looks() }
        fun breaks() { restart?.failed(state.paused, place); test.runCurrent() }
        fun waits(millis: Long) = repeat((millis / second).toInt()) {
            test.advanceTimeBy(second); test.runCurrent()
            looks(); goesOn()
            assertNull(state.playbackFailure, "after ${now / second} s")
        }
        fun watches() { does { playSource(source) }; waits(20 * second) }
        fun pauses() = does { setPlaybackPaused(true) }
        fun plays() = does { setPlaybackPaused(false) }
        fun leaves() { app.playbackInFront(false); test.runCurrent() }
        fun returns() { app.playbackInFront(true) }
        fun isWatching(from: Long, message: String) {
            waits(20 * second)
            assertFalse(state.paused, message)
            assertFalse(state.liveReconnecting, message)
            assertEquals(Screen.Player, state.screen, message)
            assertTrue(place > from, "$message: at $place from $from")
        }
    }

    private fun viewer(live: Boolean = false, story: Viewer.() -> Unit) = runTest {
        val viewer = Viewer(this, live)
        viewer.story()
        viewer.app.closePlayer(); runCurrent()
    }

    @Test fun aFilmPausedInAHiddenTabGoesOnWhereItWas() = listOf(0L, 1L, 5L, 90L).forEach { seconds ->
        viewer {
            val message = "Play $seconds s after the return"
            watches(); pauses()
            val left = place
            leaves(); waits(awhile)
            assertEquals(listOf<Long?>(null), opened, "nothing opens while the viewer is away")
            returns(); waits(seconds * second)
            plays()
            assertNull(state.playbackFailure, message)
            assertFalse(state.paused, message)
            isWatching(left, message)
            assertEquals(listOf(null, left), opened, message)
        }
    }

    @Test fun aChannelPausedInAHiddenTabComesBackLive() = listOf(0L, 1L, 5L, 90L).forEach { seconds ->
        viewer(live = true) {
            val message = "Play $seconds s after the return"
            watches(); pauses(); leaves(); waits(awhile)
            assertEquals(1, opened.size, "nothing opens while the viewer is away")
            returns(); waits(seconds * second)
            plays()
            assertFalse(state.paused, message)
            isWatching(0, message)
            assertEquals(2, opened.size, message)
        }
    }

    @Test fun aPlayerThatFailsWhilePausedStartsAgainOnPlay() = listOf(false, true).forEach { live ->
        viewer(live) {
            watches(); pauses()
            val left = place
            breaks(); breaks(); waits(awhile)
            assertEquals(1, opened.size)
            plays()
            isWatching(if (live) 0 else left, "live $live")
            assertEquals(listOf(null, left.takeUnless { live }), opened)
        }
    }

    @Test fun aFilmThatFailsWhilePlayingStartsAgainOnceAtAPlace() = viewer {
        watches()
        val left = place
        breaks(); breaks()
        assertNull(state.playbackFailure)
        waits(5 * second)
        assertEquals(listOf(null, left), opened)
        breaks()
        assertEquals(PlaybackFailure.Failed, state.playbackFailure)
        assertEquals(2, opened.size)
    }

    @Test fun aPressWhileTheFilmOpensAgainCounts() = listOf(false, true).forEach { full ->
        listOf(true, false).forEach { paused ->
            viewer {
                watches()
                if (!paused) pauses()
                if (full) refusals += RemoteFailure(503, "Playback capacity is currently full.", code = "gateway_capacity")
                does { assertNotNull(state.value.playback?.remoteSeek)(900 * second) }
                waits(2 * second)
                if (paused) pauses() else plays()
                waits(20 * second)
                assertEquals(paused, state.paused, "full $full")
                assertEquals(List(if (full) 2 else 1) { 900 * second }, opened.drop(1))
            }
        }
    }
}
