package org.viptv.app.connection

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import kotlin.coroutines.resume

private data class VideoProbeSpec(
    val codec: String,
    val eightBit2160: String,
    val eightBit1080: String = eightBit2160,
    val tenBit2160: String? = null,
    val tenBit1080: String? = tenBit2160,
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
        eightBit2160 = "video/mp4; codecs=\"hvc1.1.6.L150.B0\"",
        tenBit2160 = "video/mp4; codecs=\"hvc1.2.4.L150.B0\"",
        eightBit2160Level = 150,
        eightBit1080Level = 150,
        tenBitLevel = 150,
    ),
    VideoProbeSpec(
        codec = "av1",
        eightBit2160 = "video/mp4; codecs=\"av01.0.12M.08\"",
        tenBit2160 = "video/mp4; codecs=\"av01.0.12M.10\"",
    ),
    VideoProbeSpec(
        codec = "vp9",
        eightBit2160 = "video/mp4; codecs=\"vp09.00.50.08\"",
        eightBit1080 = "video/mp4; codecs=\"vp09.00.40.08\"",
        tenBit2160 = "video/mp4; codecs=\"vp09.02.50.10\"",
        tenBit1080 = "video/mp4; codecs=\"vp09.02.40.10\"",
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

private val HDR_TEN_BIT_CODECS = VIDEO_PROBES.mapNotNull { it.tenBit2160 }

private data class MediaProbe(
    val kind: String,
    val contentType: String,
    val height: Int,
    val transferFunction: String? = null,
)

@JsFun("""(configsJson, answered, failed) => {
  try {
    const entries = JSON.parse(configsJson);
    if (!navigator.mediaCapabilities || typeof navigator.mediaCapabilities.decodingInfo !== 'function') {
      answered(JSON.stringify(entries.map(() => 'unknown')));
      return;
    }
    const timeoutMillis = 1500;
    const requests = entries.map(entry => {
      const video = entry.kind === 'audio' ? null : Object.assign(
        { contentType: entry.contentType, width: Math.round(entry.height * 16 / 9), height: entry.height, bitrate: 12000000, framerate: 30 },
        entry.transferFunction ? { colorGamut: 'rec2020', transferFunction: entry.transferFunction } : {}
      );
      const configuration = entry.kind === 'audio'
        ? { type: 'media-source', audio: { contentType: entry.contentType } }
        : { type: 'media-source', video };
      // A hung Chromium GPU process must not stall capability detection forever.
      const answer = navigator.mediaCapabilities.decodingInfo(configuration).then(info => info.supported ? 'supported' : 'unsupported', () => 'unknown');
      const timeout = new Promise(resolve => setTimeout(() => resolve('unknown'), timeoutMillis));
      return Promise.race([answer, timeout]);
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
            spec.tenBit2160?.let { tenBit ->
                add(MediaProbe("video", tenBit, 2160))
            }
            spec.tenBit1080?.let { tenBit ->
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
        val t2160 = if (spec.tenBit2160 != null) answers.getOrElse(cursor++) { DecodeSupport.UNKNOWN } else DecodeSupport.UNSUPPORTED
        val t1080 = if (spec.tenBit1080 != null) answers.getOrElse(cursor++) { DecodeSupport.UNKNOWN } else DecodeSupport.UNSUPPORTED
        val all = listOfNotNull(s2160, s1080, spec.tenBit2160?.let { t2160 }, spec.tenBit1080?.let { t1080 })
        val tenBitSupported = (spec.tenBit2160 != null && t2160 == DecodeSupport.SUPPORTED) ||
            (spec.tenBit1080 != null && t1080 == DecodeSupport.SUPPORTED)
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
