package org.viptv.app.player

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.interop.UIKitView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import org.viptv.app.features.player.LocalPlayerSession
import platform.AVKit.AVPlayerViewController

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun PlayerSurface(input: PlaybackInput, paused: Boolean, fill: Boolean, modifier: Modifier, observe: (PlayerFact) -> Unit, commands: Flow<PlayerCommand>) {
    val session = LocalPlayerSession.current ?: return
    val playback = session.playback?.takeIf { it.input === input }
    val player = playback?.player as? AVSessionPlayer
    val latestObserve by rememberUpdatedState(observe)
    var captionScale by remember { mutableStateOf(input.preferences.subtitle_font_scale.toFloat().takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: 1f) }
    var captionBackground by remember { mutableStateOf<String?>(input.preferences.subtitle_background_color) }
    val controller = remember { AVPlayerViewController() }

    Box(modifier) {
        UIKitView(
            modifier = Modifier.fillMaxSize(),
            factory = {
                controller.apply {
                    showsPlaybackControls = false
                    videoGravity = fillVideoGravity(fill)
                }.view
            },
            update = { controller.videoGravity = fillVideoGravity(fill) },
        )
        val caption = player?.captions?.text.orEmpty()
        if (caption.isNotEmpty()) CaptionText(caption, captionBacking(captionBackground),
            Color(captionTextArgb(input.preferences.subtitle_text_color)), (22 * captionScale).sp,
            Modifier.align(Alignment.BottomCenter).padding(horizontal = 24.dp, vertical = 32.dp))
    }

    DisposableEffect(playback, player) {
        val screen = { fact: PlayerFact -> latestObserve(fact) }
        player?.showIn(controller)
        playback?.attach(screen)
        onDispose {
            playback?.detach(screen)
            player?.leave(controller)
        }
    }

    LaunchedEffect(playback, player, commands) {
        if (playback == null || player == null) return@LaunchedEffect
        commands.collect { command ->
            try {
                when (command) {
                    is PlayerCommand.Seek -> session.seekTo(playback, command.positionMillis)
                    is PlayerCommand.Volume -> player.volume = command.value
                    is PlayerCommand.SubtitleSize -> captionScale = command.value.takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: 1f
                    is PlayerCommand.SubtitleBackground -> captionBackground = command.color
                    is PlayerCommand.SelectTrack -> player.select(command.kind, command.id)
                    is PlayerCommand.Speed -> IosPlayback.owner.changeSpeed(command.value)
                }
                player.report(PlayerFact.Properties(player.volume, IosPlayback.owner.speed, captionScale))
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { input.controlFailed(command.control, error.controlCause(), command.failureObserver(player::report)) }
        }
    }
}
