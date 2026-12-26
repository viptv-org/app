@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SubtitleCandidate
import org.w3c.dom.HTMLTrackElement
import org.w3c.dom.HTMLVideoElement
import org.w3c.dom.TextTrackMode
import org.w3c.dom.SHOWING
import org.w3c.dom.DISABLED
import org.w3c.dom.TextTrack
import kotlin.test.*

class BrowserSubtitleTimingTest {
    @Test fun providerOffsetsUseCanonicalCuesOnTheExactShowingTrack() {
        val video = document.createElement("video") as HTMLVideoElement
        val provider = document.createElement("track") as HTMLTrackElement
        val embedded = addBrowserFixtureCues(video, provider)
        val proof = assertNotNull(browserCaptionProof(provider))
        assertEquals(listOf(SubtitleCueInterval(1_000_000, 2_000_000)), proof.intervals)
        assertEquals(BROWSER_TIMING_APPLIED, retimeBrowserSubtitles(video, provider, origin = 0.0, delay = 0.4))
        assertEquals(1.4, browserFixtureStart(provider))
        assertEquals(1.0, browserTrackFixtureStart(embedded))
        assertEquals(BROWSER_TIMING_APPLIED, retimeBrowserSubtitles(video, provider, origin = 0.0, delay = -0.1))
        assertEquals(0.9, browserFixtureStart(provider))
        assertEquals(BROWSER_TIMING_APPLIED, retimeBrowserSubtitles(video, provider, origin = 0.0, delay = 0.0))
        assertEquals(1.0, browserFixtureStart(provider))
        provider.remove()
        assertEquals(BROWSER_TIMING_WAITING, retimeBrowserSubtitles(video, provider, origin = 0.0, delay = 0.4))
        assertEquals(1.0, browserTrackFixtureStart(embedded))
    }

    @Test fun missingCuesNeverAcknowledgeAnAutomaticCorrection() {
        val video = document.createElement("video") as HTMLVideoElement
        val provider = document.createElement("track") as HTMLTrackElement
        markBrowserProviderTrack(provider)
        video.appendChild(provider)
        provider.track.mode = TextTrackMode.SHOWING
        assertNull(browserCaptionProof(provider))
        assertEquals(BROWSER_TIMING_WAITING, retimeBrowserSubtitles(video, provider, origin = 0.0, delay = 1.0))
    }

    @Test fun anUnconfirmedProviderOrEmbeddedSelectionRestoresBrowserModesAndHlsDisplay() {
        val video = document.createElement("video") as HTMLVideoElement
        val provider = document.createElement("track") as HTMLTrackElement
        val embedded = addBrowserFixtureCues(video, provider)
        provider.track.mode = TextTrackMode.DISABLED
        val hls = browserFixtureSubtitleDisplay(true)
        lockBrowserMode(provider.track)
        assertFalse(selectBrowserSubtitle(video, provider, -1, hls))
        assertEquals(TextTrackMode.SHOWING, embedded.mode)
        assertTrue(hls.subtitleDisplay)

        unlockBrowserMode(provider.track)
        assertTrue(selectBrowserSubtitle(video, provider, -1, hls))
        lockBrowserMode(embedded)
        assertFalse(selectBrowserSubtitle(video, null, 1, hls))
        assertEquals(TextTrackMode.SHOWING, provider.track.mode)
        assertFalse(hls.subtitleDisplay)
    }

    @Test fun definitiveManualRefusalsHoldTheLastOffsetAndRetryForProviderAndEmbeddedCues() {
        for (fromProvider in listOf(false, true)) {
            val video = document.createElement("video") as HTMLVideoElement
            val provider = document.createElement("track") as HTMLTrackElement
            val embedded = addBrowserFixtureCues(video, provider)
            val target = provider.takeIf { fromProvider }
            val track = target?.track ?: embedded
            assertTrue(selectBrowserSubtitle(video, target, if (fromProvider) -1 else 1, null))
            val session = SubtitleSyncSession().apply {
                selectTrack(SubtitleSyncIdentity("media", "audio", "subtitle"), providerTrack = fromProvider)
                manualDelay(100_000)
            }
            renderBrowserSubtitleTiming(session, video, target, 0)
            assertEquals(100_000L, session.ui.value.appliedUs)

            lockBrowserCue(track)
            session.manualDelay(3_000_000)
            renderBrowserSubtitleTiming(session, video, target, 0)
            assertTrue(session.ui.value.failed)
            assertEquals(100_000L, session.ui.value.appliedUs)
            assertEquals(1.1, browserTrackFixtureStart(track))
            assertEquals(2.1, browserTrackFixtureEnd(track))

            unlockBrowserCue(track)
            session.retry()
            renderBrowserSubtitleTiming(session, video, target, 0)
            assertFalse(session.ui.value.failed)
            assertEquals(3_000_000L, session.ui.value.appliedUs)
            assertEquals(4.0, browserTrackFixtureStart(track))
        }
    }

