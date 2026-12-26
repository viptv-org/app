package org.viptv.app.player

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.interop.UIKitView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import org.viptv.app.features.player.LocalPlayerSession

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun PlayerSurface(input: PlaybackInput, paused: Boolean, fill: Boolean, modifier: Modifier, observe: (PlayerFact) -> Unit, commands: Flow<PlayerCommand>) {
    val session = LocalPlayerSession.current ?: return
    val playback = session.playback?.takeIf { it.input === input }
    val player = playback?.player as? AVSessionPlayer
    val latestObserve by rememberUpdatedState(observe)
    val look by rememberUpdatedState(LocalCaptionLook.current ?: captionLook(input.preferences))
    val cover = rememberCaptionCover()

    BoxWithConstraints(modifier.then(cover.modifier)) {
        UIKitView(
            modifier = Modifier.fillMaxSize(),
            factory = { IosPlayback.view },
            update = { it.fill(fill) },
        )
        val caption = player?.captions?.text.orEmpty()
        if (caption.isNotEmpty()) CaptionText(caption, look, (22 * look.scale).sp, Modifier.align(Alignment.BottomCenter)
            .padding(start = 24.dp, end = 24.dp, bottom = maxHeight * captionRise(32.dp / maxHeight, look.lift, cover.covered)))
    }

    DisposableEffect(playback) {
        val screen = { fact: PlayerFact -> latestObserve(fact) }
        playback?.attach(screen)
        onDispose { playback?.detach(screen) }
    }

    LaunchedEffect(playback, player, commands) {
        if (playback == null || player == null) return@LaunchedEffect
        commands.collect { command ->
            try {
                when (command) {
                    is PlayerCommand.Seek -> session.seekTo(playback, command.positionMillis)
                    is PlayerCommand.Volume -> player.volume = command.value
                    is PlayerCommand.SelectTrack -> player.select(command.kind, command.id, command.providerRestore)
                    is PlayerCommand.Speed -> IosPlayback.owner.changeSpeed(command.value)
                }
                player.report(PlayerFact.Properties(player.volume, IosPlayback.owner.speed, look.scale))
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { input.controlFailed(command.control, error.controlCause(), command.failureObserver(player::report)) }
        }
    }
}
