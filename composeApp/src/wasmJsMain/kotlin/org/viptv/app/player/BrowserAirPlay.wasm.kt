@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

import kotlinx.serialization.json.*
import org.w3c.dom.HTMLVideoElement
import org.w3c.dom.events.Event

@JsFun("""(video) => typeof video.webkitShowPlaybackTargetPicker === 'function' &&
  typeof video.webkitCurrentPlaybackTargetIsWireless === 'boolean'""")
internal external fun browserAirPlaySupported(video: HTMLVideoElement): Boolean

@JsFun("""(video) => video.webkitCurrentPlaybackTargetIsWireless === true""")
internal external fun browserAirPlayIsWireless(video: HTMLVideoElement): Boolean

@JsFun("""(event) => event && event.availability === 'available'""")
internal external fun browserAirPlayAvailability(event: Event): Boolean

@JsFun("""(video) => { try { video.webkitShowPlaybackTargetPicker(); } catch (_) {} }""")
internal external fun browserAirPlayShowPicker(video: HTMLVideoElement)

@JsFun("""(video, disabled) => { try { video.webkitWirelessVideoPlaybackDisabled = disabled; } catch (_) {} }""")
internal external fun browserAirPlayDisable(video: HTMLVideoElement, disabled: Boolean)

@JsFun("""(video) => {
  const ranges = video.seekable;
  if (!ranges || !ranges.length) return -1;
  const end = ranges.end(ranges.length - 1);
  return Number.isFinite(end) ? Math.round(end * 1000) : -1;
}""")
internal external fun browserSeekableEndMillis(video: HTMLVideoElement): Double

@JsFun("""(video) => JSON.stringify(Array.from(video.audioTracks || []).map((track, id) => ({
  id, label: track.label || null, language: track.language || null, enabled: track.enabled === true
})))""")
private external fun nativeAudioTracksJson(video: HTMLVideoElement): String

internal fun readNativeAudioTracks(video: HTMLVideoElement): List<PlaybackTrack> =
    runCatching { Json.parseToJsonElement(nativeAudioTracksJson(video)).jsonArray }.getOrDefault(emptyList()).map { value ->
        val item = value.jsonObject
        val id = item.getValue("id").jsonPrimitive.int
        val label = item["label"]?.jsonPrimitive?.contentOrNull
        val language = item["language"]?.jsonPrimitive?.contentOrNull
        audioTrack(id, id + 1, label, language, null, item.getValue("enabled").jsonPrimitive.boolean)
    }

@JsFun("""(video, id) => {
  const tracks = Array.from(video.audioTracks || []);
  tracks.forEach((track, index) => { track.enabled = index === id; });
}""")
internal external fun selectNativeAudioTrack(video: HTMLVideoElement, id: Int)

@JsFun("""(video, mode, language, name, providerId) => {
  const tracks = Array.from(video.textTracks).filter(track => ['subtitles', 'captions'].includes(track.kind));
  const provider = tracks.filter(track => !!track.viptvProvider);
  const playlist = tracks.filter(track => !track.viptvProvider);
  const low = value => (value || '').toLowerCase();
  const wantedLanguage = low(language);
  const wantedName = (name || '').trim();
  if (mode === 'Provider') {
    playlist.forEach(track => { track.mode = 'disabled'; });
    const match = provider.find(track => providerId && track.viptvProviderId === providerId)
      || provider.find(track => wantedLanguage && low(track.language) === wantedLanguage)
      || provider.find(track => wantedName && (track.label || '').trim() === wantedName)
      || provider[0];
    provider.forEach(track => { track.mode = track === match ? 'showing' : 'disabled'; });
  } else if (mode === 'Playlist') {
    provider.forEach(track => { track.mode = 'disabled'; });
    const match = playlist.find(track => wantedLanguage && low(track.language) === wantedLanguage)
      || playlist.find(track => wantedName && (track.label || '').trim() === wantedName)
      || playlist[0];
    playlist.forEach(track => { track.mode = track === match ? 'showing' : 'disabled'; });
  } else {
    tracks.forEach(track => { track.mode = 'disabled'; });
  }
}""")
internal external fun selectAirPlaySubtitle(video: HTMLVideoElement, mode: String, language: String, name: String, providerId: String)

@JsFun("""(element, id) => { element.track.viptvProviderId = id; }""")
internal external fun markBrowserProviderTrackId(element: org.w3c.dom.HTMLTrackElement, id: String)