    @Test fun browserHashesTheCanonicalCaptionText() = runTest {
        assertEquals("5cbfae5b241adda7f012cad8a4ca286864192ecb636fec8d5ff76dbd478dfbc2",
            browserCaptionDigest("canonical caption"))
    }

    @Test fun browserAppliesAnAcknowledgedManualOffsetAfterVerifiedReattachment() = runTest {
        val original = SubtitleCandidate("previous", "provider", "en", "Dialogue")
        val restored = original.copy(id = "fresh")
        val release = PlaybackTimingRelease("profile", MediaIdentity("movie", "movie", emptyList()), "metadata",
            "source-provider", "title-release", "verified-fingerprint")
        fun input(id: String, caption: SubtitleCandidate) = PlaybackInput(id, "https://media.example/movie.m3u8",
            providerSubtitles = listOf(caption), subtitleContent = { "canonical caption".encodeToByteArray() }).apply {
            timingRelease = release
            gatewayAudioIdentity = GatewayAudioIdentity(3, "ja")
        }
        val old = input("old", original)
        old.loadProviderSubtitle(original.id)
        old.reportTimingTracks(PlaybackTracks(subtitles = old.providerTracks(original.id)))
        old.subtitleSync.manualDelay(500_000)
        old.subtitleSync.subtitleTimeUs(1_000_000)

        val fresh = input("fresh", restored)
        fresh.restoreTrackChoices(old.trackChoicesForReopen())
        fresh.reportTimingTracks(PlaybackTracks(subtitles = fresh.providerTracks(null)))
        val command = assertNotNull(fresh.restoreProviderCommand())
        assertEquals(fresh.providerTrackId(restored.id), command.id)
        assertTrue(fresh.permitsProviderRestore(command.providerRestore, restored.id))
        fresh.loadProviderSubtitle(restored.id, assertNotNull(command.providerRestore))
        val video = document.createElement("video") as HTMLVideoElement
        val provider = document.createElement("track") as HTMLTrackElement
        addBrowserFixtureCues(video, provider)
        assertTrue(selectBrowserSubtitle(video, provider, -1, null))
        fresh.reportTimingTracks(PlaybackTracks(subtitles = fresh.providerTracks(restored.id)))
        assertTrue(fresh.subtitleSync.ui.value.applying)
        assertEquals(0L, fresh.subtitleSync.ui.value.appliedUs)
        renderBrowserSubtitleTiming(fresh.subtitleSync, video, provider, 0)
        assertEquals(1.5, browserFixtureStart(provider))
        assertEquals(500_000L, fresh.subtitleSync.ui.value.appliedUs)
        assertFalse(fresh.permitsProviderRestore(command.providerRestore, restored.id))
    }

    @Test fun lateCuesLeaveTheRequestPendingInsteadOfFailingImmediately() {
        val video = document.createElement("video") as HTMLVideoElement
        val provider = document.createElement("track") as HTMLTrackElement
        video.appendChild(provider)
        markBrowserProviderTrack(provider)
        provider.track.mode = TextTrackMode.SHOWING
        val session = SubtitleSyncSession().apply {
            selectTrack(SubtitleSyncIdentity("media", "audio", "subtitle"), providerTrack = true)
            manualDelay(100_000)
        }
        renderBrowserSubtitleTiming(session, video, provider, 0)
        assertTrue(session.ui.value.applying)
        assertFalse(session.ui.value.failed)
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


@JsFun("enabled => ({subtitleDisplay: enabled})")
private external fun browserFixtureSubtitleDisplay(enabled: Boolean): Hls

@JsFun("track => { Object.defineProperty(track, 'mode', { configurable: true, get: () => 'disabled' }); }")
private external fun lockBrowserMode(track: TextTrack)

@JsFun("track => { delete track.mode; }")
private external fun unlockBrowserMode(track: TextTrack)

@JsFun("""track => {
    const cue = track.cues[0];
    const start = cue.startTime;
    Object.defineProperty(cue, 'startTime', { configurable: true, get: () => start });
}""")
private external fun lockBrowserCue(track: TextTrack)

@JsFun("track => { delete track.cues[0].startTime; }")
private external fun unlockBrowserCue(track: TextTrack)

@JsFun("track => track.cues[0].endTime")
private external fun browserTrackFixtureEnd(track: TextTrack): Double
