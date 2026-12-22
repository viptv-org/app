@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import coil3.compose.LocalPlatformContext
import kotlinx.coroutines.launch
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionOptionKey
import platform.AVFAudio.AVAudioSessionInterruptionOptionShouldResume
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeEnded
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionRouteChangeReasonOldDeviceUnavailable
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber

@Composable
internal actual fun PlayerMediaSession(state: MediaSessionState?, onPlay: () -> Unit, onPause: () -> Unit, onSeek: (Long) -> Unit, onNext: () -> Unit, onPrevious: () -> Unit) {
    val latestOnPlay by rememberUpdatedState(onPlay)
    val latestOnPause by rememberUpdatedState(onPause)
    val latestOnSeek by rememberUpdatedState(onSeek)
    val latestOnNext by rememberUpdatedState(onNext)
    val latestOnPrevious by rememberUpdatedState(onPrevious)
    val latestState by rememberUpdatedState(state)
    val scope = rememberCoroutineScope()
    val callbacks = remember {
        IosMediaCallbacks(
            play = { scope.launch { latestOnPlay() } },
            pause = { scope.launch { latestOnPause() } },
            seekTo = { position -> scope.launch { latestOnSeek(position) } },
            next = { scope.launch { latestOnNext() } },
            previous = { scope.launch { latestOnPrevious() } },
        )
    }
    val session = remember { IosNowPlayingSession() }
    val context = LocalPlatformContext.current
    DisposableEffect(session) {
        session.start(callbacks)
        onDispose { session.release() }
    }
    val artwork = state?.metadata?.preferredArtwork()
    LaunchedEffect(session, artwork?.url) {
        val image = artwork?.url?.let { loadIosNowPlayingArtwork(context, it) }
        session.setArtwork(artwork, image)
    }
    LaunchedEffect(session, state) { session.update(state) }
    val interruption = remember {
        PlaybackInterruptionHandler(
            play = callbacks.play,
            pause = callbacks.pause,
            reactivate = IosPlaybackAudioSession::reactivate,
        )
    }
    DisposableEffect(interruption) {
        val center = NSNotificationCenter.defaultCenter
        val interruptionToken = center.addObserverForName(AVAudioSessionInterruptionNotification, `object` = null, queue = null) { notification ->
            val type = (notification?.userInfo?.get(AVAudioSessionInterruptionTypeKey) as? NSNumber)?.unsignedLongValue
            when (type) {
                AVAudioSessionInterruptionTypeBegan -> interruption.began(latestState?.playing == true)
                AVAudioSessionInterruptionTypeEnded -> {
                    val options = (notification?.userInfo?.get(AVAudioSessionInterruptionOptionKey) as? NSNumber)?.unsignedLongValue ?: 0uL
                    interruption.ended(options and AVAudioSessionInterruptionOptionShouldResume != 0uL)
                }
            }
        }
        val routeToken = center.addObserverForName(AVAudioSessionRouteChangeNotification, `object` = null, queue = null) { notification ->
            val reason = (notification?.userInfo?.get(AVAudioSessionRouteChangeReasonKey) as? NSNumber)?.unsignedLongValue
            if (reason == AVAudioSessionRouteChangeReasonOldDeviceUnavailable) interruption.routeLost(latestState?.playing == true)
        }
        onDispose {
            center.removeObserver(interruptionToken)
            center.removeObserver(routeToken)
        }
    }
}
