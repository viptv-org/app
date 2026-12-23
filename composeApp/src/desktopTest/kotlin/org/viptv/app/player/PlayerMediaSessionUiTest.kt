package org.viptv.app.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.viptv.app.DeterministicImageLoaderRule
import org.viptv.app.RecordedList
import org.viptv.app.UiThreadRule
import org.viptv.app.renderUntil
import java.nio.file.Files
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class PlayerMediaSessionUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class FakeSession(present: Boolean) : DesktopMediaSession {
        override val available = MutableStateFlow(present)
        val updates = RecordedList<MediaSessionState?>()
        val artwork = RecordedList<Pair<String?, ByteArray?>>()
        var callbacks: DesktopMediaCallbacks? = null
        var releases = 0

        override fun update(state: MediaSessionState?, callbacks: DesktopMediaCallbacks) {
            this.callbacks = callbacks
            updates += state
        }
        override fun setArtwork(artwork: MediaSessionArtwork?, bytes: ByteArray?) { this.artwork += artwork?.url to bytes }
        override fun release() { releases++ }
    }

    private var state by mutableStateOf<MediaSessionState?>(null)
    private var shown by mutableStateOf(true)
    private val seeks = RecordedList<Long>()

    private fun withScene(session: DesktopMediaSession?, block: (ImageComposeScene) -> Unit) {
        val scene = ImageComposeScene(10, 10, Density(1f)) {
            CompositionLocalProvider(LocalDesktopMediaSessionFactory provides { session }) {
                if (shown) PlayerMediaSession(state, onPlay = {}, onPause = {}, onSeek = { seeks += it }, onNext = {}, onPrevious = {})
            }
        }
        try {
            block(scene)
        } finally {
            scene.close()
        }
    }

    @Test fun artworkIsFetchedOnlyOnceTheSystemShowsThePlayer() {
        val poster = Files.createTempFile("viptv-poster-", ".png")
        try {
            Files.write(poster, byteArrayOf(1, 2, 3))
            val session = FakeSession(present = false)
            state = mediaState(artwork = poster.toUri().toString())
            withScene(session) { scene ->
                var frame = scene.renderUntil { session.updates.size == 1 }
                val framesWithoutAService = frame + 20
                frame = scene.renderUntil(from = frame) { ++frame > framesWithoutAService }
                assertEquals(0, session.artwork.size)
                session.available.value = true
                scene.renderUntil(from = frame) { session.artwork.size == 1 }
                assertEquals(poster.toUri().toString(), session.artwork.single().first)
                assertContentEquals(byteArrayOf(1, 2, 3), session.artwork.single().second)
            }
        } finally {
            Files.deleteIfExists(poster)
        }
    }

    @Test fun leavingThePlayerReleasesItsSessionOnce() {
        val session = FakeSession(present = true)
        state = mediaState()
        withScene(session) { scene ->
            var frame = scene.renderUntil { session.updates.size == 1 }
            session.callbacks!!.seekTo(5_000)
            frame = scene.renderUntil(from = frame) { seeks.size == 1 }
            state = null
            frame = scene.renderUntil(from = frame) { session.updates.last() == null }
            assertEquals(0, session.releases)
            shown = false
            scene.renderUntil(from = frame) { session.releases == 1 }
            DesktopMediaSessions.releaseAll()
        }
        assertEquals(1, session.releases)
        assertEquals(listOf(5_000L), seeks.snapshot())
    }

    @Test fun aSystemWithoutMediaControlsStillPlays() {
        state = mediaState()
        withScene(null) { scene ->
            scene.render().close()
            state = mediaState(paused = true)
            scene.render(1).close()
        }
    }
}
