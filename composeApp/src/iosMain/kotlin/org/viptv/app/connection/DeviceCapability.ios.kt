package org.viptv.app.connection

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.COpaque
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.interpretCPointer
import kotlinx.cinterop.invoke
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.reinterpret
import platform.AVFoundation.AVPlayerHDRModeDolbyVision
import platform.AVFoundation.AVPlayerHDRModeHDR10
import platform.AVFoundation.AVPlayerHDRModeHLG
import platform.CoreMedia.kCMVideoCodecType_AV1
import platform.CoreMedia.kCMVideoCodecType_DolbyVisionHEVC
import platform.CoreMedia.kCMVideoCodecType_H264
import platform.CoreMedia.kCMVideoCodecType_HEVC
import platform.CoreMedia.kCMVideoCodecType_VP9
import platform.VideoToolbox.VTIsHardwareDecodeSupported
import platform.objc.class_getClassMethod
import platform.objc.method_getImplementation
import platform.objc.objc_lookUpClass
import platform.objc.sel_registerName

private data class IosVideoCodec(
    val codec: String,
    val type: UInt,
    val maxHeight: Int?,
    val tenBit: Boolean = false,
    val maxLevel: Int? = null,
)

private val VIDEO_CODECS = listOf(
    IosVideoCodec("avc", kCMVideoCodecType_H264, maxHeight = 2160, tenBit = false, maxLevel = 51),
    IosVideoCodec("hevc", kCMVideoCodecType_HEVC, maxHeight = 2160, tenBit = true, maxLevel = 153),
    IosVideoCodec("av1", kCMVideoCodecType_AV1, maxHeight = 2160, tenBit = true),
    IosVideoCodec("vp9", kCMVideoCodecType_VP9, maxHeight = null),
)

private val DISPLAY_HDR = listOf(
    "hdr10" to AVPlayerHDRModeHDR10,
    "hlg" to AVPlayerHDRModeHLG,
    "dv" to AVPlayerHDRModeDolbyVision,
)

private val IOS_AUDIO_CODECS = listOf(
    AudioCodecSupport("aac", DecodeSupport.SUPPORTED),
    AudioCodecSupport("ac3", DecodeSupport.SUPPORTED),
    AudioCodecSupport("eac3", DecodeSupport.SUPPORTED),
)

internal actual suspend fun platformDeviceCapability(): DeviceCapability = DeviceCapability(
    videoCodecs = VIDEO_CODECS.map { spec ->
        if (VTIsHardwareDecodeSupported(spec.type)) {
            VideoCodecSupport(spec.codec, DecodeSupport.SUPPORTED, spec.maxHeight, spec.tenBit, spec.maxLevel)
        } else {
            VideoCodecSupport(spec.codec, DecodeSupport.UNSUPPORTED)
        }
    },
    dolbyVision = if (VTIsHardwareDecodeSupported(kCMVideoCodecType_DolbyVisionHEVC)) DecodeSupport.SUPPORTED else DecodeSupport.UNSUPPORTED,
    displayHdr = displayHdrSupport(),
    audioCodecs = IOS_AUDIO_CODECS,
)

private fun displayHdrSupport(): List<HdrSupport> {
    val modes = availableHDRModes()
    return DISPLAY_HDR.map { (hdr, mode) ->
        HdrSupport(hdr, if (modes and mode != 0L) DecodeSupport.SUPPORTED else DecodeSupport.UNSUPPORTED)
    }
}

// Kotlin/Native's AVFoundation interop does not export AVPlayer.availableHDRModes, so call it through the ObjC runtime.
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun availableHDRModes(): Long {
    val cls = objc_lookUpClass("AVPlayer") ?: return 0L
    val sel = sel_registerName("availableHDRModes") ?: return 0L
    val method = class_getClassMethod(cls, sel) ?: return 0L
    val imp = method_getImplementation(method) ?: return 0L
    val fn = imp.reinterpret<CFunction<Function2<COpaquePointer?, COpaquePointer?, Long>>>()
    val self = interpretCPointer<COpaque>(cls.objcPtr()) ?: return 0L
    return fn(self, sel)
}
