package org.viptv.app.connection

import kotlinx.serialization.json.*
import org.viptv.app.player.mpv.MpvRenderPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class DeviceCapabilityDesktopTest {
    private val videoDecoders = setOf("h264", "hevc", "av1", "vp9")

    @Test fun mpvCodecNamesMapToWireVideoCodecsWithTenBitAnd4k() {
        assertEquals(listOf(
            VideoCodecSupport("avc", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true),
            VideoCodecSupport("hevc", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true),
            VideoCodecSupport("av1", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true),
            VideoCodecSupport("vp9", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true),
        ), desktopCapability(videoDecoders).videoCodecs)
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
            val capability = desktopCapability(videoDecoders, output)
            assertNull(capability.maxHeight)
            assertEquals(DecodeSupport.UNSUPPORTED, capability.dolbyVision, "$platform")
            assertEquals(listOf(
                HdrSupport("hdr10", DecodeSupport.UNSUPPORTED),
                HdrSupport("hlg", DecodeSupport.UNSUPPORTED),
                HdrSupport("dv", DecodeSupport.UNSUPPORTED),
            ), capability.displayHdr, "$platform")
        }
    }

    @Test fun desktopAdmissionReportsTheProbedLocalDecodersAndSdrOutput() {
        val capability = desktopCapability(setOf("h264", "aac", "dts", "truehd", "flac", "eac3"))
        val facts = enrichPlaybackClientFacts(playbackClientFacts(), capability)
        assertEquals(setOf("aac", "dts", "truehd", "flac", "eac3"),
            facts.getValue("audio_codecs").jsonArray.map { it.jsonPrimitive.content }.toSet())
        assertEquals(DecodeSupport.UNSUPPORTED, capability.audioCodecs.single { it.codec == "ac3" }.support)
        val h264 = facts.getValue("video").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("h264"), h264["codec"])
        assertEquals(JsonPrimitive(true), h264["ten_bit"])
        assertNull(h264["hdr"])
    }

    @Test fun displayHdrAndDolbyVisionFollowTheRenderPathAndDisplay() {
        for (path in MpvRenderPath.entries) for (hdrDisplay in listOf(false, true)) {
            val hdrOutput = path != MpvRenderPath.Software && hdrDisplay
            val hdr = if (hdrOutput) DecodeSupport.SUPPORTED else DecodeSupport.UNSUPPORTED
            val capability = desktopCapability(videoDecoders, DesktopVideoOutput(path, hdrDisplay))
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
