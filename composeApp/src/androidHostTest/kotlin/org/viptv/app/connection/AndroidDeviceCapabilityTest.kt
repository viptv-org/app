package org.viptv.app.connection

import android.media.AudioFormat
import android.media.MediaCodecInfo
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AndroidDeviceCapabilityTest {
    private fun profileLevel(profile: Int, level: Int): MediaCodecInfo.CodecProfileLevel =
        MediaCodecInfo.CodecProfileLevel().apply {
            this.profile = profile
            this.level = level
        }

    @Test fun videoCodecsReportHardwareHeightsAndMissingDecodersAsUnsupported() {
        val facts = listOf(
            DecoderFact("video/avc", hardware = true, maxHeight = 1080),
            DecoderFact("video/hevc", hardware = true, maxHeight = 2160),
            DecoderFact("video/hevc", hardware = false, maxHeight = null),
        )
        assertEquals(listOf(
            VideoCodecSupport("avc", DecodeSupport.SUPPORTED, 1080),
            VideoCodecSupport("hevc", DecodeSupport.SUPPORTED, 2160),
            VideoCodecSupport("av1", DecodeSupport.UNSUPPORTED),
            VideoCodecSupport("vp9", DecodeSupport.UNSUPPORTED),
        ), videoCodecSupports(facts))
    }

    @Test fun aCodecWithOnlySoftwareDecodersIsReportedAsSoftwareOnly() {
        val facts = listOf(
            DecoderFact("video/avc", hardware = true, maxHeight = 1080),
            DecoderFact("video/avc", hardware = false, maxHeight = null),
            DecoderFact("video/av01", hardware = false, maxHeight = null),
            DecoderFact("video/av01", hardware = false, maxHeight = null),
        )
        assertEquals(listOf(
            VideoCodecSupport("avc", DecodeSupport.SUPPORTED, 1080),
            VideoCodecSupport("hevc", DecodeSupport.UNSUPPORTED),
            VideoCodecSupport("av1", DecodeSupport.SUPPORTED, softwareOnly = true),
            VideoCodecSupport("vp9", DecodeSupport.UNSUPPORTED),
        ), videoCodecSupports(facts))
    }

    @Test fun aDeviceThatCannotTellHardwareFromSoftwareClaimsNeither() {
        assertEquals(VideoCodecSupport("avc", DecodeSupport.SUPPORTED), videoCodecSupports(
            listOf(DecoderFact("video/avc", hardware = null, maxHeight = null))).first())
    }

    @Test fun aSoftwareOnlyCodecKeepsItsPlaybackRequest() {
        val base = buildJsonObject { put("platform", "android"); put("max_width", 1920); put("max_height", 1080) }
        fun request(facts: List<DecoderFact>) = enrichPlaybackClientFacts(base, DeviceCapability(videoCodecs = videoCodecSupports(facts)))
        assertEquals(request(listOf(DecoderFact("video/av01", hardware = null, maxHeight = null))),
            request(listOf(DecoderFact("video/av01", hardware = false, maxHeight = null))))
    }

    @Test fun hardwareProfileLevelsPopulateTenBitAndMaxLevel() {
        assertEquals(true to 153, profileLevelFacts("video/hevc", arrayOf(
            profileLevel(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain, MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel5),
            profileLevel(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10, MediaCodecInfo.CodecProfileLevel.HEVCHighTierLevel51),
        )))
        assertEquals(true to 150, profileLevelFacts("video/hevc", arrayOf(
            profileLevel(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10, MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel5),
        )))
        assertEquals(true to 123, profileLevelFacts("video/hevc", arrayOf(
            profileLevel(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus, MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel41),
        )))
        assertEquals(false to 120, profileLevelFacts("video/hevc", arrayOf(
            profileLevel(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain, MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel4),
        )))
        assertEquals(false to 51, profileLevelFacts("video/avc", arrayOf(
            profileLevel(MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, MediaCodecInfo.CodecProfileLevel.AVCLevel51),
        )))
        assertEquals(false to 42, profileLevelFacts("video/avc", arrayOf(
            profileLevel(MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, MediaCodecInfo.CodecProfileLevel.AVCLevel42),
        )))
        assertEquals(false to 41, profileLevelFacts("video/avc", arrayOf(
            profileLevel(MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, MediaCodecInfo.CodecProfileLevel.AVCLevel41),
        )))
        assertEquals(false to 40, profileLevelFacts("video/avc", arrayOf(
            profileLevel(MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, MediaCodecInfo.CodecProfileLevel.AVCLevel4),
        )))
        assertEquals(true to null, profileLevelFacts("video/x-vnd.on2.vp9", arrayOf(
            profileLevel(MediaCodecInfo.CodecProfileLevel.VP9Profile2, 0),
        )))
        assertEquals(true to null, profileLevelFacts("video/x-vnd.on2.vp9", arrayOf(
            profileLevel(MediaCodecInfo.CodecProfileLevel.VP9Profile2HDR, 0),
        )))
        assertEquals(true to null, profileLevelFacts("video/av01", arrayOf(
            profileLevel(MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10, 0),
        )))
        assertEquals(true to null, profileLevelFacts("video/av01", arrayOf(
            profileLevel(MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10, 0),
        )))
    }

    @Test fun measuredLowerHardwareLevelsKeepTheirWireScale() {
        assertEquals(false to 31, profileLevelFacts("video/avc", arrayOf(
            profileLevel(MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, MediaCodecInfo.CodecProfileLevel.AVCLevel31),
        )))
        assertEquals(false to 93, profileLevelFacts("video/hevc", arrayOf(
            profileLevel(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain, MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel31),
        )))
    }

    @Test fun videoCodecSupportsAggregatesHardwareTenBitAndMaxLevelAndIgnoresSoftware() {
        val facts = listOf(
            DecoderFact("video/avc", hardware = true, maxHeight = 1080, tenBit = false, maxLevel = 41),
            DecoderFact("video/hevc", hardware = true, maxHeight = 2160, tenBit = true, maxLevel = 153),
            DecoderFact("video/hevc", hardware = false, maxHeight = 2160, tenBit = true, maxLevel = 186),
            DecoderFact("video/av01", hardware = false, maxHeight = 2160, tenBit = true, maxLevel = null),
            DecoderFact("video/x-vnd.on2.vp9", hardware = true, maxHeight = 2160, tenBit = true, maxLevel = null),
        )
        assertEquals(listOf(
            VideoCodecSupport("avc", DecodeSupport.SUPPORTED, maxHeight = 1080, tenBit = false, maxLevel = 41),
            VideoCodecSupport("hevc", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true, maxLevel = 153),
            VideoCodecSupport("av1", DecodeSupport.SUPPORTED, maxHeight = null, tenBit = false, maxLevel = null, softwareOnly = true),
            VideoCodecSupport("vp9", DecodeSupport.SUPPORTED, maxHeight = 2160, tenBit = true, maxLevel = null),
        ), videoCodecSupports(facts))
    }

    @Test fun androidTvFactsEnrichPlaybackPayloadWithHdrAndPassthroughAudio() {
        val capability = DeviceCapability(
            videoCodecs = videoCodecSupports(listOf(
                DecoderFact("video/avc", hardware = true, maxHeight = 1080, tenBit = false, maxLevel = 42),
                DecoderFact("video/hevc", hardware = true, maxHeight = 2160, tenBit = true, maxLevel = 153),
            )),
            dolbyVision = DecodeSupport.SUPPORTED,
            displayHdr = listOf(
                HdrSupport("hdr10", DecodeSupport.SUPPORTED),
                HdrSupport("hdr10_plus", DecodeSupport.SUPPORTED),
                HdrSupport("hlg", DecodeSupport.SUPPORTED),
                HdrSupport("dv", DecodeSupport.SUPPORTED),
            ),
            audioCodecs = audioCodecSupports(emptyList(), setOf(AudioFormat.ENCODING_AC3, AudioFormat.ENCODING_E_AC3)),
        )
        val base = buildJsonObject {
            put("platform", "android_tv")
            put("can_play_direct", true)
            put("supports_required_audio_index", true)
            put("max_width", 1920)
            put("max_height", 1080)
        }
        val enriched = enrichPlaybackClientFacts(base, capability)
        assertEquals(3840, enriched.getValue("max_width").jsonPrimitive.content.toInt())
        assertEquals(2160, enriched.getValue("max_height").jsonPrimitive.content.toInt())
        assertEquals(listOf("aac", "ac3", "eac3"), enriched.getValue("audio_codecs").jsonArray.map { it.jsonPrimitive.content })
        val hevc = enriched.getValue("video").jsonArray.single { it.jsonObject.getValue("codec").jsonPrimitive.content == "hevc" }.jsonObject
        assertEquals(JsonPrimitive(153), hevc["max_level"])
        assertTrue(hevc.getValue("ten_bit").jsonPrimitive.content.toBoolean())
        assertEquals(listOf("hdr10", "hlg", "dolby_vision"), hevc.getValue("hdr").jsonArray.map { it.jsonPrimitive.content })
        assertFalse("hdr" in enriched.getValue("video").jsonArray.first().jsonObject)
    }

    @Test fun audioCodecsUseDecodersPassthroughProfilesAndUnknownWithoutThem() {
        val facts = listOf(DecoderFact("audio/eac3", hardware = false, maxHeight = null))
        val passthrough = setOf(AudioFormat.ENCODING_AC3, AudioFormat.ENCODING_DTS)
        assertEquals(listOf(
            AudioCodecSupport("ac3", DecodeSupport.SUPPORTED),
            AudioCodecSupport("eac3", DecodeSupport.SUPPORTED),
            AudioCodecSupport("truehd", DecodeSupport.UNSUPPORTED),
            AudioCodecSupport("dts", DecodeSupport.SUPPORTED),
        ), audioCodecSupports(facts, passthrough))
        assertEquals(listOf(
            AudioCodecSupport("ac3", DecodeSupport.UNKNOWN),
            AudioCodecSupport("eac3", DecodeSupport.SUPPORTED),
            AudioCodecSupport("truehd", DecodeSupport.UNKNOWN),
            AudioCodecSupport("dts", DecodeSupport.UNKNOWN),
        ), audioCodecSupports(facts, null))
    }

    @Test fun aDecoderFactWithoutAHeightLeavesTheHeightUnknown() {
        assertEquals(VideoCodecSupport("hevc", DecodeSupport.SUPPORTED, null),
            videoCodecSupports(listOf(DecoderFact("video/hevc", hardware = true, maxHeight = null)))[1])
        assertNull(videoCodecSupports(emptyList()).single { it.codec == "av1" }.maxHeight)
    }
}
