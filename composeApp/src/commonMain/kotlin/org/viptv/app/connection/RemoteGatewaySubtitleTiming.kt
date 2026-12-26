package org.viptv.app.connection

import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLPathPart
import kotlinx.serialization.json.*
import org.viptv.app.player.*

internal fun RemoteConnection.gatewaySubtitleTiming(id: String, delivery: JsonObject): GatewaySubtitleLease? {
    if (!browserSession) return null
    val audio = runCatching { gatewaySubtitleAudio(delivery) }.getOrNull() ?: return null
    return GatewaySubtitleLease(audio, RemoteGatewaySubtitleTransport(this, id))
}

internal fun gatewaySubtitleAudio(delivery: JsonObject): GatewaySubtitleAudio? {
    if (delivery["kind"]?.jsonPrimitive?.contentOrNull != "gateway" ||
        delivery["format"]?.jsonPrimitive?.contentOrNull != "hls" ||
        delivery["mode"]?.jsonPrimitive?.contentOrNull !in setOf("remux", "transcode") ||
        delivery["audio_mode"]?.jsonPrimitive?.contentOrNull !in setOf("copy", "encode") ||
        delivery["live"]?.jsonPrimitive?.booleanOrNull != false ||
        delivery["timeline_offset_seconds"]?.jsonPrimitive?.doubleOrNull != 0.0 ||
        delivery["duration"]?.jsonPrimitive?.doubleOrNull?.let { it.isFinite() && it >= 62.0 } != true ||
        delivery["external_subtitles_supported"]?.jsonPrimitive?.booleanOrNull != true) return null
    val audio = delivery["selected_audio"] as? JsonObject ?: return null
    val ordinal = audio["output_audio_ordinal"]?.jsonPrimitive?.intOrNull?.takeIf { it == 0 } ?: return null
    val input = audio["input_index"]?.jsonPrimitive?.intOrNull ?: return null
    val declared = (delivery["audio_tracks"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: return null
    val selected = declared.singleOrNull { it["selected"]?.jsonPrimitive?.booleanOrNull == true } ?: return null
    if (selected["input_index"]?.jsonPrimitive?.intOrNull != input) return null
    return GatewaySubtitleAudio(ordinal, audio["language"]?.jsonPrimitive?.contentOrNull, allowMuxed = true)
}

internal fun gatewaySubtitleRecord(value: JsonObject): GatewaySubtitleRecord {
    fun text(key: String) = requireNotNull(value[key]?.jsonPrimitive?.contentOrNull)
    fun identifier(key: String) = text(key).also {
        require(it.length in 1..128 && it.all { char -> char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "_-" })
    }
    require(value["version"]?.jsonPrimitive?.intOrNull == 1 && text("algorithm_version") == "activity-offset-affine-v1")
    val state = when (text("state")) {
        "observing" -> SubtitleSyncAvailability.Observing
        "accepted" -> SubtitleSyncAvailability.Accepted
        "ambiguous" -> SubtitleSyncAvailability.Ambiguous
        "unavailable" -> if ((value["reason"] as? JsonPrimitive)?.contentOrNull == "retained_audio_or_worker_unavailable")
            SubtitleSyncAvailability.RetainedAudioUnavailable else SubtitleSyncAvailability.Unavailable
        else -> error("Unsupported subtitle timing state")
    }
    val timing = if (state == SubtitleSyncAvailability.Accepted) {
        val raw = value.getValue("correction").jsonObject
        val scale = requireNotNull(raw["scale"]?.jsonPrimitive?.doubleOrNull)
        val offset = requireNotNull(raw["offsetUs"]?.jsonPrimitive?.longOrNull)
        val anchor = requireNotNull(raw["anchorUs"]?.jsonPrimitive?.longOrNull)
        if (scale == 1.0) SubtitleCorrection(anchor, offset) else null
    } else null
    val revision = requireNotNull(value["revision"]?.jsonPrimitive?.longOrNull).also { require(it > 0) }
    return GatewaySubtitleRecord(identifier("playback_generation"), revision, identifier("media_identity"), identifier("audio_identity"),
        identifier("subtitle_hash"), requireNotNull(value["manual"]?.jsonPrimitive?.booleanOrNull), state, timing)
}

private class RemoteGatewaySubtitleTransport(private val remote: RemoteConnection, id: String) : GatewaySubtitleTransport {
    private val playback = "/api/playback/${id.encodeURLPathPart()}"
    private val sync = "$playback/subtitle-sync"

    override suspend fun attach(id: String): GatewayCaptionAsset {
        val value = remote.call("$playback/subtitles", HttpMethod.Post, selection(id)).jsonObject
        check(value["format"]?.jsonPrimitive?.contentOrNull == "srt" &&
            value["timeline_offset_seconds"]?.jsonPrimitive?.doubleOrNull == 0.0)
        val vtt = value.getValue("canonical_vtt").jsonPrimitive.content.also { require(it.length <= GATEWAY_CAPTION_BYTES) }
        return GatewayCaptionAsset(vtt, value.getValue("subtitle_hash").jsonPrimitive.content)
    }

    override suspend fun start(id: String): GatewaySubtitleRecord =
        gatewaySubtitleRecord(remote.call(sync, HttpMethod.Post, selection(id)).jsonObject)

    override suspend fun read(): GatewaySubtitleRecord = gatewaySubtitleRecord(remote.call(sync).jsonObject)

    override suspend fun stop(generation: String) {
        remote.call(sync, HttpMethod.Delete, buildJsonObject { put("playback_generation", generation) })
    }

    private fun selection(id: String) = buildJsonObject { put("subtitle_id", id) }
}
