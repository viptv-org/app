package org.viptv.app.connection

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.viptv.app.player.mpv.mpvDecoderCodecs

private data class DesktopVideoCodec(val codec: String, val mpv: String, val tenBit: Boolean)

private val VIDEO_CODECS = listOf(
    DesktopVideoCodec("avc", "h264", tenBit = false),
    DesktopVideoCodec("hevc", "hevc", tenBit = true),
    DesktopVideoCodec("av1", "av1", tenBit = true),
    DesktopVideoCodec("vp9", "vp9", tenBit = true),
)

private val DESKTOP_DISPLAY_HDR = listOf(
    HdrSupport("hdr10", DecodeSupport.SUPPORTED),
    HdrSupport("hlg", DecodeSupport.SUPPORTED),
    HdrSupport("dv", DecodeSupport.SUPPORTED),
)

private val DESKTOP_AUDIO_CODECS = listOf(
    AudioCodecSupport("ac3", DecodeSupport.SUPPORTED),
    AudioCodecSupport("eac3", DecodeSupport.SUPPORTED),
)

// mpv decodes 10-bit video, AC-3/E-AC-3 audio, and tone-maps HDR/DV on the client GPU so the gateway can remux without transcoding.
internal fun desktopCapability(decoders: Set<String>): DeviceCapability = DeviceCapability(
    videoCodecs = VIDEO_CODECS.map { (codec, mpv, tenBit) ->
        if (mpv in decoders) VideoCodecSupport(codec, DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = tenBit)
        else VideoCodecSupport(codec, DecodeSupport.UNSUPPORTED)
    },
    dolbyVision = if ("hevc" in decoders) DecodeSupport.SUPPORTED else DecodeSupport.UNSUPPORTED,
    displayHdr = DESKTOP_DISPLAY_HDR,
    audioCodecs = DESKTOP_AUDIO_CODECS,
)

internal actual suspend fun platformDeviceCapability(): DeviceCapability = withContext(Dispatchers.IO) {
    mpvDecoderCodecs()?.let(::desktopCapability) ?: DeviceCapability()
}
