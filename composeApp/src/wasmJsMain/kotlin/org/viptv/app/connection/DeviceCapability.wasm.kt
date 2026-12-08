package org.viptv.app.connection

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import kotlin.coroutines.resume

private data class VideoProbeSpec(
    val codec: String,
    val eightBit2160: String,
    val eightBit1080: String = eightBit2160,
    val tenBit: String? = null,
    val eightBit2160Level: Int? = null,
    val eightBit1080Level: Int? = null,
    val tenBitLevel: Int? = null,
)

private val VIDEO_PROBES = listOf(
    VideoProbeSpec(
        codec = "avc",
        eightBit2160 = "video/mp4; codecs=\"avc1.640033\"",
        eightBit1080 = "video/mp4; codecs=\"avc1.640028\"",
        eightBit2160Level = 51,
        eightBit1080Level = 40,
    ),
    VideoProbeSpec(
        codec = "hevc",
        eightBit2160 = "video/mp4; codecs=\"hvc1.1.6.L123.B0\"",
        tenBit = "video/mp4; codecs=\"hvc1.2.4.L150.B0\"",
        eightBit2160Level = 123,
        eightBit1080Level = 123,
        tenBitLevel = 150,
    ),
    VideoProbeSpec(
        codec = "av1",
        eightBit2160 = "video/mp4; codecs=\"av01.0.08M.08\"",
        tenBit = "video/mp4; codecs=\"av01.0.08M.10\"",
    ),
    VideoProbeSpec(
        codec = "vp9",
        eightBit2160 = "video/mp4; codecs=\"vp09.00.10.08\"",
        tenBit = "video/mp4; codecs=\"vp09.02.10.10\"",
    ),
)

private val AUDIO_PROBES = listOf(
    "ac3" to "audio/mp4; codecs=\"ac-3\"",
    "eac3" to "audio/mp4; codecs=\"ec-3\"",
    "dts" to "audio/mp4; codecs=\"dtsc\"",
)

private val HDR_TRANSFER_PROBES = listOf(
    "hdr10" to "pq",
    "hlg" to "hlg",
)

private val HDR_TEN_BIT_CODECS = VIDEO_PROBES.mapNotNull { it.tenBit }

private data class MediaProbe(
    val kind: String,
    val contentType: String,
    val height: Int,
    val transferFunction: String? = null,
)

@JsFun("""(configsJson, answered, failed) => {
  try {
    const requests = JSON.parse(configsJson).map(entry => {
      const video = entry.kind === 'audio' ? null : Object.assign(
        { contentType: entry.contentType, width: Math.round(entry.height * 16 / 9), height: entry.height, bitrate: 12000000, framerate: 30 },
        entry.transferFunction ? { colorGamut: 'rec2020', transferFunction: entry.transferFunction } : {}
      );
      const configuration = entry.kind === 'audio'
        ? { type: 'media-source', audio: { contentType: entry.contentType } }
        : { type: 'media-source', video };
      return navigator.mediaCapabilities.decodingInfo(configuration).then(info => info.supported ? 'supported' : 'unsupported', () => 'unknown');
    });
    Promise.all(requests).then(answers => answered(JSON.stringify(answers)), () => failed());
  } catch (error) { failed(); }
}""")
private external fun probeDecodingSupport(configsJson: String, answered: (String) -> Unit, failed: () -> Unit)

@JsFun("""() => {
  try { return window.matchMedia ? (window.matchMedia('(dynamic-range: high)').matches ? 'supported' : 'unsupported') : 'unknown'; }
  catch (error) { return 'unknown'; }
}""")
private external fun browserDynamicRange(): String

