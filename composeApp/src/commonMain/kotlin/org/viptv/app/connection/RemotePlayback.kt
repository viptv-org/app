@file:OptIn(kotlin.uuid.ExperimentalUuidApi::class)
package org.viptv.app.connection

import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlaybackTrackRestore
import org.viptv.app.player.GatewayAudioIdentity
import org.viptv.app.player.GatewayEmbeddedSubtitleIdentity
import org.viptv.app.player.EmbeddedReopenIntent
import org.viptv.app.player.languageCode
import org.viptv.app.player.timingReleaseToken
import org.viptv.app.state.sourceListKey
import org.viptv.engine.wire.SourceCandidate

internal expect fun playbackClientFacts(): JsonObject

internal const val ANDROID_TV_PLAYBACK_PLATFORM = "android_tv"

private val PLAYBACK_VIDEO_CODECS = listOf("h264", "hevc", "vp9", "av1")
private val PLAYBACK_EXTRA_AUDIO_CODECS = listOf("ac3", "eac3")
private val PLAYBACK_CONTAINERS = listOf("hls_fmp4", "hls_ts")

private data class WireVideoFact(
    val codec: String,
    val maxHeight: Int,
    val maxLevel: Int?,
    val tenBit: Boolean,
    val hdr: List<String>,
)

internal fun enrichPlaybackClientFacts(base: JsonObject, capability: DeviceCapability): JsonObject {
    if (base.castReceiver || "video" in base) return base
    val desktopLocal = base.desktopLocalPlayback

    val baseMaxHeight = (base["max_height"] as? JsonPrimitive)?.intOrNull
    val baseMaxWidth = (base["max_width"] as? JsonPrimitive)?.intOrNull
    val fallbackHeight = wireHeight(baseMaxHeight) ?: 1080

    val supportedVideoByCodec = linkedMapOf<String, VideoCodecSupport>()
    capability.videoCodecs.forEach { entry ->
        if (entry.support != DecodeSupport.SUPPORTED) return@forEach
        val normalized = when (val lower = entry.codec.lowercase()) {
            "avc" -> "h264"
            else -> lower
        }
        if (normalized in PLAYBACK_VIDEO_CODECS && normalized !in supportedVideoByCodec) {
            supportedVideoByCodec[normalized] = entry
        }
    }

    val supportedDisplayHdr = capability.displayHdr
        .filter { it.support == DecodeSupport.SUPPORTED }
        .map { it.hdr.lowercase() }
        .toSet()

    val hdrFormats = buildList {
        if ("hdr10" in supportedDisplayHdr) add("hdr10")
        if ("hlg" in supportedDisplayHdr) add("hlg")
        if (("dv" in supportedDisplayHdr || "dolby_vision" in supportedDisplayHdr) &&
            capability.dolbyVision == DecodeSupport.SUPPORTED
        ) {
            add("dolby_vision")
        }
    }

    val videoEntries = buildList {
        val h264 = supportedVideoByCodec["h264"]
        if (!desktopLocal || capability.videoCodecs.isEmpty() || h264 != null) add(
            WireVideoFact(
                codec = "h264",
                maxHeight = wireHeight(h264?.maxHeight) ?: fallbackHeight,
                maxLevel = h264?.maxLevel?.takeIf { it > 0 },
                tenBit = desktopLocal && h264?.tenBit == true,
                hdr = emptyList(),
            ),
        )
        for (codec in listOf("hevc", "vp9", "av1")) {
            val entry = supportedVideoByCodec[codec] ?: continue
            add(
                WireVideoFact(
                    codec = codec,
                    maxHeight = wireHeight(entry.maxHeight) ?: fallbackHeight,
                    maxLevel = entry.maxLevel?.takeIf { it > 0 },
                    tenBit = entry.tenBit,
                    hdr = if (entry.tenBit) hdrFormats else emptyList(),
                ),
            )
        }
    }

    val supportedAudio = capability.audioCodecs
        .filter { it.support == DecodeSupport.SUPPORTED }
        .map { it.codec.lowercase() }
        .toSet()
    val audioCodecs = if (desktopLocal && capability.audioCodecs.isNotEmpty()) supportedAudio.toList() else buildList {
        add("aac")
        for (codec in PLAYBACK_EXTRA_AUDIO_CODECS) {
            if (codec in supportedAudio) add(codec)
        }
    }

    val raisedHeight = (videoEntries.maxOfOrNull { it.maxHeight } ?: fallbackHeight).coerceAtMost(2160)
    val shouldRaiseBounds = baseMaxHeight != null && raisedHeight > baseMaxHeight
    val effectiveHeight = if (shouldRaiseBounds) raisedHeight else baseMaxHeight
    val effectiveWidth = if (shouldRaiseBounds) {
        maxOf(baseMaxWidth ?: 0, (raisedHeight * 16 + 8) / 9).coerceAtMost(3840)
    } else {
        baseMaxWidth
    }

    return buildJsonObject {
        base.forEach { (key, value) ->
            when (key) {
                "containers", "video", "video_codecs", "audio_codecs" -> {}
                "max_height" -> if (effectiveHeight != null) put("max_height", effectiveHeight) else put(key, value)
                "max_width" -> if (effectiveWidth != null) put("max_width", effectiveWidth) else put(key, value)
                else -> put(key, value)
            }
        }
        if ("max_width" !in base && shouldRaiseBounds && effectiveWidth != null) {
            put("max_width", effectiveWidth)
        }
        putJsonArray("containers") {
            PLAYBACK_CONTAINERS.forEach(::add)
            if (base.androidTvPlayback && videoEntries.any { it.maxLevel != null }) add("mp4")
        }
        putJsonArray("video") {
            videoEntries.forEach { entry ->
                addJsonObject {
                    put("codec", entry.codec)
                    put("max_height", entry.maxHeight)
                    entry.maxLevel?.let { put("max_level", it) }
                    put("ten_bit", entry.tenBit)
                    if (entry.hdr.isNotEmpty()) {
                        putJsonArray("hdr") { entry.hdr.forEach(::add) }
                    }
                }
            }
        }
        putJsonArray("video_codecs") { videoEntries.forEach { add(it.codec) } }
        putJsonArray("audio_codecs") { audioCodecs.forEach(::add) }
    }
}


