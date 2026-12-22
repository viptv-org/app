package org.viptv.app.player

import android.content.Context
import android.media.MediaFormat
import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ConstantBitrateSeekMap
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.TrackOutput
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodecList
import org.viptv.app.RecordedList
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.test.*

private const val FRAME_BYTES = 400
private const val FRAME_US = 32_000L
private const val FRAMES = 1_000
private const val RENDERER_OFFSET_US = 1_000_000_000_000L

@UnstableApi
private class FakeOutput {
    @Volatile var receiver = true
    @Volatile var failEncoded: (() -> Exception)? = null
    @Volatile var rejectEncoded = false
    @Volatile var failPcm = false
    @Volatile var playedToUs = 0L
    @Volatile var configured: Format? = null
    @Volatile var speed = 1f
    @Volatile var listener: AudioSink.Listener? = null
    val outputs = java.util.concurrent.CopyOnWriteArrayList<String>()
    private var parameters = PlaybackParameters.DEFAULT
    private var writtenUs = C.TIME_UNSET
    private val encoded get() = configured?.sampleMimeType != MimeTypes.AUDIO_RAW

    val sink = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
        when (method.name) {
            "setListener" -> { listener = args[0] as AudioSink.Listener; null }
            "getFormatSupport" -> if ((args[0] as Format).sampleMimeType == MimeTypes.AUDIO_RAW ||
                receiver && (args[0] as Format).sampleMimeType == MimeTypes.AUDIO_E_AC3) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
                else AudioSink.SINK_FORMAT_UNSUPPORTED
            "supportsFormat" -> error("The wrapper answers from getFormatSupport")
            "configure" -> {
                val format = (args[0] as AudioSink.AudioSinkConfig).format
                if (rejectEncoded && format.sampleMimeType != MimeTypes.AUDIO_RAW) throw AudioSink.ConfigurationException("refused", format)
                configured = format; outputs += format.sampleMimeType!!; null
            }
            "handleBuffer" -> write(args[0] as ByteBuffer, args[1] as Long)
            "getCurrentPositionUs" -> if (writtenUs == C.TIME_UNSET) AudioSink.CURRENT_POSITION_NOT_SET
                else minOf(writtenUs, playedToUs + RENDERER_OFFSET_US)
            "hasPendingData" -> writtenUs != C.TIME_UNSET
            "setPlaybackParameters" -> { parameters = args[0] as PlaybackParameters; speed = parameters.speed; null }
            "getPlaybackParameters" -> parameters
            "flush", "reset" -> { writtenUs = C.TIME_UNSET; null }
            else -> when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                else -> if (method.name == "getFormatOffloadSupport") androidx.media3.exoplayer.audio.AudioOffloadSupport.DEFAULT_UNSUPPORTED else null
            }
        }
    } as AudioSink

    private fun write(buffer: ByteBuffer, timeUs: Long): Boolean {
        if (encoded) {
            failEncoded?.let { throw it() }
            parameters = PlaybackParameters.DEFAULT
        } else if (failPcm) throw initialization(configured!!)
        speed = parameters.speed
        if (timeUs > playedToUs + RENDERER_OFFSET_US + 500_000) return false
        buffer.position(buffer.limit())
        writtenUs = timeUs + FRAME_US
        return true
    }
}

@UnstableApi
private fun initialization(format: Format) = AudioSink.InitializationException("refused", 0, format, false, null)

