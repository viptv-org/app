package org.viptv.app.player

import androidx.compose.runtime.Composable

internal actual val opensPlaybackInBackground = true

@Composable
internal actual fun PlayerMediaSession(state: MediaSessionState?, onPlay: () -> Unit, onPause: () -> Unit, onSeek: (Long) -> Unit, onNext: () -> Unit, onPrevious: () -> Unit) = Unit
