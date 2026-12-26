package org.viptv.app.connection

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.viptv.app.player.mpv.MpvRenderPath
import org.viptv.app.player.mpv.mpvDecoderCodecs

private data class DesktopVideoCodec(val codec: String, val mpv: String, val tenBit: Boolean)

private val VIDEO_CODECS = listOf(
    DesktopVideoCodec("avc", "h264", tenBit = true),
    DesktopVideoCodec("hevc", "hevc", tenBit = true),
    DesktopVideoCodec("av1", "av1", tenBit = true),
    DesktopVideoCodec("vp9", "vp9", tenBit = true),
)

private val DESKTOP_HDR_FORMATS = listOf("hdr10", "hlg", "dv")

private val DESKTOP_AUDIO_CODECS = listOf("aac", "ac3", "eac3", "dts", "truehd", "flac", "opus", "mp3")

internal data class DesktopVideoOutput(val renderPath: MpvRenderPath, val hdrDisplay: Boolean) {
    val hdrOutput: Boolean get() = renderPath != MpvRenderPath.Software && hdrDisplay
}

internal fun desktopVideoOutput(platform: ClientPlatform = defaultClientPlatform()): DesktopVideoOutput = when (platform) {
    ClientPlatform.DesktopWindows -> DesktopVideoOutput(MpvRenderPath.Software, hdrDisplay = false)
    ClientPlatform.DesktopMacos -> DesktopVideoOutput(MpvRenderPath.Software, hdrDisplay = false)
    ClientPlatform.DesktopLinux -> DesktopVideoOutput(MpvRenderPath.Software, hdrDisplay = false)
    else -> DesktopVideoOutput(MpvRenderPath.Software, hdrDisplay = false)
}

internal fun desktopCapability(decoders: Set<String>, output: DesktopVideoOutput = desktopVideoOutput()): DeviceCapability = DeviceCapability(
    videoCodecs = VIDEO_CODECS.map { (codec, mpv, tenBit) ->
        if (mpv in decoders) VideoCodecSupport(codec, DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = tenBit)
        else VideoCodecSupport(codec, DecodeSupport.UNSUPPORTED)
    },
    dolbyVision = if (output.hdrOutput && "hevc" in decoders) DecodeSupport.SUPPORTED else DecodeSupport.UNSUPPORTED,
    displayHdr = DESKTOP_HDR_FORMATS.map { HdrSupport(it, if (output.hdrOutput) DecodeSupport.SUPPORTED else DecodeSupport.UNSUPPORTED) },
    audioCodecs = DESKTOP_AUDIO_CODECS.map { codec ->
        AudioCodecSupport(codec, if (codec in decoders) DecodeSupport.SUPPORTED else DecodeSupport.UNSUPPORTED)
    },
)

internal actual suspend fun platformDeviceCapability(): DeviceCapability = withContext(Dispatchers.IO) {
    mpvDecoderCodecs()?.let { desktopCapability(it) } ?: DeviceCapability()
}