@UnstableApi
private class SeekableAudio(private val formats: List<Format>) : Extractor {
    private lateinit var tracks: List<TrackOutput>
    private var frame = 0
    override fun sniff(input: ExtractorInput) = true
    override fun init(output: ExtractorOutput) {
        tracks = formats.mapIndexed { index, format -> output.track(index, C.TRACK_TYPE_AUDIO).apply { format(format) } }
        output.endTracks()
        output.seekMap(ConstantBitrateSeekMap((FRAME_BYTES * FRAMES).toLong(), 0, (FRAME_BYTES * 8 * 1_000_000L / FRAME_US).toInt(), FRAME_BYTES))
    }
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val bytes = ByteArray(FRAME_BYTES)
        if (!input.readFully(bytes, 0, FRAME_BYTES, true)) return Extractor.RESULT_END_OF_INPUT
        tracks.forEach {
            it.sampleData(androidx.media3.common.util.ParsableByteArray(bytes), FRAME_BYTES)
            it.sampleMetadata(frame * FRAME_US, C.BUFFER_FLAG_KEY_FRAME, FRAME_BYTES, 0, null)
        }
        frame++
        return Extractor.RESULT_CONTINUE
    }
    override fun seek(position: Long, timeUs: Long) { frame = (position / FRAME_BYTES).toInt() }
    override fun release() = Unit
}

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Media3PassthroughSinkTest {
    private val output = FakeOutput()
    private val eac3 = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_E_AC3).setSampleRate(48_000).setChannelCount(2).build()
    private val aac = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).setSampleRate(48_000).setChannelCount(2).build()
    private val pcm = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(C.ENCODING_PCM_16BIT)
        .setSampleRate(48_000).setChannelCount(2).build()
    private val failures = RecordedList<PlaybackException>()
    private val speeds = RecordedList<Float>()
    private var player: ExoPlayer? = null

    private fun decoder(mime: String, hardware: Boolean, channels: Int = 6) = ShadowMediaCodecList.addCodec(MediaCodecInfoBuilder.newBuilder()
        .setName("test.$mime.decoder").setIsHardwareAccelerated(hardware).setIsSoftwareOnly(!hardware)
        .setCapabilities(MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
            .setMediaFormat(MediaFormat.createAudioFormat(mime, 48_000, channels)).build()).build())

    @Before fun installDecoder() = decoder(MimeTypes.AUDIO_E_AC3, hardware = false)

    @After fun close() {
        player?.release()
        ShadowMediaCodecList.reset(); MediaCodecUtil.clearDecoderInfoCache()
    }

    private fun idleUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition()) {
            failures.firstOrNull()?.let { throw AssertionError("Playback failed before: $what; outputs=${output.outputs}", it) }
            check(System.currentTimeMillis() < deadline) { "Never reached: $what; outputs=${output.outputs} state=${player?.playbackState} tracks=${describe()}" }
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(10)); Thread.sleep(2)
        }
    }

    private fun describe() = player?.currentTracks?.groups?.map { "${it.getTrackFormat(0).sampleMimeType} support=${it.getTrackSupport(0)} selected=${it.isSelected}" }

    private fun wrapped(openingSpeed: Float = 1f) =
        media3AudioSink(output.sink, PlaybackOffsets(TimingOffsets(), SubtitleSyncSession())) { openingSpeed }

    private fun open(vararg formats: Format, speed: Float = 1f, volume: Float = 1f): ExoPlayer {
        val context = RuntimeEnvironment.getApplication()
        val factory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean) = wrapped(speed)
        }.forceDisableMediaCodecAsynchronousQueueing()
        val created = ExoPlayer.Builder(context, factory).setTrackSelector(media3TrackSelector(context)).build()
        player = created
        val tracks = Media3Tracks(created, PlaybackInput("audio", "audio")) { }
        created.addListener(object : Player.Listener {
            override fun onTracksChanged(value: Tracks) { tracks.changed(); tracks.holdAudio() }
            override fun onPlayerError(error: PlaybackException) { failures += error }
            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) { speeds += playbackParameters.speed }
        })
        created.volume = volume
        if (speed != 1f) created.setPlaybackSpeed(speed)
        created.setMediaSource(ProgressiveMediaSource.Factory({ ByteArrayDataSource(ByteArray(FRAME_BYTES * FRAMES)) },
            ExtractorsFactory { arrayOf(SeekableAudio(formats.toList())) }).createMediaSource(MediaItem.fromUri(Uri.parse("memory:audio"))))
        created.playWhenReady = true
        created.prepare()
        return created
    }

    private fun ExoPlayer.playing(mime: String) = idleUntil("playing $mime") {
        playbackState == Player.STATE_READY && output.outputs.lastOrNull() == mime
    }

    private fun ExoPlayer.reach(positionMs: Long) {
        output.playedToUs = positionMs * 1_000
        idleUntil("position $positionMs, at $currentPosition") { abs(currentPosition - positionMs) < 100 }
    }

    private fun ExoPlayer.assertAt(positionMs: Long) =
        assertTrue(abs(currentPosition - positionMs) < 100, "position was $currentPosition, expected $positionMs")

    private fun ExoPlayer.selectedAudio() = currentTracks.groups.single { it.isSelected }.getTrackFormat(0).sampleMimeType

    @Test fun aSpeedOtherThanOneDecodesAndOneReturnsToPassthrough() {
        val player = open(eac3)
        player.playing(MimeTypes.AUDIO_E_AC3); player.reach(5_000)
        player.setPlaybackSpeed(1.5f)
        assertEquals(1.5f, player.playbackParameters.speed)
        player.playing(MimeTypes.AUDIO_RAW)
        idleUntil("1.5x in the output") { output.speed == 1.5f }
        player.assertAt(5_000)
        assertTrue(player.playWhenReady)
        player.reach(7_000)
        player.setPlaybackSpeed(1f)
        player.playing(MimeTypes.AUDIO_E_AC3)
        player.assertAt(7_000)
        assertEquals(listOf(1.5f, 1f), speeds)
        assertEquals(emptyList(), failures)
    }

    @Test fun aPausedPlayerStaysPausedAcrossTheSwitch() {
        val player = open(eac3)
        player.playing(MimeTypes.AUDIO_E_AC3); player.reach(5_000)
        player.pause()
        player.setPlaybackSpeed(0.75f)
        player.playing(MimeTypes.AUDIO_RAW)
        assertFalse(player.playWhenReady)
        player.assertAt(5_000)
        assertEquals(listOf(0.75f), speeds)
    }

    @Test fun aSpeedChosenBeforeTheAudioStartsNeverOpensPassthrough() {
        val player = open(eac3, speed = 1.25f)
        player.playing(MimeTypes.AUDIO_RAW)
        assertEquals(listOf(MimeTypes.AUDIO_RAW), output.outputs.distinct())
        assertEquals(1.25f, player.playbackParameters.speed)
    }

    @Test fun theSelectedTrackSurvivesASwitchThatRanksAnotherTrackHigher() {
        decoder(MimeTypes.AUDIO_AAC, hardware = true)
        val preferred = eac3.buildUpon().setChannelCount(6).build()
        val player = open(preferred, aac)
        idleUntil("a first selection") { !player.currentTracks.isEmpty && player.playbackState == Player.STATE_READY }
        val first = player.currentTracks.groups.first { it.getTrackFormat(0).sampleMimeType == MimeTypes.AUDIO_E_AC3 }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(androidx.media3.common.TrackSelectionOverride(first.mediaTrackGroup, 0)).build()
        player.playing(MimeTypes.AUDIO_E_AC3)
        player.setPlaybackSpeed(1.5f)
        player.playing(MimeTypes.AUDIO_RAW)
        assertEquals(MimeTypes.AUDIO_E_AC3, player.selectedAudio())
    }

    @Test fun theAutomaticTrackIsHeldWhenPassthroughRanksAnotherTrackHigher() {
        ShadowMediaCodecList.reset(); MediaCodecUtil.clearDecoderInfoCache()
        decoder(MimeTypes.AUDIO_E_AC3, hardware = true)
        decoder(MimeTypes.AUDIO_AAC, hardware = false)
        val player = open(eac3.buildUpon().setChannelCount(1).build(), aac, volume = 0.5f)
        player.playing(MimeTypes.AUDIO_RAW)
        assertEquals(MimeTypes.AUDIO_E_AC3, player.selectedAudio())
        player.volume = 1f
        player.playing(MimeTypes.AUDIO_E_AC3)
        assertEquals(MimeTypes.AUDIO_E_AC3, player.selectedAudio())
    }

    @Test fun aRefusedOutputFallsBackToPcmOnceAtTheSamePosition() {
        val player = open(eac3)
        player.playing(MimeTypes.AUDIO_E_AC3); player.reach(5_000)
        output.failEncoded = { AudioSink.WriteException(-6, eac3, false) }
        player.playing(MimeTypes.AUDIO_RAW)
        player.assertAt(5_000)
        assertEquals(emptyList(), failures)
        output.failEncoded = null
        val opened = output.outputs.size
        player.setPlaybackSpeed(1.5f); player.setPlaybackSpeed(1f); player.reach(6_000)
        assertFalse(MimeTypes.AUDIO_E_AC3 in output.outputs.drop(opened))
    }

    @Test fun anOutputThatCannotOpenFallsBackToPcm() {
        output.failEncoded = { initialization(eac3) }
        open(eac3).playing(MimeTypes.AUDIO_RAW)
        assertEquals(emptyList(), failures)
    }

    @Test fun anOutputThatRejectsTheConfigurationFallsBackToPcm() {
        output.rejectEncoded = true
        open(eac3).playing(MimeTypes.AUDIO_RAW)
        assertEquals(emptyList(), failures)
    }

    @Test fun playbackFailsWhenPcmFailsToo() {
        output.failEncoded = { initialization(eac3) }
        output.failPcm = true
        open(eac3)
        idleUntil("a failure") { failures.isNotEmpty() }
        assertEquals(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, failures.single().errorCode)
        assertEquals(listOf(MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_RAW), output.outputs.toList())
    }

    @Test fun losingAndRegainingTheReceiverSwitchesBetweenDecodingAndPassthrough() {
        val player = open(eac3)
        player.playing(MimeTypes.AUDIO_E_AC3); player.reach(5_000)
        output.receiver = false
        output.listener!!.onAudioCapabilitiesChanged()
        player.playing(MimeTypes.AUDIO_RAW)
        player.assertAt(5_000)
        output.receiver = true
        output.listener!!.onAudioCapabilitiesChanged()
        player.playing(MimeTypes.AUDIO_E_AC3)
        player.assertAt(5_000)
        assertEquals(emptyList(), failures)
    }

    @Test fun anOutputThatDiesWithItsReceiverReturnsToPassthroughOnReconnect() {
        val player = open(eac3)
        player.playing(MimeTypes.AUDIO_E_AC3); player.reach(5_000)
        output.failEncoded = { output.receiver = false; AudioSink.WriteException(-6, eac3, true) }
        player.playing(MimeTypes.AUDIO_RAW)
        player.assertAt(5_000)
        output.failEncoded = null
        output.receiver = true
        output.listener!!.onAudioCapabilitiesChanged()
        player.playing(MimeTypes.AUDIO_E_AC3)
        assertEquals(emptyList(), failures)
    }

    @Test fun aVolumeBelowFullDecodesAndFullReturnsToPassthrough() {
        val player = open(eac3, volume = 0.4f)
        player.playing(MimeTypes.AUDIO_RAW)
        assertEquals(listOf(MimeTypes.AUDIO_RAW), output.outputs.distinct())
        player.reach(5_000)
        player.volume = 1f
        player.playing(MimeTypes.AUDIO_E_AC3)
        player.assertAt(5_000)
        player.volume = 0f
        player.playing(MimeTypes.AUDIO_RAW)
        player.assertAt(5_000)
    }

    @Test fun anOutputWithoutPassthroughNeverSelectsTracksAgain() {
        output.receiver = false
        val sink = wrapped()
        var changes = 0
        sink.setListener(object : AudioSink.Listener {
            override fun onPositionDiscontinuity() = Unit
            override fun onUnderrun(bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) = Unit
            override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) = Unit
            override fun onAudioCapabilitiesChanged() { changes++ }
        })
        assertFalse(sink.supportsFormat(eac3))
        assertTrue(sink.supportsFormat(pcm))
        sink.setPlaybackParameters(PlaybackParameters(1.5f)); sink.setVolume(0.5f)
        assertEquals(0, changes)
        output.receiver = true
        sink.setVolume(1f); sink.setPlaybackParameters(PlaybackParameters.DEFAULT)
        assertEquals(1, changes)
        assertTrue(sink.supportsFormat(eac3))
    }

    @Test fun theChosenSpeedOutlivesAnEncodedTrackThatResetsIt() {
        val sink = wrapped()
        sink.configure(AudioSink.AudioSinkConfig.Builder(eac3).build())
        sink.setPlaybackParameters(PlaybackParameters(1.5f))
        sink.handleBuffer(ByteBuffer.allocate(4), 0, 1)
        assertEquals(1f, output.speed)
        assertEquals(1.5f, sink.getPlaybackParameters().speed)
    }

    @Test fun aPcmFailureIsNotRetried() {
        output.failPcm = true
        val sink = wrapped()
        sink.configure(AudioSink.AudioSinkConfig.Builder(pcm).build())
        val error = assertFailsWith<AudioSink.InitializationException> { sink.handleBuffer(ByteBuffer.allocate(4), 0, 1) }
        assertFalse(error.isRecoverable)
    }
}
