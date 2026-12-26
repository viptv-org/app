@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

import kotlinx.serialization.json.*
import org.w3c.dom.HTMLTrackElement
import org.w3c.dom.HTMLVideoElement

internal fun readBrowserEmbeddedTracks(video: HTMLVideoElement): List<PlaybackTrack> =
    Json.parseToJsonElement(embeddedTracksJson(video)).jsonArray.mapIndexed { ordinal, value ->
        val track = value.jsonObject
        embeddedSubtitleTrack(track.getValue("id").jsonPrimitive.int, ordinal + 1,
            track["label"]?.jsonPrimitive?.contentOrNull, track["language"]?.jsonPrimitive?.contentOrNull,
            track.getValue("selected").jsonPrimitive.boolean, forced = false, default = false)
    }

@JsFun("""video => JSON.stringify(Array.from(video.textTracks).map((track, id) => ({
    id, kind: track.kind, label: track.label, language: track.language, selected: track.mode === 'showing', provider: !!track.viptvProvider
})).filter(track => !track.provider && (track.kind === 'subtitles' || track.kind === 'captions')))""")
private external fun embeddedTracksJson(video: HTMLVideoElement): String

@JsFun("""(video, provider, embeddedId, hls) => {
    const captions = track => ['subtitles', 'captions'].includes(track.kind);
    const tracks = Array.from(video.textTracks).filter(captions);
    const chosen = provider ? provider.track : embeddedId >= 0 ? video.textTracks[embeddedId] : null;
    if ((provider || embeddedId >= 0) && (!tracks.includes(chosen) || !!chosen.viptvProvider !== !!provider)) return false;
    const previous = tracks.map(track => [track, track.mode]);
    const display = hls?.subtitleDisplay;
    const wantsEmbedded = embeddedId >= 0;
    const mode = track => track === chosen ? 'showing' : 'disabled';
    try {
        if (hls) hls.subtitleDisplay = wantsEmbedded;
        if (chosen) chosen.mode = 'showing';
        if (chosen && chosen.mode !== 'showing') throw Error('Caption selection refused');
        for (const track of tracks) if (track !== chosen) track.mode = 'disabled';
        if ((hls && hls.subtitleDisplay !== wantsEmbedded) ||
            !Array.from(video.textTracks).filter(captions).every(track => track.mode === mode(track))) {
            throw Error('Caption selection refused');
        }
        return true;
    } catch (_) {
        try { if (hls) hls.subtitleDisplay = display; } catch (_) {}
        for (const [track, original] of previous) {
            try { track.mode = original; } catch (_) {}
        }
        return false;
    }
}""")
internal external fun selectBrowserSubtitle(video: HTMLVideoElement, provider: HTMLTrackElement?, embeddedId: Int, hls: Hls?): Boolean

@JsFun("(element) => { element.track.viptvProvider = true; }")
internal external fun markBrowserProviderTrack(element: HTMLTrackElement)

internal data class BrowserCaptionProof(val intervals: List<SubtitleCueInterval>, val sample: List<String>)

internal fun browserCaptionProof(element: HTMLTrackElement): BrowserCaptionProof? =
    Json.parseToJsonElement(browserCaptionProofJson(element)).takeUnless { it == JsonNull }?.jsonArray?.let { cues ->
        val timing = cues.map { item ->
            val pair = item.jsonArray
            val start = pair[0].jsonPrimitive.long
            val end = pair[1].jsonPrimitive.long
            if (start < 0 || end <= start) return null
            SubtitleCueInterval(start, end)
        }
        BrowserCaptionProof(timing, cues.mapNotNull { it.jsonArray.getOrNull(2)?.jsonPrimitive?.contentOrNull })
    }

