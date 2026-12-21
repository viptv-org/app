package org.viptv.app.connection

import org.viptv.app.player.mpv.MpvRenderPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class DeviceCapabilityDesktopTest {
    private val allDecoders = setOf("h264", "hevc", "av1", "vp9")

    @Test fun mpvCodecNamesMapToWireVideoCodecsWithTenBitAnd4k() {
        assertEquals(listOf(
            VideoCodecSupport("avc", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = false),
            VideoCodecSupport("hevc", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true),
            VideoCodecSupport("av1", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true),
            VideoCodecSupport("vp9", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true),
        ), desktopCapability(allDecoders).videoCodecs)
    }

    @Test fun aCodecWithoutAMpvDecoderReportsUnsupported() {
        assertEquals(listOf(
            VideoCodecSupport("avc", DecodeSupport.UNSUPPORTED),
            VideoCodecSupport("hevc", DecodeSupport.UNSUPPORTED),
            VideoCodecSupport("av1", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true),
            VideoCodecSupport("vp9", DecodeSupport.UNSUPPORTED),
        ), desktopCapability(setOf("av1")).videoCodecs)
    }

    @Test fun everyDesktopPlatformReportsSdrDisplayAndNoDolbyVision() {
        for (platform in listOf(ClientPlatform.DesktopWindows, ClientPlatform.DesktopMacos, ClientPlatform.DesktopLinux)) {
            val output = desktopVideoOutput(platform)
            assertEquals(MpvRenderPath.Software, output.renderPath, "$platform")
            assertFalse(output.hdrDisplay, "$platform")
            val capability = desktopCapability(allDecoders, output)
            assertNull(capability.maxHeight)
            assertEquals(DecodeSupport.UNSUPPORTED, capability.dolbyVision, "$platform")
            assertEquals(listOf(
                HdrSupport("hdr10", DecodeSupport.UNSUPPORTED),
                HdrSupport("hlg", DecodeSupport.UNSUPPORTED),
                HdrSupport("dv", DecodeSupport.UNSUPPORTED),
            ), capability.displayHdr, "$platform")
            assertEquals(listOf(
                AudioCodecSupport("ac3", DecodeSupport.SUPPORTED),
                AudioCodecSupport("eac3", DecodeSupport.SUPPORTED),
            ), capability.audioCodecs, "$platform")
        }
    }

    @Test fun displayHdrAndDolbyVisionFollowTheRenderPathAndDisplay() {
        for (path in MpvRenderPath.entries) for (hdrDisplay in listOf(false, true)) {
            val hdrOutput = path != MpvRenderPath.Software && hdrDisplay
            val hdr = if (hdrOutput) DecodeSupport.SUPPORTED else DecodeSupport.UNSUPPORTED
            val capability = desktopCapability(allDecoders, DesktopVideoOutput(path, hdrDisplay))
            assertEquals(listOf(
                HdrSupport("hdr10", hdr),
                HdrSupport("hlg", hdr),
                HdrSupport("dv", hdr),
            ), capability.displayHdr, "$path hdr=$hdrDisplay")
            assertEquals(hdr, capability.dolbyVision, "$path hdr=$hdrDisplay")
            assertEquals(DecodeSupport.UNSUPPORTED,
                desktopCapability(setOf("h264"), DesktopVideoOutput(path, hdrDisplay)).dolbyVision,
                "$path hdr=$hdrDisplay without hevc")
        }
    }
}
