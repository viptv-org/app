package org.viptv.app.connection

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DeviceCapabilityDesktopTest {
    @Test fun mpvCodecNamesMapToWireVideoCodecsWithTenBitAnd4k() {
        assertEquals(listOf(
            VideoCodecSupport("avc", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = false),
            VideoCodecSupport("hevc", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true),
            VideoCodecSupport("av1", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true),
            VideoCodecSupport("vp9", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true),
        ), desktopCapability(setOf("h264", "hevc", "av1", "vp9")).videoCodecs)
    }

    @Test fun aCodecWithoutAMpvDecoderReportsUnsupported() {
        assertEquals(listOf(
            VideoCodecSupport("avc", DecodeSupport.UNSUPPORTED),
            VideoCodecSupport("hevc", DecodeSupport.UNSUPPORTED),
            VideoCodecSupport("av1", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true),
            VideoCodecSupport("vp9", DecodeSupport.UNSUPPORTED),
        ), desktopCapability(setOf("av1")).videoCodecs)
    }

    @Test fun desktopMpvAdvertisesLocalHdrToneMappingAndSurroundAudio() {
        val capability = desktopCapability(setOf("h264", "hevc", "av1", "vp9"))
        assertNull(capability.maxHeight)
        assertEquals(DecodeSupport.SUPPORTED, capability.dolbyVision)
        assertEquals(listOf(
            HdrSupport("hdr10", DecodeSupport.SUPPORTED),
            HdrSupport("hlg", DecodeSupport.SUPPORTED),
            HdrSupport("dv", DecodeSupport.SUPPORTED),
        ), capability.displayHdr)
        assertEquals(listOf(
            AudioCodecSupport("ac3", DecodeSupport.SUPPORTED),
            AudioCodecSupport("eac3", DecodeSupport.SUPPORTED),
        ), capability.audioCodecs)
        assertEquals(DecodeSupport.UNSUPPORTED, desktopCapability(setOf("h264")).dolbyVision)
    }
}
