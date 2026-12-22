package org.viptv.app

import kotlinx.coroutines.runBlocking
import org.viptv.app.player.*
import org.viptv.app.connection.*
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import kotlinx.serialization.json.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.app.state.*
import kotlin.test.*

class PlaybackLifecycleTest {
    private object NoOwner : LifecycleOwner {
        override val lifecycle: Lifecycle get() = error("The observer never reads its owner")
    }

    @Test fun leavingAndReturningKeepsPlaybackAndRouteWithoutResumingUserPause() = runBlocking {
        val controller = ApplicationController(this)
        val input = PlaybackInput("attempt", "https://media.example/movie.mp4", positionMillis = 50_000)
        controller.mutable.value = ApplicationState(screen = Screen.Player, playback = input)
        controller.suspendPlayback()
        controller.suspendPlayback()
        assertSame(input, controller.state.value.playback)
        assertEquals(Screen.Player, controller.state.value.screen)
        assertTrue(controller.state.value.paused)
        controller.resumePlayback()
        assertFalse(controller.state.value.paused)
        controller.pausePlayback()
        controller.suspendPlayback(); controller.resumePlayback()
        assertTrue(controller.state.value.paused)
    }

    @Test fun backgroundResumeCannotRestartAnotherAttemptOrCompletedPlayback() = runBlocking {
        val controller = ApplicationController(this)
        val first = PlaybackInput("first", "https://media.example/first.mp4")
        val next = PlaybackInput("next", "https://media.example/next.mp4")
        controller.mutable.value = ApplicationState(screen = Screen.Player, playback = first)
        controller.suspendPlayback()
        controller.mutable.value = controller.state.value.copy(playback = next)
        controller.resumePlayback()
        assertTrue(controller.state.value.paused)
        assertSame(next, controller.state.value.playback)
        controller.mutable.value = controller.state.value.copy(paused = false)
        controller.suspendPlayback(); controller.completionSeen = true; controller.resumePlayback()
        assertTrue(controller.state.value.paused)
    }