internal class RemotePlaybackLease(val input: PlaybackInput, val renewSeconds: Long, private val remote: RemoteConnection, val gateway: Boolean = true, val reopensForSeek: Boolean = gateway,
    private val local: LocalTorrentPlayback? = null, val castToken: String? = null, val castArtwork: JsonObject? = null,
    private val admission: PlaybackAdmission? = null, copiedHls: Boolean = false) {
    private val path = "/api/playback/${input.id.encodeURLPathPart()}"
    val convertsVideo = admission?.request?.stringField("conversion") == "video"
    private val browserHls = gateway && reopensForSeek && !input.live && remote.browserSession &&
        admission?.browser == true && admission.native == null
    val canConvertVideo = browserHls && copiedHls && !convertsVideo

    suspend fun reopenWithVideoConversion(connection: RemoteConnection, previous: SourceCandidate, source: SourceCandidate, profile: String,
        positionMillis: Long, tracks: PlaybackTrackRestore?, stage: (String) -> Unit): RemotePlaybackLease {
        val original = requireNotNull(admission).request
        check(browserHls && (canConvertVideo || convertsVideo) && remote === connection &&
            input.profileId == profile && original.stringField("stream_id") == previous.id &&
            (source.id == previous.id || convertsVideo && source.sourceListKey() == previous.sourceListKey()))
        val audio = input.gatewayAudioIdentity?.takeIf { it.verifiedOutput }
        val captionsOff = tracks?.subtitlesDecided == true &&
            (tracks.subtitle == null && tracks.embedded == null || tracks.subtitle?.fromProvider == true)
        val request = buildJsonObject {
            put("stream_id", source.id)
            put("client", original.getValue("client"))
            if (audio != null) put("audio_track", audio.inputIndex)
            else original["audio_language"]?.let { put("audio_language", it) }
            if (captionsOff) put("subtitles_off", true)
            else input.gatewayEmbeddedSubtitleIdentity?.let { put("subtitle_track", it.inputIndex) }
            put("request_id", kotlin.uuid.Uuid.random().toString())
            put("force_gateway", true)
            put("conversion", "video")
            put("position", positionMillis.coerceAtLeast(0) / 1000.0)
            put("resume", false)
        }
        return remote.openPlayback(PlaybackAdmission(request, native = null, canPlayDirect = false), profile, stage)
    }

    suspend fun firstFrame() { if (local != null) local.firstFrame() else if (gateway) remote.call("$path/first-frame", HttpMethod.Post, buildJsonObject {}) }
    suspend fun segments(): List<org.viptv.app.features.player.TvSkipRange> = remote.playbackSegments(input.id)
    suspend fun renew() {
        val stats = input.stats.drain()
        if (local != null) local.renew(stats)
        else {
            val response = remote.withHeartbeatStats(stats) { body -> remote.call("$path/heartbeat", HttpMethod.Post, body) }
            if (admission?.localOnly == true) remote.checkPlaybackRenewal(path, admission, response)
        }
    }
    suspend fun reopenManagedSeek(connection: RemoteConnection, source: SourceCandidate, profile: String, positionMillis: Long,
        tracks: EmbeddedReopenIntent,
        stage: (String) -> Unit): RemotePlaybackLease? {
        val original = admission ?: return null
        val facts = original.request["client"] as? JsonObject ?: return null
        if (remote !== connection || !gateway || !reopensForSeek || input.live || input.localTorrent || local != null ||
            original.localOnly || facts.castReceiver || input.profileId != profile || tracks.release.profile != profile ||
            original.request.stringField("stream_id") != source.id ||
            !tracks.inspectedAudio.verifiedOutput || input.gatewayAudioIdentity != tracks.inspectedAudio ||
            input.gatewayEmbeddedSubtitleIdentity != tracks.inspectedSubtitle) return null
        return remote.openPlayback(source, profile, clientFacts = JsonObject(facts - "native_torrent"), forceGateway = true, positionMillis = positionMillis,
            torrents = null, stage = stage, managedSeekTracks = tracks)
    }

    suspend fun close() {
        try { local?.close() } finally { remote.call(path, HttpMethod.Delete) }
    }
}

