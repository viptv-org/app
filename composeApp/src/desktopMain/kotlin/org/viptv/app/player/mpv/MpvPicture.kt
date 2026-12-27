package org.viptv.app.player.mpv

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

internal enum class MpvPicture { None, Selected, Undecodable }

// mpv plays the sound of a file whose video it can't decode and leaves that video track unselected.
internal fun mpvPicture(tracks: List<JsonObject>, videoOff: Boolean): MpvPicture {
    fun JsonObject.has(flag: String) = this[flag]?.jsonPrimitive?.booleanOrNull == true
    val videos = tracks.filter { it["type"]?.jsonPrimitive?.contentOrNull == "video" && !it.has("albumart") }
    return when {
        videos.any { it.has("selected") } -> MpvPicture.Selected
        videos.isEmpty() || videoOff -> MpvPicture.None
        else -> MpvPicture.Undecodable
    }
}
