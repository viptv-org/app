@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

import kotlinx.serialization.json.*
import org.w3c.dom.HTMLVideoElement

internal fun readBrowserAudioTracks(video: HTMLVideoElement): List<PlaybackTrack> {
    val array = Json.parseToJsonElement(browserAudioTracksJson(video)).jsonArray
    return array.map { track ->
        val item = track.jsonObject
        val id = item.getValue("id").jsonPrimitive.int
        audioTrack(id, id + 1, item["name"]?.jsonPrimitive?.contentOrNull, item["lang"]?.jsonPrimitive?.contentOrNull,
            null, item.getValue("selected").jsonPrimitive.boolean)
    }
}

@JsFun("""video => {
 const tracks = video.audioTracks;
 if (!tracks) return '[]';
 return JSON.stringify(Array.from(tracks).map((t, i) => ({ id: i, name: t.label || null, lang: t.language || null, selected: t.enabled === true })));
}""")
private external fun browserAudioTracksJson(video: HTMLVideoElement): String

@JsFun("""(video, id) => {
 const tracks = video.audioTracks;
 if (!tracks || id < 0 || id >= tracks.length) return false;
 for (let i = 0; i < tracks.length; i++) tracks[i].enabled = i === id;
 return tracks[id].enabled === true;
}""")
internal external fun selectBrowserAudioTrack(video: HTMLVideoElement, id: Int): Boolean