internal class PreparedPlaybackLease(
    val id: String,
    val renewSeconds: Long,
    private val remote: RemoteConnection,
    private val profile: String,
    private val admission: PlaybackAdmission,
) {
    private val path = "/api/playback/${id.encodeURLPathPart()}"
    val nativeOnly: Boolean get() = admission.nativeOnly
    suspend fun renew() {
        val response = remote.call("$path/heartbeat", HttpMethod.Post)
        remote.checkPlaybackRenewal(path, admission, response)
    }
    suspend fun release() { remote.call(path, HttpMethod.Delete) }
    suspend fun promote(replaces: String?): RemotePlaybackLease =
        remote.promotePreparedPlayback(id, profile, admission, replaces)
}

internal suspend fun <T> RemoteConnection.withHeartbeatStats(stats: JsonObject?, send: suspend (JsonObject?) -> T): T {
    if (stats == null || heartbeatStatsRejected) return send(null)
    return try { send(buildJsonObject { put("buffering", stats) }) }
    catch (failure: RemoteFailure) {
        if (failure.status != 400) throw failure
        heartbeatStatsRejected = true
        send(null)
    }
}

internal enum class PlaybackRoute { DesktopLocal, Direct, Gateway }

internal class PlaybackAdmission(val request: JsonObject, val native: LocalTorrents?, val canPlayDirect: Boolean, val desktopLocal: Boolean = false,
    val nativeOnly: Boolean = false) {
    private val facts = request["client"] as? JsonObject
    val browser = facts?.stringField("platform") == "web" && !facts.castReceiver
    val localOnly = facts?.allowsGateway != true
    val ios = localOnly && facts?.stringField("platform") == "ios"

    private fun supportsLocalKind(kind: String?): Boolean = kind == "direct" && canPlayDirect ||
        kind == "native_torrent" && native != null

    fun asPlanned(response: JsonObject): PlaybackAdmission =
        if (desktopLocal || (response["plan"] as? JsonObject)?.stringField("kind") != "native_torrent") this
        else PlaybackAdmission(request, native, canPlayDirect, nativeOnly = true)

    fun checkLocalDelivery(response: JsonObject, requirePlan: Boolean = false) {
        val plan = response["plan"] as? JsonObject
        val delivery = response["delivery"] as? JsonObject
        if (nativeOnly) listOfNotNull(plan, delivery).map { it.stringField("kind") }.firstOrNull { it != "native_torrent" }
            ?.let { throw NativeTorrentFailure(detail = "delivery:$it") }
        if (!localOnly) return
        val ready = response.stringField("status") == "ready"
        if ((requirePlan || plan != null) && !supportsLocalKind(plan?.stringField("kind")) ||
            (ready || delivery != null) && !supportsLocalKind(delivery?.stringField("kind"))) {
            throw localDeliveryUnsupported()
        }
    }
}

