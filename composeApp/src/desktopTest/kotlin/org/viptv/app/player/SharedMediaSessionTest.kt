package org.viptv.app.player

import kotlinx.coroutines.flow.MutableStateFlow
import org.viptv.app.RecordedList
import kotlin.test.*

class SharedMediaSessionTest {
    private val heard = RecordedList<String>()
    private val nothing = callbacks {}
    private fun callbacks(play: () -> Unit) = DesktopMediaCallbacks(play = play, pause = {}, seekTo = {}, next = {}, previous = {})
    private val shared = SharedMediaSession {
        heard += "created"
        object : DesktopMediaSession {
            override val available = MutableStateFlow(true)
            override fun update(state: MediaSessionState?, callbacks: DesktopMediaCallbacks) { heard += state?.metadata?.title ?: "nothing"; callbacks.play() }
            override fun setArtwork(artwork: MediaSessionArtwork?, bytes: ByteArray?) { heard += "art ${artwork?.url}" }
            override fun release() { heard += "released" }
        }
    }

    private fun told(action: () -> Unit): List<String> { heard.clear(); action(); return heard.toList() }

    @Test fun movingBetweenWindowsKeepsOneSystemSession() {
        val main = shared.join()
        main.update(mediaState("Film"), nothing)
        val small = shared.join()
        assertEquals(listOf("Film"), told { small.update(mediaState("Film"), nothing) })
        assertEquals(emptyList(), told { main.update(null, nothing) })
        assertEquals(emptyList(), told { main.release() })
        assertEquals(listOf("released"), told { small.release() })
        assertEquals(emptyList(), told { small.release() })
        assertEquals(listOf("created"), told { shared.join() })
    }

    @Test fun theWindowThatStaysSpeaksAgain() {
        val pressed = mutableListOf<String>()
        val main = shared.join()
        main.setArtwork(MediaSessionArtwork("poster", "512x768"), null)
        main.update(mediaState("Film"), callbacks { pressed += "main" })
        val small = shared.join()
        small.update(mediaState("Other"), callbacks { pressed += "small" })
        assertEquals(listOf("art poster", "Film"), told { small.release() })
        assertEquals(listOf("main", "small", "main"), pressed)
    }
}