    @Test fun rendererStopSampleIsSavedEvenImmediatelyAfterThePeriodicSave() = runBlocking {
        val positions = EngineRequests<Long>()
        val client = HttpClient(MockEngine { request ->
            assertEquals("/api/profiles/profile/progress", request.url.encodedPath)
            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            positions += body.getValue("record").jsonObject.getValue("position_millis").jsonPrimitive.long
            respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", client = client, browserMode = false)
        val controller = ApplicationController(this)
        val input = PlaybackInput("attempt", "https://media.example/movie.mp4", profileId = "profile")
        controller.connection = remote
        controller.mutable.value = ApplicationState(screen = Screen.Player, playback = input,
            sourceTitle = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "metadata", title = "Movie", badges = emptyList()))
        controller.lastProgress = PlayerFact.Progress(50_000, 100_000)
        try {
            controller.suspendPlayback(); controller.progressJob?.join()
            controller.observePlaybackFor(input, PlayerFact.Progress(50_199, 100_000))
            controller.progressJob?.join()
            assertEquals(listOf(50_000L, 50_199L), positions)
            controller.observePlaybackFor(input, PlayerFact.Progress(50_199, 100_000))
            controller.progressJob?.join()
            assertEquals(2, positions.size, "Repeated paused polling must not resend progress")
        } finally { remote.close() }
    }

    @Test fun leavingWhileAlreadyPausedSavesThePositionWithoutResumingOnReturn() = runBlocking {
        val positions = EngineRequests<Long>()
        val client = HttpClient(MockEngine { request ->
            assertEquals("/api/profiles/profile/progress", request.url.encodedPath)
            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            positions += body.getValue("record").jsonObject.getValue("position_millis").jsonPrimitive.long
            respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", client = client, browserMode = false)
        val controller = ApplicationController(this)
        val input = PlaybackInput("attempt", "https://media.example/movie.mp4", profileId = "profile")
        controller.connection = remote
        controller.mutable.value = ApplicationState(screen = Screen.Player, playback = input, paused = true,
            sourceTitle = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "metadata", title = "Movie", badges = emptyList()))
        controller.lastProgress = PlayerFact.Progress(28_957_000, 44_000_000)
        try {
            controller.suspendPlayback(); controller.progressJob?.join()
            assertEquals(listOf(28_957_000L), positions)
            controller.resumePlayback()
            assertTrue(controller.state.value.paused)
        } finally { remote.close() }
    }

    @Test fun backgroundingThroughTheLifecycleFlushesThePositionWithoutPausing() = runBlocking {
        val positions = EngineRequests<Long>()
        val client = HttpClient(MockEngine { request ->
            assertEquals("/api/profiles/profile/progress", request.url.encodedPath)
            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            positions += body.getValue("record").jsonObject.getValue("position_millis").jsonPrimitive.long
            respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val remote = RemoteConnection("https://watch.example", client = client, browserMode = false)
        val controller = ApplicationController(this)
        val input = PlaybackInput("attempt", "https://media.example/movie.mp4", profileId = "profile")
        controller.connection = remote
        controller.mutable.value = ApplicationState(screen = Screen.Player, playback = input,
            sourceTitle = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "metadata", title = "Movie", badges = emptyList()))
        controller.lastProgress = PlayerFact.Progress(50_000, 100_000)
        val observer = controller.foregroundObserver()
        try {
            observer.onStateChanged(NoOwner, Lifecycle.Event.ON_STOP)
            controller.progressJob?.join()
            assertEquals(listOf(50_000L), positions, "Backgrounding posts the current position")
            assertFalse(controller.state.value.paused, "Backgrounding flushes without pausing what is listening")

            observer.onStateChanged(NoOwner, Lifecycle.Event.ON_START)
            controller.progressJob?.join()
            assertFalse(controller.state.value.paused, "Returning resumes nothing that was not paused")
            assertEquals(listOf(50_000L), positions, "Returning does not post another sample")
        } finally {
            observer.onStateChanged(NoOwner, Lifecycle.Event.ON_STOP)
            controller.progressJob?.join()
            remote.close()
        }
    }

    @Test fun lockScreenPauseAndPlayReachTheControllerAndSaveThePositionWithNoScreen() = runBlocking {
        val positions = EngineRequests<Long>()
        val client = HttpClient(MockEngine { request ->
            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            positions += body.getValue("record").jsonObject.getValue("position_millis").jsonPrimitive.long
            respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }
        val controller = ApplicationController(this)
        val input = PlaybackInput("attempt", "https://media.example/movie.mp4", profileId = "profile")
        controller.connection = RemoteConnection("https://watch.example", client = client, browserMode = false)
        controller.mutable.value = ApplicationState(screen = Screen.Player, playback = input,
            sourceTitle = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "metadata", title = "Movie", badges = emptyList()))
        val player = object : OwnedPlayer {
            override var rate = 0.0
            override val advancing get() = rate != 0.0
            override var positionMillis = 50_000L
            override val durationMillis = 100_000L
            override fun play(speed: Double) { rate = speed }
            override fun pause() { rate = 0.0 }
            override fun seekTo(positionMillis: Long, settled: () -> Unit) { this.positionMillis = positionMillis; settled() }
            override fun showVideo(visible: Boolean) = Unit
        }
        val owner = PlaybackOwner(publish = { })
        val playback = OwnedPlayback(player) { controller.observePlaybackFor(input, it) }
        owner.attach(PlaybackControls(controller::setPlaybackPaused, { }, { }, { }))
        owner.describe(MediaSessionState(MediaSessionMetadata("Movie"), playing = true, position = null,
            actions = setOf(MediaSessionAction.Play, MediaSessionAction.Pause)))
        owner.open(playback)
        owner.compose(playback, paused = false)
        try {
            val lifecycle = controller.foregroundObserver()
            owner.enteredBackground()
            lifecycle.onStateChanged(NoOwner, Lifecycle.Event.ON_STOP)
            assertFalse(controller.state.value.paused)
            owner.observe(playback, PlayerFact.Progress(61_000, 100_000)); controller.progressJob?.join()
            owner.observe(playback, PlayerFact.Progress(63_000, 100_000)); controller.progressJob?.join()
            repeat(2) { owner.command(MediaRemoteCommand.Pause) }
            assertTrue(controller.state.value.paused)
            controller.progressJob?.join()
            assertEquals(63_000L, positions.last(), "The pause saves the position without waiting for the timer")
            assertEquals(1, positions.count { it == 63_000L })
            repeat(2) { owner.command(MediaRemoteCommand.Play) }
            assertFalse(controller.state.value.paused)
            owner.observe(playback, PlayerFact.Status("Ended")); controller.progressJob?.join()
            assertTrue(controller.state.value.playbackEnded)
            assertEquals(100_000L, positions.last())
        } finally { controller.cancelPlaybackStall(); controller.cancelNextEpisode(); client.close() }
    }
}