internal const val GATEWAY_REQUIRED = "gateway_required"
internal const val DESKTOP_PLAYBACK_UNAVAILABLE = "Can’t play this source on this device."

private fun localDeliveryUnsupported() = RemoteFailure(406, DESKTOP_PLAYBACK_UNAVAILABLE, "delivery_unsupported")

private fun JsonObject.stringField(name: String): String? = (get(name) as? JsonPrimitive)?.contentOrNull

private val JsonObject.castReceiver: Boolean get() = stringField("kind") == "cast_receiver"

private val JsonObject.allowsGateway: Boolean
    get() = stringField("platform") == "web" || castReceiver

private val JsonObject.androidTvPlayback: Boolean
    get() = stringField("platform") == ANDROID_TV_PLAYBACK_PLATFORM && !castReceiver

private val JsonObject.androidPlayback: Boolean
    get() = stringField("platform") in listOf("android", ANDROID_TV_PLAYBACK_PLATFORM) && !castReceiver

private val JsonObject.desktopLocalPlayback: Boolean
    get() = stringField("platform") == "desktop" && !castReceiver

private suspend fun RemoteConnection.playbackAdmission(source: SourceCandidate, clientFacts: JsonObject?, forceGateway: Boolean, positionMillis: Long?,
    torrents: LocalTorrents?, capability: suspend () -> DeviceCapability = ::deviceCapability,
    managedSeekTracks: EmbeddedReopenIntent? = null, nativeOnly: Boolean = false): PlaybackAdmission {
    val requestId = kotlin.uuid.Uuid.random().toString()
    val resolvedFacts = clientFacts ?: enrichPlaybackClientFacts(playbackClientFacts(), capability())
    val negotiatedFacts = if (requiredAudioIndexSupported) resolvedFacts
        else JsonObject(resolvedFacts - "supports_required_audio_index")
    val canPlayDirect = resolvedFacts["can_play_direct"]?.jsonPrimitive?.booleanOrNull == true
    val desktopLocal = resolvedFacts.desktopLocalPlayback
    if (!resolvedFacts.allowsGateway && !canPlayDirect) throw localDeliveryUnsupported()
    if (desktopLocal && listOf("video_codecs", "audio_codecs").any { (resolvedFacts[it] as? JsonArray)?.isEmpty() == true })
        throw localDeliveryUnsupported()
    val staysNative = nativeOnly || source.delivery == "torrent" && resolvedFacts.androidPlayback
    val gateway = resolvedFacts.allowsGateway && !staysNative && (forceGateway || !canPlayDirect)
    val native = try { torrents?.takeIf { !gateway && source.delivery != "direct" && it.negotiate(this) } }
        catch (error: Exception) { throw if (staysNative) error.asNativeTorrentFailure("negotiate", admitted = false) else error }
    if (staysNative && native == null) throw NativeTorrentFailure(detail = "negotiate:unavailable", admitted = false)
    if (!resolvedFacts.allowsGateway && source.delivery == "torrent" && native == null) throw localDeliveryUnsupported()
    if (!resolvedFacts.castReceiver) rememberPlaybackRoute(source.id, when {
        desktopLocal -> PlaybackRoute.DesktopLocal
        gateway -> PlaybackRoute.Gateway
        else -> PlaybackRoute.Direct
    })
    val request = buildJsonObject {
        put("request_id", requestId); put("stream_id", source.id)
        if (managedSeekTracks != null && gateway && !resolvedFacts.castReceiver && native == null && positionMillis != null) {
            put("audio_track", managedSeekTracks.inspectedAudio.inputIndex)
            put("subtitle_track", managedSeekTracks.inspectedSubtitle.inputIndex)
        } else if (preferredSourceDiscoverySupported && native == null && gateway) {
            reuseAudioLanguages[source.id]?.let { put("audio_language", it) }
        }
        put("client", if (native == null) negotiatedFacts else JsonObject(negotiatedFacts + ("native_torrent" to native.capability)))
        put("force_gateway", gateway)
        put("position", (positionMillis ?: 0).coerceAtLeast(0) / 1000.0); put("resume", positionMillis == null)
    }
    return PlaybackAdmission(request, native, canPlayDirect, desktopLocal, staysNative)
}

