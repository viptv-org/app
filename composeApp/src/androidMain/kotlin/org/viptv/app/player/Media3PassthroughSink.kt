package org.viptv.app.player

import android.media.AudioTrack
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

@UnstableApi
internal class Media3PassthroughSink(sink: AudioSink, private val openingSpeed: () -> Float) : ForwardingAudioSink(sink) {
    private val answers = mutableMapOf<Format, Int>()
    private var listener: AudioSink.Listener? = null
    private var requested: PlaybackParameters? = null
    private var volume = 1f
    private var refused = false
    private var encoded: Format? = null
    private var rejected: AudioSink.ConfigurationException? = null

    private val speedChanged get() = requested?.let { it != PlaybackParameters.DEFAULT } ?: (openingSpeed() != 1f)
    private val decodeOnly get() = refused || volume < 1f || speedChanged

    override fun setListener(listener: AudioSink.Listener) {
        this.listener = listener
        super.setListener(listener)
    }

    override fun supportsFormat(format: Format) = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatSupport(format: Format): Int = support(format).also { if (isEncoded(format)) answers[format] = it }

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        if (decodeOnly) AudioOffloadSupport.DEFAULT_UNSUPPORTED else super.getFormatOffloadSupport(format)

    private fun support(format: Format): Int =
        if (decodeOnly && isEncoded(format)) AudioSink.SINK_FORMAT_UNSUPPORTED else super.getFormatSupport(format)

    private fun reselectIfAnswersChanged() {
        if (answers.any { (format, answer) -> support(format) != answer }) listener?.onAudioCapabilitiesChanged()
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        requested = playbackParameters
        super.setPlaybackParameters(playbackParameters)
        reselectIfAnswersChanged()
    }

    // DefaultAudioSink resets an encoded track to 1x, and the player would carry that 1x over to the decoded track.
    override fun getPlaybackParameters(): PlaybackParameters =
        requested.takeIf { encoded != null } ?: super.getPlaybackParameters()

    override fun setVolume(volume: Float) {
        this.volume = volume
        super.setVolume(volume)
        reselectIfAnswersChanged()
    }

    override fun configure(config: AudioSink.AudioSinkConfig) {
        encoded = config.format.takeIf(::isEncoded)
        rejected = null
        try { super.configure(config) } catch (error: AudioSink.ConfigurationException) {
            if (encoded == null || refused) throw error
            rejected = error
        }
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean =
        refusing {
            rejected?.let { throw AudioSink.InitializationException(it.message.orEmpty(), AudioTrack.STATE_UNINITIALIZED, it.format, false, it) }
            super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }

    override fun playToEndOfStream() = refusing { super.playToEndOfStream() }

    // The player answers a recoverable sink error by selecting tracks again at the current position, once.
    private inline fun <T> refusing(output: () -> T): T = try { output() } catch (error: AudioSink.InitializationException) {
        if (error.isRecoverable || !refuse()) throw error
        throw AudioSink.InitializationException(error.message.orEmpty(), error.audioTrackState, error.format, true, error)
    } catch (error: AudioSink.WriteException) {
        if (error.isRecoverable || !refuse()) throw error
        throw AudioSink.WriteException(error.errorCode, error.format, true).apply { initCause(error) }
    }

    private fun refuse(): Boolean {
        if (encoded == null || refused) return false
        refused = true
        return true
    }

    override fun reset() {
        encoded = null
        rejected = null
        super.reset()
    }

    private fun isEncoded(format: Format) = format.sampleMimeType != MimeTypes.AUDIO_RAW
}
