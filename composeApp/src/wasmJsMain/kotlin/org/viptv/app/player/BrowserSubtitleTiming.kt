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

@JsFun("""(video, id) => {
    const chosen = id < 0 ? null : video.textTracks[id];
    if (id >= 0 && (!chosen || chosen.viptvProvider || !['captions', 'subtitles'].includes(chosen.kind))) return false;
    for (const track of video.textTracks) {
        if (track.kind !== 'captions' && track.kind !== 'subtitles') continue;
        track.mode = track === chosen ? 'showing' : 'disabled';
    }
    return !chosen || chosen.mode === 'showing';
}""")
internal external fun selectBrowserEmbedded(video: HTMLVideoElement, id: Int): Boolean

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

@JsFun("""(video, provider, origin, delay) => {
    const tracks = Array.from(video.textTracks);
    const eligible = track => track.mode === 'showing' && ['subtitles', 'captions'].includes(track.kind);
    const track = provider ? provider.track : tracks.find(t => !t.viptvProvider && eligible(t));
    if (!track || !tracks.includes(track) || !eligible(track) || !track.cues) return false;
    const cues = track.cues;
    if (!cues.length || cues.length > 20000) return false;
    const state = track.viptvTiming ??= { canon: new WeakMap() };
    const delta = delay - (provider ? origin : 0);
    if (provider && state.delta === delta && state.count === cues.length) return true;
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
        return true;
    } catch (_) {
        for (const [cue, start, end] of changed) {
            try {
                if (start > cue.endTime) cue.endTime = end;
                cue.startTime = start;
                cue.endTime = end;
            } catch (_) {}
        }
        return false;
    }
}""")
internal external fun retimeBrowserSubtitles(video: HTMLVideoElement, provider: HTMLTrackElement?, origin: Double, delay: Double): Boolean