internal suspend fun RemoteConnection.openPlayback(source: SourceCandidate, profile: String, clientFacts: JsonObject? = null, forceGateway: Boolean = false, positionMillis: Long? = null,
    torrents: LocalTorrents? = localTorrents(), capability: suspend () -> DeviceCapability = ::deviceCapability,
    managedSeekTracks: EmbeddedReopenIntent? = null, nativeOnly: Boolean = false, stage: (String) -> Unit = {}): RemotePlaybackLease {
    val admission = playbackAdmission(source, clientFacts, forceGateway, positionMillis, torrents, capability, managedSeekTracks, nativeOnly)
    return openPlayback(admission, profile, stage)
}

private suspend fun RemoteConnection.openPlayback(admission: PlaybackAdmission, profile: String, stage: (String) -> Unit): RemotePlaybackLease {
    val requestId = admission.request.getValue("request_id").jsonPrimitive.content
    var playbackId: String? = null
    try {
        return withTimeout(if (admission.native == null) 60_000 else 150_000) {
            val response = call("/api/playback", HttpMethod.Post, admission.request).jsonObject
            playbackId = response.getValue("id").jsonPrimitive.content
            val ready = awaitReadyPlayback(requireNotNull(playbackId), response, admission)
            playbackLease(requireNotNull(playbackId), profile, admission, ready, stage)
        }
    } catch (error: Exception) {
        cancelPlayback(playbackCancellationPath(playbackId, requestId))
        val refused = playbackId == null && (error as? RemoteFailure)?.code != null
        val failure = if (admission.localOnly && error is RemoteFailure && !error.sessionExpired && error.code == GATEWAY_REQUIRED)
            localDeliveryUnsupported() else error
        throw if (admission.nativeOnly) failure.asNativeTorrentFailure("open", admitted = !refused) else failure
    }
}

