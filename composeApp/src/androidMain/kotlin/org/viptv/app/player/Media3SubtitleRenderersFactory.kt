package org.viptv.app.player

import android.content.Context
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector

@UnstableApi
internal class Media3SubtitleRenderersFactory(context: Context, private val offsets: PlaybackOffsets,
    private val openingSpeed: () -> Float, private val audioApplied: (RendererTimingRequest<Long>) -> Unit,
    private val embeddedApplied: (RendererTimingRequest<SubtitleTiming>) -> Unit, private val ready: (Media3PcmProbe) -> Unit) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink? =
        super.buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParams)?.let { sink ->
            media3AudioSink(sink, offsets, audioApplied, openingSpeed).also { it.observe(false); ready(it) }
        }

    override fun buildTextRenderers(context: Context, output: TextOutput, outputLooper: Looper, extensionRendererMode: Int,
        out: ArrayList<Renderer>) {
        val built = ArrayList<Renderer>()
        super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, built)
        built.mapTo(out) { renderer ->
            var seen = -1L
            Media3SubtitleDelayRenderer(renderer) {
                val timing = offsets.subtitles.requests.value
                if (!offsets.subtitles.ui.value.providerSelected && seen != timing.revision) {
                    seen = timing.revision
                    embeddedApplied(timing)
                }
                timing.timing.manualUs ?: 0
            }
        }
    }
}

@UnstableApi
internal fun media3AudioSink(sink: AudioSink, offsets: PlaybackOffsets, applied: (RendererTimingRequest<Long>) -> Unit = {},
    openingSpeed: () -> Float): Media3PcmProbe {
    var seen = -1L
    return Media3PcmProbe(Media3AudioDelaySink(Media3PassthroughSink(sink, openingSpeed)) {
        val request = offsets.audioRequests.value
        if (seen != request.revision) { seen = request.revision; applied(request) }
        request.timing
    })
}

@UnstableApi
internal fun media3TrackSelector(context: Context): DefaultTrackSelector = DefaultTrackSelector(context).apply {
    setParameters(buildUponParameters().setAllowInvalidateSelectionsOnRendererCapabilitiesChange(true))
}

@UnstableApi
internal fun media3RendererFactory(context: Context, offsets: PlaybackOffsets, openingSpeed: () -> Float,
    audioApplied: (RendererTimingRequest<Long>) -> Unit = {}, embeddedApplied: (RendererTimingRequest<SubtitleTiming>) -> Unit = {},
    ready: (Media3PcmProbe) -> Unit): DefaultRenderersFactory =
    Media3SubtitleRenderersFactory(context, offsets, openingSpeed, audioApplied, embeddedApplied, ready).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
