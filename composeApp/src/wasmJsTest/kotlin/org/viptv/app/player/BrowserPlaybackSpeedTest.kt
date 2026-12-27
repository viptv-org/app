@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

import kotlinx.browser.document
import org.w3c.dom.HTMLVideoElement
import kotlin.test.*

class BrowserPlaybackSpeedTest {
    private fun video() = document.createElement("video") as HTMLVideoElement

    @Test fun aSourceLoadedAfterTheSpeedIsSetKeepsIt() {
        val video = video()
        video.playAtSpeed(1.5)
        assertEquals(1.5, video.defaultPlaybackRate)
        assertEquals(1.5, video.playbackRate)
        video.src = "data:video/webm;base64,AA=="
        assertEquals(1.5, video.playbackRate)
        video.remove()
    }

    @Test fun aRateSetAloneIsLostOnTheNextLoad() {
        val video = video()
        video.playbackRate = 1.5
        video.src = "data:video/webm;base64,AA=="
        assertEquals(1.0, video.playbackRate)
        video.remove()
    }

    @Test fun aSpeedChangeAlsoSurvivesTheNextLoad() {
        val video = video()
        video.src = "data:video/webm;base64,AA=="
        video.playAtSpeed(2.0)
        video.src = "data:video/webm;base64,AA==?again"
        assertEquals(2.0, video.playbackRate)
        video.remove()
    }

    @Test fun aSpeedOutsideTheMenuIsKeptWithinTheMenusRange() {
        val video = video()
        video.playAtSpeed(8.0)
        assertEquals(2.0, video.defaultPlaybackRate)
        assertEquals(2.0, video.playbackRate)
        video.playAtSpeed(0.1)
        assertEquals(0.25, video.defaultPlaybackRate)
        assertEquals(0.25, video.playbackRate)
        video.remove()
    }
}
