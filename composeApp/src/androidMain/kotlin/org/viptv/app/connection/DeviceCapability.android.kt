package org.viptv.app.connection

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.AudioFormat
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.view.Display
import androidx.media3.exoplayer.audio.AudioCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.viptv.app.player.Media3MovieAudioAttributes

private const val DOLBY_VISION_MIME = "video/dolby-vision"

private val VIDEO_CODECS = listOf(
    "avc" to "video/avc",
    "hevc" to "video/hevc",
    "av1" to "video/av01",
    "vp9" to "video/x-vnd.on2.vp9",
)

private val AUDIO_CODECS = listOf(
    "ac3" to "audio/ac3",
    "eac3" to "audio/eac3",
    "truehd" to "audio/true-hd",
    "dts" to "audio/vnd.dts",
)

private val AUDIO_ENCODINGS = mapOf(
    "audio/ac3" to setOf(AudioFormat.ENCODING_AC3),
    "audio/eac3" to setOf(AudioFormat.ENCODING_E_AC3, AudioFormat.ENCODING_E_AC3_JOC),
    "audio/true-hd" to setOf(AudioFormat.ENCODING_DOLBY_TRUEHD),
    "audio/vnd.dts" to setOf(AudioFormat.ENCODING_DTS, AudioFormat.ENCODING_DTS_HD),
)

private val HEIGHT_TIERS = listOf(720, 1080, 1440, 2160)

internal data class DecoderFact(
    val mime: String,
    val hardware: Boolean?,
    val maxHeight: Int?,
    val tenBit: Boolean = false,
    val maxLevel: Int? = null,
)

private val DECODER_LIMIT_ORDER = compareBy<DecoderFact>({ it.maxHeight }, { it.maxLevel }, { it.tenBit })

internal actual suspend fun platformDeviceCapability(): DeviceCapability {
    val context = AndroidDisplayCapability.context ?: return DeviceCapability()
    return withContext(Dispatchers.IO) { androidDeviceCapability(context) }
}

private fun androidDeviceCapability(context: Context): DeviceCapability {
    val facts = runCatching { decoderFacts(MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }) }
        .getOrNull()?.takeIf { it.isNotEmpty() }
    return DeviceCapability(
        videoCodecs = facts?.let(::videoCodecSupports) ?: emptyList(),
        dolbyVision = facts?.let(::dolbyVisionSupport) ?: DecodeSupport.UNKNOWN,
        displayHdr = displayHdrSupport(context),
        audioCodecs = facts?.let { audioCodecSupports(it, runCatching { passthroughEncodings(context) }.getOrNull()) } ?: emptyList(),
    )
}

internal fun videoCodecSupports(facts: List<DecoderFact>): List<VideoCodecSupport> =
    VIDEO_CODECS.map { (codec, mime) ->
        val matching = facts.filter { it.mime == mime }
        if (matching.isEmpty()) VideoCodecSupport(codec, DecodeSupport.UNSUPPORTED)
        else {
            val hardware = matching.filter { it.hardware == true }
            val measured = if (ViptvClientIdentity.platform == ClientPlatform.AndroidTv) {
                listOfNotNull(hardware.maxWithOrNull(DECODER_LIMIT_ORDER))
            } else hardware
            VideoCodecSupport(
                codec = codec,
                support = DecodeSupport.SUPPORTED,
                maxHeight = measured.mapNotNull { it.maxHeight }.maxOrNull(),
                tenBit = measured.any { it.tenBit },
                maxLevel = measured.mapNotNull { it.maxLevel }.maxOrNull(),
                softwareOnly = matching.all { it.hardware == false },
            )
        }
    }

private fun dolbyVisionSupport(facts: List<DecoderFact>): DecodeSupport =
    if (facts.any { it.mime == DOLBY_VISION_MIME }) DecodeSupport.SUPPORTED else DecodeSupport.UNSUPPORTED

internal fun audioCodecSupports(facts: List<DecoderFact>, passthrough: Set<Int>?): List<AudioCodecSupport> =
    AUDIO_CODECS.map { (codec, mime) ->
        val decoded = facts.any { it.mime == mime }
        val routed = passthrough?.any { it in AUDIO_ENCODINGS[mime].orEmpty() } == true
        when {
            decoded || routed -> AudioCodecSupport(codec, DecodeSupport.SUPPORTED)
            passthrough == null -> AudioCodecSupport(codec, DecodeSupport.UNKNOWN)
            else -> AudioCodecSupport(codec, DecodeSupport.UNSUPPORTED)
        }
    }

private fun decoderFacts(decoders: List<MediaCodecInfo>): List<DecoderFact> = decoders.flatMap { info ->
    val hardware = hardwareDecode(info)
    info.supportedTypes.map { mime ->
        if (hardware != true) DecoderFact(mime, hardware = hardware, maxHeight = null)
        else {
            val capabilities = runCatching { info.getCapabilitiesForType(mime) }.getOrNull()
            val maxHeight = capabilities?.videoCapabilities?.let { video ->
                HEIGHT_TIERS.lastOrNull { video.isSizeSupported(it * 16 / 9, it) }
            }
            val (tenBit, maxLevel) = capabilities?.profileLevels?.let { profileLevelFacts(mime, it) } ?: (false to null)
            DecoderFact(mime, hardware = true, maxHeight = maxHeight, tenBit = tenBit, maxLevel = maxLevel)
        }
    }
}

