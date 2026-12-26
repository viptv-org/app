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

@JsFun("""(video, origin, delay) => {
    const track = Array.from(video.textTracks).find(t => t.mode === 'showing' && (t.kind === 'subtitles' || t.kind === 'captions'));
    if (!track || !track.cues) return false;
    const cues = track.cues;
    if (cues.length > 20000) return false;
    const canon = track.viptvCanonicalCues ??= new WeakMap();
    try {
        for (const cue of Array.from(cues)) {
            let original = canon.get(cue);
            if (!original) { original = [cue.startTime, cue.endTime]; canon.set(cue, original); }
            const rebased = (track.viptvProvider ? origin : 0) - delay;
            const start = Math.max(0, original[0] - rebased);
            const end = Math.max(start, original[1] - rebased);
            if (cue.startTime !== start || cue.endTime !== end) {
                if (start > cue.endTime) cue.endTime = end;
                cue.startTime = start;
                cue.endTime = end;
            }
        }
        return true;
    } catch (_) { return false; }
}""")
internal external fun retimeBrowserSubtitles(video: HTMLVideoElement, origin: Double, delay: Double): Boolean