internal actual suspend fun platformDeviceCapability(): DeviceCapability {
    val dynamicRange = DecodeSupport.of(browserDynamicRange())
    val probeHdr = dynamicRange == DecodeSupport.SUPPORTED
    val probes = buildList {
        VIDEO_PROBES.forEach { spec ->
            add(MediaProbe("video", spec.eightBit2160, 2160))
            add(MediaProbe("video", spec.eightBit1080, 1080))
            spec.tenBit?.let { tenBit ->
                add(MediaProbe("video", tenBit, 2160))
                add(MediaProbe("video", tenBit, 1080))
            }
        }
        AUDIO_PROBES.forEach { (_, contentType) ->
            add(MediaProbe("audio", contentType, 0))
        }
        if (probeHdr) {
            HDR_TRANSFER_PROBES.forEach { (_, transfer) ->
                HDR_TEN_BIT_CODECS.forEach { contentType ->
                    add(MediaProbe("video", contentType, 1080, transferFunction = transfer))
                }
            }
        }
    }
    val answers = decodingAnswers(probes) ?: return DeviceCapability(displayHdr = fallbackDisplayHdr(dynamicRange))
    var cursor = 0
    val videoCodecs = VIDEO_PROBES.map { spec ->
        val s2160 = answers.getOrElse(cursor++) { DecodeSupport.UNKNOWN }
        val s1080 = answers.getOrElse(cursor++) { DecodeSupport.UNKNOWN }
        val t2160 = if (spec.tenBit != null) answers.getOrElse(cursor++) { DecodeSupport.UNKNOWN } else DecodeSupport.UNSUPPORTED
        val t1080 = if (spec.tenBit != null) answers.getOrElse(cursor++) { DecodeSupport.UNKNOWN } else DecodeSupport.UNSUPPORTED
        val all = if (spec.tenBit != null) listOf(s2160, s1080, t2160, t1080) else listOf(s2160, s1080)
        val tenBitSupported = spec.tenBit != null && (t2160 == DecodeSupport.SUPPORTED || t1080 == DecodeSupport.SUPPORTED)
        val maxHeight = when {
            s2160 == DecodeSupport.SUPPORTED || t2160 == DecodeSupport.SUPPORTED -> 2160
            s1080 == DecodeSupport.SUPPORTED || t1080 == DecodeSupport.SUPPORTED -> 1080
            else -> null
        }
        val maxLevel = listOfNotNull(
            spec.tenBitLevel.takeIf { tenBitSupported },
            spec.eightBit2160Level.takeIf { s2160 == DecodeSupport.SUPPORTED },
            spec.eightBit1080Level.takeIf { s1080 == DecodeSupport.SUPPORTED },
        ).maxOrNull()
        when {
            maxHeight != null -> VideoCodecSupport(spec.codec, DecodeSupport.SUPPORTED, maxHeight, tenBit = tenBitSupported, maxLevel = maxLevel)
            all.all { it == DecodeSupport.UNSUPPORTED } -> VideoCodecSupport(spec.codec, DecodeSupport.UNSUPPORTED)
            else -> VideoCodecSupport(spec.codec, DecodeSupport.UNKNOWN)
        }
    }
    val audioCodecs = AUDIO_PROBES.map { (codec, _) ->
        AudioCodecSupport(codec, answers.getOrElse(cursor++) { DecodeSupport.UNKNOWN })
    }
    val displayHdr = if (!probeHdr) {
        fallbackDisplayHdr(dynamicRange)
    } else {
        HDR_TRANSFER_PROBES.map { (hdr, _) ->
            val results = List(HDR_TEN_BIT_CODECS.size) { answers.getOrElse(cursor++) { DecodeSupport.UNKNOWN } }
            val support = when {
                results.any { it == DecodeSupport.SUPPORTED } -> DecodeSupport.SUPPORTED
                results.all { it == DecodeSupport.UNSUPPORTED } -> DecodeSupport.UNSUPPORTED
                else -> DecodeSupport.UNKNOWN
            }
            HdrSupport(hdr, support)
        }
    }
    return DeviceCapability(
        videoCodecs = videoCodecs,
        displayHdr = displayHdr,
        audioCodecs = audioCodecs,
    )
}

private fun fallbackDisplayHdr(dynamicRange: DecodeSupport): List<HdrSupport> = when (dynamicRange) {
    DecodeSupport.UNSUPPORTED -> listOf(
        HdrSupport("hdr10", DecodeSupport.UNSUPPORTED),
        HdrSupport("hlg", DecodeSupport.UNSUPPORTED),
    )
    else -> emptyList()
}

private suspend fun decodingAnswers(probes: List<MediaProbe>): List<DecodeSupport>? {
    val configs = buildJsonArray {
        probes.forEach { probe -> addJsonObject {
            put("kind", probe.kind)
            put("contentType", probe.contentType)
            if (probe.kind == "video") put("height", probe.height)
            probe.transferFunction?.let { put("transferFunction", it) }
        } }
    }
    return suspendCancellableCoroutine<List<DecodeSupport>?> { continuation ->
        var settled = false
        fun finish(answers: List<DecodeSupport>?) {
            if (settled) return
            settled = true
            if (continuation.isActive) continuation.resume(answers)
        }
        try {
            probeDecodingSupport(configs.toString(), { raw ->
                val parsed = runCatching {
                    Json.parseToJsonElement(raw).jsonArray.map { DecodeSupport.of(it.jsonPrimitive.contentOrNull) }
                }.getOrNull()
                finish(parsed)
            }, { finish(null) })
        } catch (_: Throwable) { finish(null) }
    }
}