internal suspend fun RemoteConnection.preparePlayback(source: SourceCandidate, profile: String, clientFacts: JsonObject? = null, forceGateway: Boolean = false,
    positionMillis: Long? = null, torrents: LocalTorrents? = localTorrents(), capability: suspend () -> DeviceCapability = ::deviceCapability): PreparedPlaybackLease {
    val admission = playbackAdmission(source, clientFacts, forceGateway, positionMillis, torrents, capability)
    val request = buildJsonObject {
        admission.request.forEach { (key, value) -> put(key, value) }
        put("prepare", true)
    }
    var playbackId: String? = null
    try {
        val response = call("/api/playback", HttpMethod.Post, request).jsonObject
        val id = response.getValue("id").jsonPrimitive.content
        playbackId = id
        if (response.getValue("status").jsonPrimitive.content != "prepared")
            throw RemoteFailure(502, "This source could not prepare the next episode.")
        admission.checkLocalDelivery(response, requirePlan = true)
        return PreparedPlaybackLease(id, response["renew_after_seconds"]?.jsonPrimitive?.longOrNull ?: 20, this, profile, admission.asPlanned(response))
    } catch (error: Exception) {
        cancelPlayback(playbackCancellationPath(playbackId, request.getValue("request_id").jsonPrimitive.content))
        throw error
    }
}

private suspend fun RemoteConnection.promotePreparedPlayback(id: String, profile: String, admission: PlaybackAdmission, replaces: String?): RemotePlaybackLease {
    val body = replaces?.let { buildJsonObject { put("replaces", it) } }
    val path = "/api/playback/${id.encodeURLPathPart()}"
    try {
        return withTimeout(if (admission.nativeOnly) 150_000 else 60_000) {
            val response = call("$path/promote", HttpMethod.Post, body).jsonObject
            val ready = awaitReadyPlayback(id, response, admission)
            playbackLease(id, profile, admission, ready) { }
        }
    } catch (error: Exception) {
        cancelPlayback(path)
        throw if (admission.nativeOnly) error.asNativeTorrentFailure("promote") else error
    }
}

private fun playbackCancellationPath(playbackId: String?, requestId: String): String =
    playbackId?.let { "/api/playback/${it.encodeURLPathPart()}" }
        ?: "/api/playback-requests/${requestId.encodeURLPathPart()}"

private suspend fun RemoteConnection.cancelPlayback(path: String) = withContext(NonCancellable) {
    withTimeoutOrNull(5_000) {
        try { call(path, HttpMethod.Delete) } catch (_: Exception) { }
    }
}

private suspend fun RemoteConnection.checkPlaybackRenewal(path: String, admission: PlaybackAdmission, response: JsonElement) {
    if (response !is JsonObject) return
    try { admission.checkLocalDelivery(response) }
    catch (failure: RemoteFailure) {
        cancelPlayback(path)
        throw failure
    }
}

private suspend fun RemoteConnection.awaitReadyPlayback(id: String, first: JsonObject, admission: PlaybackAdmission): JsonObject {
    var response = first
    while (true) {
        admission.checkLocalDelivery(response)
        when (response.getValue("status").jsonPrimitive.content) {
            "ready" -> return response.withCastAdmission(first)
            "starting" -> {}
            else -> {
                val code = response.stringField("error_code")
                throw when {
                    admission.nativeOnly -> NativeTorrentFailure(detail = "lease:failed")
                    admission.localOnly -> RemoteFailure(502, DESKTOP_PLAYBACK_UNAVAILABLE, code)
                    admission.request["subtitle_track"] != null && code == "delivery_unsupported" ->
                        RemoteFailure(406, "This source could not use the selected tracks.", code)
                    else -> RemoteFailure(502, "This source could not play through the server gateway.")
                }
            }
        }
        delay(250)
        response = call("/api/playback/${id.encodeURLPathPart()}").jsonObject
    }
}

private fun JsonObject.withCastAdmission(admitted: JsonObject): JsonObject {
    val missing = listOf("cast_token", "cast_artwork").filter { this[it] == null && admitted[it] != null }
    return if (missing.isEmpty()) this else JsonObject(this + missing.associateWith { admitted.getValue(it) })
}

