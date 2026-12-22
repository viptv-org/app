package org.viptv.app.player

import android.media.AudioFormat
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import kotlin.test.*

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@Suppress("DEPRECATION")
class Media3RendererSelectionTest {
    private fun renderers(): List<androidx.media3.exoplayer.Renderer> {
        val factory = media3RendererFactory(RuntimeEnvironment.getApplication(),
            PlaybackOffsets(TimingOffsets(), SubtitleSyncSession()), { 1f }) { }
        return factory.createRenderers(Handler(Looper.getMainLooper()), noop(), noop(), noop(), noop()).toList()
    }

    private inline fun <reified T : Any> noop(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            when {
                method.returnType == java.lang.Boolean.TYPE -> false
                method.returnType == Integer.TYPE -> 0
                method.returnType == java.lang.Long.TYPE -> 0L
                else -> null
            }
        } as T

    private fun audioNames(): List<String> =
        renderers().filter { it.trackType == C.TRACK_TYPE_AUDIO }.map { it.javaClass.simpleName }

    @Test fun thePlatformAudioRendererComesBeforeTheFfmpegFallback() {
        val names = audioNames()
        assertTrue("MediaCodecAudioRenderer" in names, names.toString())
        assertTrue("FfmpegAudioRenderer" in names, names.toString())
        assertTrue(names.indexOf("MediaCodecAudioRenderer") < names.indexOf("FfmpegAudioRenderer"), names.toString())
        assertEquals("MediaCodecAudioRenderer", names.first(), names.toString())
    }

    private val capabilities = AudioCapabilities(intArrayOf(AudioFormat.ENCODING_E_AC3), 8)

    private fun sink(formatSupport: Int, support: Boolean): AudioSink {
        val answers = mapOf("getFormatSupport" to formatSupport, "supportsFormat" to support,
            "getAudioCapabilities" to capabilities, "getCurrentPositionUs" to 5_000_000L)
        return Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, _ ->
            when {
                answers.containsKey(method.name) -> answers[method.name]
                method.returnType == java.lang.Boolean.TYPE -> false
                method.returnType == Integer.TYPE -> 0
                method.returnType == java.lang.Long.TYPE -> 0L
                else -> null
            }
        } as AudioSink
    }

    private val eac3 = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_E_AC3).setSampleRate(48_000).setChannelCount(8).build()

    @Test fun theSubtitleAndDelayWrappersKeepTheSinkPassthroughDecision() {
        val wrapped = Media3PcmProbe(Media3AudioDelaySink(sink(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, true)) { 0 })
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, wrapped.getFormatSupport(eac3))
        assertTrue(wrapped.supportsFormat(eac3))
        assertSame(capabilities, wrapped.getAudioCapabilities())
    }

    @Test fun aDeviceWithoutPassthroughKeepsTheFfmpegFallbackAndNoSinkSupport() {
        val wrapped = Media3PcmProbe(Media3AudioDelaySink(sink(AudioSink.SINK_FORMAT_UNSUPPORTED, false)) { 0 })
        assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, wrapped.getFormatSupport(eac3))
        assertFalse(wrapped.supportsFormat(eac3))
        assertTrue(audioNames().contains("FfmpegAudioRenderer"))
    }

    @Test fun theAudioDelayStillShiftsTheClockOfAPassthroughTrack() {
        val wrapped = Media3PcmProbe(Media3AudioDelaySink(sink(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, true)) { 300_000 })
        wrapped.configure(AudioSink.AudioSinkConfig.Builder(eac3).build())
        assertTrue(wrapped.passthrough)
        assertEquals(5_300_000L, wrapped.getCurrentPositionUs(false))
    }
}
