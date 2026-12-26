package org.viptv.app.connection

import androidx.compose.runtime.Immutable
import kotlin.concurrent.Volatile
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

enum class DecodeSupport(val wire: String) {
    UNKNOWN("unknown"), SUPPORTED("supported"), UNSUPPORTED("unsupported");

    companion object {
        fun of(value: String?): DecodeSupport = entries.firstOrNull { it.wire == value } ?: UNKNOWN
    }
}

@Immutable
data class VideoCodecSupport(
    val codec: String,
    val support: DecodeSupport,
    val maxHeight: Int? = null,
    val tenBit: Boolean = false,
    val maxLevel: Int? = null,
    val softwareOnly: Boolean = false,
)

@Immutable
data class AudioCodecSupport(val codec: String, val support: DecodeSupport)

@Immutable
data class HdrSupport(val hdr: String, val support: DecodeSupport)

@Immutable
data class DeviceCapability(
    val maxHeight: Int? = null,
    val videoCodecs: List<VideoCodecSupport> = emptyList(),
    val dolbyVision: DecodeSupport = DecodeSupport.UNKNOWN,
    val displayHdr: List<HdrSupport> = emptyList(),
    val audioCodecs: List<AudioCodecSupport> = emptyList(),
)

@Immutable
@Serializable
data class SeriesMemory(val providerId: String, val bingeGroup: String)

@Immutable
data class RankingContext(val device: DeviceCapability = DeviceCapability(), val seriesMemory: SeriesMemory? = null,
    val providerAffinity: String? = null, val reuse: SourceReuseContext = SourceReuseContext(),
    val excludePreferred: Boolean = false, val preferredBudgetMillis: Long? = null, val preferredHeight: Int? = null,
    val originalLanguage: String? = null)

internal expect suspend fun platformDeviceCapability(): DeviceCapability

internal const val CAPABILITY_PROBE_TIMEOUT_MILLIS = 1_500L
private const val MAX_ENTRIES = 8
private const val MAX_MEMORY_LENGTH = 128
// Ranking marks a taller source as risky and has no field for software decoding.
private const val LOWEST_WIRE_HEIGHT = 144

@Volatile internal var probed: DeviceCapability? = null
private val probeLock = SynchronizedObject()
private var probing: Deferred<DeviceCapability>? = null
private val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

internal suspend fun deviceCapability(): DeviceCapability {
    probed?.let { return it }
    val pending = synchronized(probeLock) { probing ?: startProbe().also { probing = it } }
    return pending.await()
}

private fun startProbe(): Deferred<DeviceCapability> {
    val answer = CompletableDeferred<DeviceCapability>()
    probeScope.launch {
        val result = try { platformDeviceCapability() } catch (_: Throwable) { DeviceCapability() }
        probed = result
        answer.complete(result)
    }
    probeScope.launch {
        delay(CAPABILITY_PROBE_TIMEOUT_MILLIS)
        answer.complete(DeviceCapability())
    }
    return answer
}

internal fun rankingContextJson(context: RankingContext): JsonObject = buildJsonObject {
    context.reuse.json(true).forEach { (key, value) -> put(key, value) }
    deviceCapabilityJson(context.device)?.let { put("device", it) }
    context.seriesMemory?.let(::seriesMemoryJson)?.let { put("series_memory", it) }
    affinityText(context.providerAffinity)?.let { put("provider_affinity", it) }
    context.originalLanguage?.let { put("original_language", it) }
}

internal fun affinityText(value: String?): String? = value?.takeIf(::memoryText)

internal fun deviceCapabilityJson(device: DeviceCapability): JsonObject? {
    val video = device.videoCodecs.filter { capabilityName(it.codec) && it.support != DecodeSupport.UNKNOWN }
        .distinctBy { it.codec.lowercase() }.take(MAX_ENTRIES)
    val hdr = device.displayHdr.filter { capabilityName(it.hdr) && it.support != DecodeSupport.UNKNOWN }
        .distinctBy { it.hdr.lowercase() }.take(MAX_ENTRIES)
    val audio = device.audioCodecs.filter { capabilityName(it.codec) && it.support != DecodeSupport.UNKNOWN }
        .distinctBy { it.codec.lowercase() }.take(MAX_ENTRIES)
    val value = buildJsonObject {
        wireHeight(device.maxHeight)?.let { put("max_height", it) }
        if (video.isNotEmpty()) putJsonArray("video_codecs") {
            video.forEach { entry -> addJsonObject {
                put("codec", entry.codec)
                put("support", entry.support.wire)
                (if (entry.softwareOnly) LOWEST_WIRE_HEIGHT else wireHeight(entry.maxHeight))?.let { put("max_height", it) }
            } }
        }
        if (device.dolbyVision != DecodeSupport.UNKNOWN) put("dolby_vision", device.dolbyVision.wire)
        if (hdr.isNotEmpty()) putJsonArray("display_hdr") {
            hdr.forEach { entry -> addJsonObject { put("hdr", entry.hdr); put("support", entry.support.wire) } }
        }
        if (audio.isNotEmpty()) putJsonArray("audio_codecs") {
            audio.forEach { entry -> addJsonObject { put("codec", entry.codec); put("support", entry.support.wire) } }
        }
    }
    return value.takeIf { it.isNotEmpty() }
}

internal fun seriesMemoryJson(memory: SeriesMemory): JsonObject? {
    if (!memoryText(memory.providerId) || !memoryText(memory.bingeGroup)) return null
    return buildJsonObject {
        put("provider_id", memory.providerId)
        put("binge_group", memory.bingeGroup)
    }
}

internal fun wireHeight(value: Int?): Int? = value?.takeIf { it in LOWEST_WIRE_HEIGHT..4320 }

private fun capabilityName(value: String): Boolean =
    value.length in 1..16 && value.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }

internal fun memoryText(value: String): Boolean =
    value.isNotBlank() && value.length <= MAX_MEMORY_LENGTH && value.none { it.isISOControl() }
