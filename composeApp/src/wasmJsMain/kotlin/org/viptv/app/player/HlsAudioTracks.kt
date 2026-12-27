@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

import kotlinx.serialization.json.*

internal fun readHlsAudioTracks(hls: Hls): List<PlaybackTrack> {
    val array = Json.parseToJsonElement(hlsAudioTracksJson(hls)).jsonArray
    return array.map { track ->
        val item = track.jsonObject
        val id = item.getValue("id").jsonPrimitive.int
        audioTrack(id, id + 1, item["name"]?.jsonPrimitive?.contentOrNull, item["lang"]?.jsonPrimitive?.contentOrNull,
            item["channels"]?.jsonPrimitive?.contentOrNull?.substringBefore('/')?.toIntOrNull(), item.getValue("current").jsonPrimitive.boolean)
    }
}

@JsFun("""(hls) => { const tracks = hls.audioTracks || []; const current = hls.audioTrack;
 return JSON.stringify(tracks.map((t, i) => ({ id: i, name: t.name || null, lang: t.lang || null, channels: t.channels || null, current: i === current }))); }""")
internal external fun hlsAudioTracksJson(hls: Hls): String

@JsFun("""(hls, id) => { hls.audioTrack = id; }""")
internal external fun selectHlsAudioTrack(hls: Hls, id: Int)

@JsFun("""(hls, event, callback) => { const listener = () => callback(); hls.on(event, listener); return listener; }""")
internal external fun listenForHlsEvent(hls: Hls, event: String, callback: () -> Unit): JsAny

@JsFun("""(hls, event, video, callback) => {
  const signals = ['canplay', 'playing', 'seeked'];
  const started = () => {
    if (video.seeking || video.readyState < 3) return;
    signals.forEach((name) => video.removeEventListener(name, started));
    callback();
  };
  const listener = (_, data) => {
    if (data.tracks.video || data.tracks.audiovideo) return;
    signals.forEach((name) => video.addEventListener(name, started));
    started();
  };
  hls.on(event, listener);
  return listener;
}""")
internal external fun listenForSoundOnlyStart(hls: Hls, event: String, video: org.w3c.dom.HTMLVideoElement, callback: () -> Unit): JsAny

@JsFun("""(hls, event, callback) => { const listener = (_, data) => callback(data?.details?.live === false); hls.on(event, listener); return listener; }""")
internal external fun listenForHlsEnd(hls: Hls, event: String, callback: (Boolean) -> Unit): JsAny

@JsFun("""(hls, event, listener) => { hls.off(event, listener); }""")
internal external fun removeHlsListener(hls: Hls, event: String, listener: JsAny)
@JsFun("""(hls, event, callback) => {
 const listener = (_, data) => {
   const fragments = data?.details?.fragments || [];
   const first = fragments[0];
   const retained = first?.sn === 0 && fragments.every((f, index) => f.sn === index && f.cc === first.cc && !f.initSegment &&
       !f.encrypted && f.duration > 0 && f.duration <= 10 && /\.ts(?:[?#]|$)/i.test(f.relurl || ''));
   callback(retained === true);
 };
 hls.on(event, listener);
 return listener;
}""")
internal external fun listenForRetainedHlsAudio(hls: Hls, event: String, callback: (Boolean) -> Unit): JsAny
