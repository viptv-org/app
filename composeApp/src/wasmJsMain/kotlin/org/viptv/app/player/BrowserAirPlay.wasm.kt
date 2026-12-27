@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

import kotlinx.serialization.json.*
import org.viptv.app.components.DomListeners
import org.w3c.dom.HTMLVideoElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.EventTarget

internal class BrowserVideoElement(val video: HTMLVideoElement) : AirPlayElement {
    var subtitle: PlaybackTrack? = null
    var audio: PlaybackTrack? = null
    private val route = DomListeners()
    private var followed = false

    fun follow(airPlay: PlayerAirPlay) {
        if (followed) return
        followed = true
        route.on(video, "webkitplaybacktargetavailabilitychanged") { airPlay.available = airPlayTargetAvailable(it) }
        route.on(video, "webkitcurrentplaybacktargetiswirelesschanged") { airPlay.wirelessChanged(playsOnAirPlay(video)) }
    }

    fun leaveRoute() = route.clear()

    override fun release() {
        leaveRoute()
        video.pause(); video.removeAttribute("src"); video.load()
        video.parentNode?.removeChild(video)
    }
}

@JsFun("""() => typeof HTMLVideoElement !== 'undefined' &&
  typeof HTMLVideoElement.prototype.webkitShowPlaybackTargetPicker === 'function' &&
  'webkitCurrentPlaybackTargetIsWireless' in HTMLVideoElement.prototype""")
internal external fun browserOffersAirPlay(): Boolean

@JsFun("""(video) => video.webkitCurrentPlaybackTargetIsWireless === true""")
internal external fun playsOnAirPlay(video: HTMLVideoElement): Boolean

@JsFun("""(event) => event.availability === 'available'""")
private external fun airPlayTargetAvailable(event: Event): Boolean

@JsFun("""(video) => { try { video.webkitShowPlaybackTargetPicker(); } catch (_) {} }""")
internal external fun showAirPlayPicker(video: HTMLVideoElement)

@JsFun("""(video, seconds) => {
  const ranges = video.seekable;
  for (let i = 0; i < ranges.length; i++) if (seconds >= ranges.start(i) && seconds <= ranges.end(i)) return true;
  return false;
}""")
internal external fun browserCanSeek(video: HTMLVideoElement, seconds: Double): Boolean

@JsFun("""(video) => video.audioTracks || null""")
internal external fun nativeAudioTrackList(video: HTMLVideoElement): EventTarget?

@JsFun("""(video) => JSON.stringify(Array.from(video.audioTracks || []).map((track, id) => ({
  id, label: track.label || null, language: track.language || null, enabled: track.enabled === true
})))""")
private external fun nativeAudioTracksJson(video: HTMLVideoElement): String

internal fun readNativeAudioTracks(video: HTMLVideoElement): List<PlaybackTrack> =
    Json.parseToJsonElement(nativeAudioTracksJson(video)).jsonArray.map { value ->
        val item = value.jsonObject
        val id = item.getValue("id").jsonPrimitive.int
        audioTrack(id, id + 1, item["label"]?.jsonPrimitive?.contentOrNull, item["language"]?.jsonPrimitive?.contentOrNull, null,
            item.getValue("enabled").jsonPrimitive.boolean)
    }

@JsFun("""(video, id) => { Array.from(video.audioTracks || []).forEach((track, index) => { track.enabled = index === id; }); }""")
internal external fun selectNativeAudioTrack(video: HTMLVideoElement, id: Int)