internal fun profileLevelFacts(
    mime: String,
    profileLevels: Array<MediaCodecInfo.CodecProfileLevel>,
): Pair<Boolean, Int?> {
    if (profileLevels.isEmpty()) return false to null
    val tenBit = when (mime) {
        "video/hevc" -> profileLevels.any {
            it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 ||
                it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus
        }
        "video/x-vnd.on2.vp9" -> profileLevels.any {
            it.profile == MediaCodecInfo.CodecProfileLevel.VP9Profile2 ||
                it.profile == MediaCodecInfo.CodecProfileLevel.VP9Profile2HDR ||
                it.profile == MediaCodecInfo.CodecProfileLevel.VP9Profile2HDR10Plus
        }
        "video/av01" -> profileLevels.any {
            it.profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10 ||
                it.profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10 ||
                it.profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10Plus
        }
        else -> false
    }
    val maxLevel = when (mime) {
        "video/hevc" -> profileLevels.mapNotNull { hevcWireLevel(it.level) }.maxOrNull()
        "video/avc" -> profileLevels.mapNotNull { avcWireLevel(it.level) }.maxOrNull()
        else -> null
    }
    return tenBit to maxLevel
}

private fun hevcWireLevel(level: Int): Int? = when {
    level >= MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel62 -> 186
    level >= MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel61 -> 183
    level >= MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel6 -> 180
    level >= MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel52 -> 156
    level >= MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel51 -> 153
    level >= MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel5 -> 150
    level >= MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel41 -> 123
    level >= MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel4 -> 120
    level >= MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel31 -> 93
    level >= MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel3 -> 90
    level >= MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel21 -> 63
    level >= MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel2 -> 60
    level >= MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel1 -> 30
    else -> null
}

private fun avcWireLevel(level: Int): Int? = when {
    level >= MediaCodecInfo.CodecProfileLevel.AVCLevel62 -> 62
    level >= MediaCodecInfo.CodecProfileLevel.AVCLevel61 -> 61
    level >= MediaCodecInfo.CodecProfileLevel.AVCLevel6 -> 60
    level >= MediaCodecInfo.CodecProfileLevel.AVCLevel52 -> 52
    level >= MediaCodecInfo.CodecProfileLevel.AVCLevel51 -> 51
    level >= MediaCodecInfo.CodecProfileLevel.AVCLevel5 -> 50
    level >= MediaCodecInfo.CodecProfileLevel.AVCLevel42 -> 42
    level >= MediaCodecInfo.CodecProfileLevel.AVCLevel41 -> 41
    level >= MediaCodecInfo.CodecProfileLevel.AVCLevel4 -> 40
    level >= MediaCodecInfo.CodecProfileLevel.AVCLevel32 -> 32
    level >= MediaCodecInfo.CodecProfileLevel.AVCLevel31 -> 31
    level >= MediaCodecInfo.CodecProfileLevel.AVCLevel3 -> 30
    level >= MediaCodecInfo.CodecProfileLevel.AVCLevel22 -> 22
    level >= MediaCodecInfo.CodecProfileLevel.AVCLevel21 -> 21
    level >= MediaCodecInfo.CodecProfileLevel.AVCLevel2 -> 20
    level >= MediaCodecInfo.CodecProfileLevel.AVCLevel13 -> 13
    level >= MediaCodecInfo.CodecProfileLevel.AVCLevel12 -> 12
    level >= MediaCodecInfo.CodecProfileLevel.AVCLevel11 -> 11
    level == MediaCodecInfo.CodecProfileLevel.AVCLevel1 -> 10
    else -> null
}

// isHardwareAccelerated needs API 29; older devices answer null rather than guess.
private fun hardwareDecode(info: MediaCodecInfo): Boolean? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.isHardwareAccelerated else null

private fun displayHdrSupport(context: Context): List<HdrSupport> = runCatching {
    val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
    val supported = display?.hdrCapabilities?.supportedHdrTypes?.toSet() ?: return emptyList()
    listOf(
        "hdr10" to Display.HdrCapabilities.HDR_TYPE_HDR10,
        "hdr10_plus" to Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS,
        "hlg" to Display.HdrCapabilities.HDR_TYPE_HLG,
        "dv" to Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION,
    ).map { (hdr, type) -> HdrSupport(hdr, if (type in supported) DecodeSupport.SUPPORTED else DecodeSupport.UNSUPPORTED) }
}.getOrElse { emptyList() }

internal fun passthroughEncodings(capabilities: AudioCapabilities): Set<Int> =
    AUDIO_ENCODINGS.values.flatten().filter(capabilities::supportsEncoding).toSet()

private fun passthroughEncodings(context: Context): Set<Int>? = runCatching {
    passthroughEncodings(AudioCapabilities.getCapabilities(context, Media3MovieAudioAttributes, null))
}.getOrNull()