private suspend fun acquiringNativeTorrent(acquire: suspend () -> LocalTorrentPlayback): LocalTorrentPlayback =
    try { acquire() } catch (error: Exception) { throw error.asNativeTorrentFailure("acquire") }

private fun Exception.asNativeTorrentFailure(step: String, admitted: Boolean = true): Exception = when (this) {
    is NativeTorrentFailure -> this
    is TimeoutCancellationException -> NativeTorrentFailure(detail = "$step:timeout", admitted = admitted)
    is CancellationException -> this
    is RemoteFailure -> if (sessionExpired) this
        else NativeTorrentFailure(status, message ?: NATIVE_TORRENT_UNAVAILABLE, code ?: NATIVE_TORRENT_FAILURE, body, detail, admitted)
    else -> NativeTorrentFailure(detail = "$step:${this::class.simpleName}", admitted = admitted)
}

private suspend fun RemoteConnection.playbackLease(playbackId: String, profile: String, admission: PlaybackAdmission, response: JsonObject, stage: (String) -> Unit): RemotePlaybackLease {
    val delivery = response.getValue("delivery").jsonObject
    val kind = delivery.getValue("kind").jsonPrimitive.content
    if (kind == "native_torrent" && admission.native != null) {
        val local = if (admission.desktopLocal) admission.native.acquire(this, playbackId, admission.request, stage)
            else acquiringNativeTorrent { admission.native.acquire(this, playbackId, admission.request, stage) }
        val input = PlaybackInput(playbackId, local.mediaUrl, positionMillis = (local.positionSeconds * 1000).toLong(), profileId = profile, localTorrent = true)
        input.selectedAudioLanguage = delivery.selectedAudioLanguage()
        input.authorizedTimingRelease = delivery.authorizedTimingRelease()
        return RemotePlaybackLease(input, response["renew_after_seconds"]?.jsonPrimitive?.longOrNull ?: 20, this,
            gateway = false, reopensForSeek = false, local = local)
    }
    if (kind != "gateway" && !(kind == "direct" && admission.canPlayDirect))
        throw RemoteFailure(502, "This source needs a server gateway that this device does not use.")
    val headers = delivery["headers"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content }.orEmpty()
    val uri = delivery.getValue("url").jsonPrimitive.content
    if (admission.ios && (headers.isNotEmpty() || !uri.startsWith("https://", ignoreCase = true))) throw localDeliveryUnsupported()
    val input = PlaybackInput(playbackId, uri,
        mimeType = org.viptv.app.player.playbackMimeType(delivery["format"]?.jsonPrimitive?.contentOrNull), headers = headers, positionMillis = ((delivery["position"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * 1000).toLong(), profileId = profile, live = delivery["live"]?.jsonPrimitive?.booleanOrNull ?: response["live"]?.jsonPrimitive?.booleanOrNull ?: false,
        timelineOffsetMillis = ((delivery["timeline_offset_seconds"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * 1000).toLong(),
        durationMillis = delivery["duration"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() && it > 0 }?.let { (it * 1000).toLong() },
        requiredAudioIndex = if (kind == "direct") delivery.requiredAudioIndex() else null)
    input.selectedAudioLanguage = delivery.selectedAudioLanguage()
    input.authorizedTimingRelease = delivery.authorizedTimingRelease()
    input.gatewaySubtitleLease = gatewaySubtitleTiming(playbackId, delivery)
    if (kind == "gateway") {
        input.gatewayAudioIdentity = gatewayPlaybackAudioIdentity(delivery)
        input.gatewayEmbeddedSubtitleIdentity = gatewayPlaybackEmbeddedSubtitleIdentity(delivery)
    }
    return RemotePlaybackLease(input, response["renew_after_seconds"]?.jsonPrimitive?.longOrNull ?: 20, this, gateway = kind == "gateway", reopensForSeek = kind == "gateway" && delivery["format"]?.jsonPrimitive?.contentOrNull != "mp4",
        castToken = response["cast_token"]?.jsonPrimitive?.contentOrNull, castArtwork = response["cast_artwork"] as? JsonObject,
        admission = admission, copiedHls = delivery.stringField("format") == "hls" && delivery.stringField("video_mode") == "copy" &&
            delivery.stringField("mode") in listOf("remux", "transcode"))
}

internal fun JsonObject.authorizedTimingRelease(): String? =
    (get("timing_release") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.timingReleaseToken()

internal fun gatewayPlaybackAudioIdentity(delivery: JsonObject): GatewayAudioIdentity? {
    val audio = delivery["selected_audio"] as? JsonObject ?: return null
    val index = (audio["input_index"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..65535 } ?: return null
    val tracks = (delivery["audio_tracks"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    val selected = tracks.singleOrNull { (it["selected"] as? JsonPrimitive)?.booleanOrNull == true } ?: return null
    if ((selected["input_index"] as? JsonPrimitive)?.intOrNull != index) return null
    val language = languageCode((audio["language"] as? JsonPrimitive)?.contentOrNull)
    val declared = languageCode((selected["language"] as? JsonPrimitive)?.contentOrNull)
    if (language != null && declared != null && language != declared) return null
    val mode = (delivery["mode"] as? JsonPrimitive)?.contentOrNull
    val managed = mode == "remux" || mode == "transcode"
    val audioMode = (delivery["audio_mode"] as? JsonPrimitive)?.contentOrNull
    val verifiedOutput = (audio["output_audio_ordinal"] as? JsonPrimitive)?.intOrNull == 0 &&
        (audioMode == "copy" || audioMode == "encode")
    return GatewayAudioIdentity(index, language ?: declared, muxed = managed && verifiedOutput, verifiedOutput = verifiedOutput)
}

internal fun gatewayPlaybackEmbeddedSubtitleIdentity(delivery: JsonObject): GatewayEmbeddedSubtitleIdentity? {
    val format = (delivery["format"] as? JsonPrimitive)?.contentOrNull
    val mode = (delivery["mode"] as? JsonPrimitive)?.contentOrNull
    if (format != "hls" || (mode != "remux" && mode != "transcode") ||
        gatewayPlaybackAudioIdentity(delivery)?.verifiedOutput != true) return null
    val subtitle = delivery["selected_subtitle"] as? JsonObject ?: return null
    val index = (subtitle["input_index"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..65535 } ?: return null
    if ((subtitle["output_index"] as? JsonPrimitive)?.intOrNull != 0 ||
        (subtitle["output_stream_index"] as? JsonPrimitive)?.intOrNull != 0) return null
    val tracks = (delivery["subtitle_tracks"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    val selected = tracks.singleOrNull { (it["selected"] as? JsonPrimitive)?.booleanOrNull == true } ?: return null
    if ((selected["input_index"] as? JsonPrimitive)?.intOrNull != index ||
        (selected["supported"] as? JsonPrimitive)?.booleanOrNull == false) return null
    val language = languageCode((subtitle["language"] as? JsonPrimitive)?.contentOrNull)
    val declared = languageCode((selected["language"] as? JsonPrimitive)?.contentOrNull)
    if (language != null && declared != null && language != declared) return null
    return GatewayEmbeddedSubtitleIdentity(index, language ?: declared)
}

private fun JsonObject.selectedAudioLanguage(): String? =
    get("audio_tracks")?.jsonArray.orEmpty().map { it.jsonObject }
        .firstOrNull { it["selected"]?.jsonPrimitive?.booleanOrNull == true }
        ?.get("language")?.jsonPrimitive?.contentOrNull

internal fun castReceiverAppId(cast: JsonElement?): String? {
    val config = cast as? JsonObject ?: return null
    return (config["app_id"] as? JsonPrimitive)?.contentOrNull?.trim()
        ?.takeIf { id -> id.length in 1..32 && id.all { it.isLetterOrDigit() } }
        ?: org.viptv.app.cast.DEFAULT_MEDIA_RECEIVER
}