@JsFun("""element => {
    const cues = element.track.cues;
    if (!cues || !cues.length || cues.length > 8192) return 'null';
    const stride = Math.max(1, Math.floor(cues.length / 64));
    const proof = [];
    for (let i = 0; i < cues.length; i++) {
        const cue = cues[i];
        if (!Number.isFinite(cue.startTime) || !Number.isFinite(cue.endTime) || cue.endTime > 86400 ||
            typeof cue.text !== 'string') return 'null';
        const timing = [Math.round(cue.startTime * 1e6), Math.round(cue.endTime * 1e6)];
        if (i % stride === 0) timing.push((cue.getCueAsHTML?.().textContent || cue.text).slice(0, 256));
        proof.push(timing);
    }
    return JSON.stringify(proof);
}""")
private external fun browserCaptionProofJson(element: HTMLTrackElement): String

@JsFun("""element => element.track.mode === 'showing' && element.track.activeCues?.length === 0""")
internal external fun browserProviderCueGap(element: HTMLTrackElement): Boolean

internal const val BROWSER_TIMING_WAITING = 0
internal const val BROWSER_TIMING_APPLIED = 1
internal const val BROWSER_TIMING_REFUSED = 2

internal fun renderBrowserSubtitleTiming(
    session: SubtitleSyncSession, video: HTMLVideoElement, provider: HTMLTrackElement?, timelineOffsetMillis: Long,
) {
    val titleUs = (video.currentTime * 1_000_000).toLong() + timelineOffsetMillis * 1000
    val request = session.renderTiming(titleUs, provider?.let(::browserProviderCueGap) == true)
    when (retimeBrowserSubtitles(video, provider, timelineOffsetMillis / 1000.0, request.timing.effectiveUs(titleUs) / 1_000_000.0)) {
        BROWSER_TIMING_APPLIED -> session.rendered(request, titleUs)
        BROWSER_TIMING_REFUSED -> {
            val automatic = request.timing.correction != null && request.timing.manualUs == null && session.ui.value.applying
            session.refused(request)
            if (automatic) session.analysisFailed(session.epoch)
        }
    }
}

@JsFun("""(video, provider, origin, delay) => {
    const tracks = Array.from(video.textTracks);
    const eligible = track => track.mode === 'showing' && ['subtitles', 'captions'].includes(track.kind);
    const track = provider ? provider.track : tracks.find(t => !t.viptvProvider && eligible(t));
    if (!track || !tracks.includes(track) || !eligible(track) || !track.cues) return 0;
    const cues = track.cues;
    if (!cues.length) return 0;
    if (cues.length > 20000) return 2;
    const state = track.viptvTiming ??= { canon: new WeakMap() };
    const delta = delay - (provider ? origin : 0);
    if (provider && state.delta === delta && state.count === cues.length) return 1;
    const changed = [];
    try {
        for (const cue of Array.from(cues)) {
            let original = state.canon.get(cue);
            if (!original) {
                original = [cue.startTime, cue.endTime];
                state.canon.set(cue, original);
            }
            const start = Math.max(0, original[0] + delta);
            const end = Math.max(start, original[1] + delta);
            if (cue.startTime !== start || cue.endTime !== end) {
                changed.push([cue, cue.startTime, cue.endTime]);
                if (start > cue.endTime) cue.endTime = end;
                cue.startTime = start;
                cue.endTime = end;
                if (cue.startTime !== start || cue.endTime !== end) throw Error('Caption timing unavailable');
            }
        }
        state.delta = delta;
        state.count = cues.length;
        return 1;
    } catch (_) {
        for (const [cue, start, end] of changed) {
            try { if (start > cue.endTime) cue.endTime = end; } catch (_) {}
            try { if (cue.startTime !== start) cue.startTime = start; } catch (_) {}
            try { if (cue.endTime !== end) cue.endTime = end; } catch (_) {}
        }
        return 2;
    }
}""")
internal external fun retimeBrowserSubtitles(video: HTMLVideoElement, provider: HTMLTrackElement?, origin: Double, delay: Double): Int
