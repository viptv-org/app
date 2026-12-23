package org.viptv.app.player

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.interop.UIKitView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import platform.AVFoundation.*
import platform.AVKit.AVPlayerViewController
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSURL
import platform.darwin.NSObject

private class AVPlayerLifetime { var active = false; var playRequest = 0L; var appliedInitialSeek = false; var initialTracksRefreshed = false }

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun PlayerSurface(input: PlaybackInput, paused: Boolean, fill: Boolean, modifier: Modifier, observe: (PlayerFact) -> Unit, commands: kotlinx.coroutines.flow.Flow<PlayerCommand>) {
    val player = remember(input.id) { AVPlayer().apply { volume = input.initialVolume.coerceIn(0f, 1f) } }
    val lifetime = remember(player) { AVPlayerLifetime() }
    var captionScale by remember { mutableStateOf(input.preferences.subtitle_font_scale.toFloat().takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: 1f) }
    val screenObserve by rememberUpdatedState(observe)
    val controller = remember { AVPlayerViewController() }
    val owner = IosPlayback.owner
    val playback = remember(player) {
        OwnedPlayback(AVOwnedPlayer(player, input, controller), input.live, reopensToSeek = input.remoteSeek != null) { screenObserve(it) }
    }
    val latestObserve = remember(playback) { { fact: PlayerFact -> onMainThread { owner.observe(playback, fact) } } }
    val scope = rememberCoroutineScope()
    val captions = remember(player) { AVCaptionLayer() }
    val subtitles = remember(player) { AVProviderSubtitles(player, input, scope, captions) { latestObserve(it) } }
    val embeddedCaptions = remember(player) { AVEmbeddedCaptions(captions) }
    var captionBackground by remember { mutableStateOf<String?>(input.preferences.subtitle_background_color) }

    Box(modifier) {
      UIKitView(
        modifier = Modifier.fillMaxSize(),
        factory = {
            controller.apply {
                this.player = player
                showsPlaybackControls = false
                videoGravity = fillVideoGravity(fill)
            }.view
        },
        update = { controller.videoGravity = fillVideoGravity(fill) },
    )
      if (captions.text.isNotEmpty()) CaptionText(captions.text, captionBacking(captionBackground),
          Color(captionTextArgb(input.preferences.subtitle_text_color)), (22 * captionScale).sp,
          Modifier.align(Alignment.BottomCenter).padding(horizontal = 24.dp, vertical = 32.dp))
    }

    LaunchedEffect(subtitles, input.providerSubtitles) {
        input.providerSubtitles.collect { subtitles.sourcesChanged() }
    }

    DisposableEffect(Unit) {
        val holder = Any()
        IosPlaybackAudioSession.hold(holder)
        onDispose { IosPlaybackAudioSession.release(holder) }
    }

    DisposableEffect(playback) {
        owner.open(playback)
        onDispose { owner.close(playback) }
    }

    DisposableEffect(player) {
        lifetime.active = true
        lifetime.appliedInitialSeek = false
        lifetime.initialTracksRefreshed = false
        var disposed = false
        val url = NSURL.URLWithString(input.uri)
        if (url == null) {
            latestObserve(PlayerFact.Failed)
        }
        val item = url?.let { AVPlayerItem(uRL = it) }
        item?.let { embeddedCaptions.attach(it) }
        player.replaceCurrentItemWithPlayerItem(item)
        val center = NSNotificationCenter.defaultCenter
        val endToken = center.addObserverForName(AVPlayerItemDidPlayToEndTimeNotification, `object` = item, queue = null) { _ ->
            if (!disposed) latestObserve(PlayerFact.Status("Ended"))
        }
        val failToken = center.addObserverForName(AVPlayerItemFailedToPlayToEndTimeNotification, `object` = item, queue = null) { _ ->
            if (!disposed) latestObserve(PlayerFact.Failed)
        }
        var progressTicks = 0
        val timeObserver = player.addPeriodicTimeObserverForInterval(
            CMTimeMakeWithSeconds(0.05, 600), queue = null,
        ) { time: CValue<CMTime> ->
            if (disposed || item?.status != AVPlayerItemStatusReadyToPlay) return@addPeriodicTimeObserverForInterval
            if (!lifetime.initialTracksRefreshed) {
                lifetime.initialTracksRefreshed = true
                subtitles.refresh()
            }
            if (!input.live && !lifetime.appliedInitialSeek && input.positionMillis > 0 && item != null) {
                val itemDuration = CMTimeGetSeconds(item.duration)
                if (itemDuration.isFinite() && itemDuration > 0) {
                    lifetime.appliedInitialSeek = true
                    player.seekToTime(CMTimeMakeWithSeconds(input.positionMillis / 1000.0, 600))
                }
            }
            val seconds = CMTimeGetSeconds(time)
            if (seconds.isFinite() && item != null) {
                subtitles.render(((seconds * 1000).toLong() + input.timelineOffsetMillis) * 1000)
                if (progressTicks++ % 10 != 0) return@addPeriodicTimeObserverForInterval
                subtitles.refresh()
                val duration = CMTimeGetSeconds(item.duration).takeIf { it.isFinite() && it > 0 }?.let { (it * 1000).toLong() }
                latestObserve(input.mediaProgress((seconds * 1000).toLong(), duration))
            }
            latestObserve(PlayerFact.Presentation(PresentationProof.NativeRendererPresented))
        }
        latestObserve(PlayerFact.Tracks(PlaybackTracks()))
        onDispose {
            disposed = true
            embeddedCaptions.close()
            subtitles.close()
            captions.close()
            lifetime.active = false; lifetime.playRequest++
            center.removeObserver(endToken)
            center.removeObserver(failToken)
            player.removeTimeObserver(timeObserver)
            player.pause()
            player.replaceCurrentItemWithPlayerItem(null)
        }
    }
    LaunchedEffect(player, commands) {
        commands.collect { command ->
            try {
                when (command) {
                    is PlayerCommand.Seek -> owner.seekTo(command.positionMillis)
                    is PlayerCommand.Volume -> player.volume = command.value.coerceIn(0f, 1f)
                    is PlayerCommand.SubtitleSize -> captionScale = command.value.takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: 1f
                    is PlayerCommand.SubtitleBackground -> captionBackground = command.color
                    is PlayerCommand.SelectTrack -> subtitles.select(command.kind, command.id)
                    is PlayerCommand.Speed -> owner.changeSpeed(command.value)
                }
                latestObserve(PlayerFact.Properties(player.volume, owner.speed, captionScale))
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { input.controlFailed(command.control, error.controlCause(), command.failureObserver(latestObserve)) }
        }
    }
    LaunchedEffect(paused, playback) { owner.compose(playback, paused) }
}
