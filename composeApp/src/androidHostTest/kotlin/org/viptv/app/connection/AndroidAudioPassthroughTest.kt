package org.viptv.app.connection

import android.media.AudioFormat
import androidx.media3.exoplayer.audio.AudioCapabilities
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@Suppress("DEPRECATION")
class AndroidAudioPassthroughTest {
    @Test fun passthroughFollowsTheSameAudioCapabilitiesTheSinkUses() {
        assertEquals(setOf(AudioFormat.ENCODING_E_AC3),
            passthroughEncodings(AudioCapabilities(intArrayOf(AudioFormat.ENCODING_E_AC3), 8)))
        assertEquals(setOf(AudioFormat.ENCODING_E_AC3_JOC),
            passthroughEncodings(AudioCapabilities(intArrayOf(AudioFormat.ENCODING_E_AC3_JOC), 8)))
        assertEquals(setOf(AudioFormat.ENCODING_AC3, AudioFormat.ENCODING_DOLBY_TRUEHD, AudioFormat.ENCODING_DTS),
            passthroughEncodings(AudioCapabilities(intArrayOf(AudioFormat.ENCODING_AC3,
                AudioFormat.ENCODING_DOLBY_TRUEHD, AudioFormat.ENCODING_DTS), 8)))
        assertEquals(emptySet(), passthroughEncodings(AudioCapabilities(intArrayOf(), 2)))
    }

    @Test fun aCodecWithNeitherAPassthroughRouteNorADecoderIsReportedUnsupported() {
        assertEquals(listOf(
            AudioCodecSupport("ac3", DecodeSupport.UNSUPPORTED),
            AudioCodecSupport("eac3", DecodeSupport.SUPPORTED),
            AudioCodecSupport("truehd", DecodeSupport.UNSUPPORTED),
            AudioCodecSupport("dts", DecodeSupport.UNSUPPORTED),
        ), audioCodecSupports(emptyList(), passthroughEncodings(
            AudioCapabilities(intArrayOf(AudioFormat.ENCODING_E_AC3), 8))))
        assertEquals(listOf(
            AudioCodecSupport("ac3", DecodeSupport.UNSUPPORTED),
            AudioCodecSupport("eac3", DecodeSupport.SUPPORTED),
            AudioCodecSupport("truehd", DecodeSupport.UNSUPPORTED),
            AudioCodecSupport("dts", DecodeSupport.UNSUPPORTED),
        ), audioCodecSupports(listOf(DecoderFact("audio/eac3", hardware = false, maxHeight = null)),
            passthroughEncodings(AudioCapabilities(intArrayOf(), 2))))
        assertEquals(listOf(
            AudioCodecSupport("ac3", DecodeSupport.SUPPORTED),
            AudioCodecSupport("eac3", DecodeSupport.UNSUPPORTED),
            AudioCodecSupport("truehd", DecodeSupport.SUPPORTED),
            AudioCodecSupport("dts", DecodeSupport.SUPPORTED),
        ), audioCodecSupports(emptyList(), passthroughEncodings(AudioCapabilities(intArrayOf(
            AudioFormat.ENCODING_AC3, AudioFormat.ENCODING_DOLBY_TRUEHD, AudioFormat.ENCODING_DTS_HD), 8))))
    }
}
