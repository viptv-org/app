@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

import kotlinx.browser.document
import org.w3c.dom.HTMLTrackElement
import org.w3c.dom.HTMLVideoElement
import org.w3c.dom.TextTrackMode
import org.w3c.dom.SHOWING
import org.w3c.dom.TextTrack
import kotlin.test.*

class BrowserSubtitleTimingTest {
    @Test fun providerOffsetsUseCanonicalCuesOnTheExactShowingTrack() {
        val video = document.createElement("video") as HTMLVideoElement
        val provider = document.createElement("track") as HTMLTrackElement
        val embedded = addBrowserFixtureCues(video, provider)
        val proof = assertNotNull(browserCaptionProof(provider))
        assertEquals(listOf(SubtitleCueInterval(1_000_000, 2_000_000)), proof.intervals)
        assertTrue(retimeBrowserSubtitles(video, provider, origin = 0.0, delay = 0.4))
        assertEquals(1.4, browserFixtureStart(provider))
        assertEquals(1.0, browserTrackFixtureStart(embedded))
        assertTrue(retimeBrowserSubtitles(video, provider, origin = 0.0, delay = -0.1))
        assertEquals(0.9, browserFixtureStart(provider))
        assertTrue(retimeBrowserSubtitles(video, provider, origin = 0.0, delay = 0.0))
        assertEquals(1.0, browserFixtureStart(provider))
        provider.remove()
        assertFalse(retimeBrowserSubtitles(video, provider, origin = 0.0, delay = 0.4))
        assertEquals(1.0, browserTrackFixtureStart(embedded))
    }

    @Test fun missingCuesNeverAcknowledgeAnAutomaticCorrection() {
        val video = document.createElement("video") as HTMLVideoElement
        val provider = document.createElement("track") as HTMLTrackElement
        markBrowserProviderTrack(provider)
        video.appendChild(provider)
        provider.track.mode = TextTrackMode.SHOWING
        assertNull(browserCaptionProof(provider))
        assertFalse(retimeBrowserSubtitles(video, provider, origin = 0.0, delay = 1.0))
    }
}

@JsFun("""(video, provider) => {
    video.appendChild(provider);
    provider.track.viptvProvider = true;
    provider.track.mode = 'showing';
    provider.track.addCue(new VTTCue(1, 2, 'Dialogue'));
    const embedded = video.addTextTrack('subtitles', 'English', 'en');
    embedded.mode = 'showing';
    const cue = new VTTCue(1, 2, 'Embedded');
    embedded.addCue(cue);
    return embedded;
}""")
private external fun addBrowserFixtureCues(video: HTMLVideoElement, provider: HTMLTrackElement): TextTrack

@JsFun("provider => provider.track.cues[0].startTime")
private external fun browserFixtureStart(provider: HTMLTrackElement): Double

@JsFun("track => track.cues[0].startTime")
private external fun browserTrackFixtureStart(track: TextTrack): Double
