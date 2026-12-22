@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)
package org.viptv.app.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put

@JsFun("""() => typeof navigator !== 'undefined' && navigator.mediaSession != null && typeof navigator.mediaSession.setActionHandler === 'function'""")
private external fun mediaSessionAvailable(): Boolean

@JsFun("""(action, handled) => {
 try {
  navigator.mediaSession.setActionHandler(action, details => {
   let position = 0;
   try { position = details && typeof details.seekTime === 'number' ? details.seekTime * 1000 : 0; } catch (_) {}
   handled(position);
  });
  return true;
 } catch (_) { return false; }
}""")
private external fun installMediaSessionAction(action: String, handled: (Double) -> Unit): Boolean

@JsFun("""(action) => { try { navigator.mediaSession.setActionHandler(action, null); } catch (_) {} }""")
private external fun clearMediaSessionAction(action: String)

@JsFun("""(title, artist, album, artworkJson) => {
 try {
  if (typeof MediaMetadata === 'undefined') return false;
  const artwork = JSON.parse(artworkJson).map(entry => {
   const art = { src: entry.src };
   if (entry.sizes) art.sizes = entry.sizes;
   return art;
  });
  navigator.mediaSession.metadata = new MediaMetadata({ title: title, artist: artist, album: album, artwork: artwork });
  return true;
 } catch (_) { return false; }
}""")
private external fun setMediaSessionMetadata(title: String, artist: String, album: String, artworkJson: String): Boolean

@JsFun("""(playing) => { try { navigator.mediaSession.playbackState = playing ? 'playing' : 'paused'; } catch (_) {} }""")
private external fun setMediaSessionPlaybackState(playing: Boolean)

@JsFun("""(position, duration, rate) => {
 try {
  if (!Number.isFinite(position) || !Number.isFinite(duration) || duration <= 0 || !Number.isFinite(rate) || rate <= 0) return false;
  navigator.mediaSession.setPositionState({ duration: duration, playbackRate: rate, position: Math.max(0, Math.min(position, duration)) });
  return true;
 } catch (_) { return false; }
}""")
private external fun setMediaSessionPositionState(positionSeconds: Double, durationSeconds: Double, rate: Double): Boolean

@JsFun("""() => {
 try {
  const session = navigator.mediaSession;
  if (!session) return;
  try { session.metadata = null; } catch (_) {}
  try { session.playbackState = 'none'; } catch (_) {}
  try { session.setPositionState(); } catch (_) {}
 } catch (_) {}
}""")
private external fun clearMediaSessionMetadata()

@JsFun("""() => {
 try {
  const session = navigator.mediaSession;
  if (!session) return;
  try { session.metadata = null; } catch (_) {}
  try { session.playbackState = 'none'; } catch (_) {}
  try { session.setPositionState(); } catch (_) {}
  for (const action of ['play','pause','seekto','nexttrack','previoustrack']) {
   try { session.setActionHandler(action, null); } catch (_) {}
  }
 } catch (_) {}
}""")
private external fun clearMediaSession()

internal actual val opensPlaybackInBackground = true

@Composable
internal actual fun PlayerMediaSession(state: MediaSessionState?, onPlay: () -> Unit, onPause: () -> Unit, onSeek: (Long) -> Unit, onNext: () -> Unit, onPrevious: () -> Unit) {
    if (!remember { mediaSessionAvailable() }) return
    val latestOnPlay = rememberUpdatedState(onPlay)
    val latestOnPause = rememberUpdatedState(onPause)
    val latestOnSeek = rememberUpdatedState(onSeek)
    val latestOnNext = rememberUpdatedState(onNext)
    val latestOnPrevious = rememberUpdatedState(onPrevious)
    val handlers = remember {
        mapOf(
            MediaSessionAction.Play to { _: Double -> latestOnPlay.value() },
            MediaSessionAction.Pause to { _: Double -> latestOnPause.value() },
            MediaSessionAction.SeekTo to { position: Double -> latestOnSeek.value(position.toLong()) },
            MediaSessionAction.NextTrack to { _: Double -> latestOnNext.value() },
            MediaSessionAction.PreviousTrack to { _: Double -> latestOnPrevious.value() },
        )
    }
    val registered = remember { mutableSetOf<MediaSessionAction>() }
    DisposableEffect(Unit) {
        onDispose {
            registered.clear()
            clearMediaSession()
        }
    }
    LaunchedEffect(state?.metadata, state?.playing) {
        val metadata = state?.metadata
        if (metadata == null) clearMediaSessionMetadata()
        else setMediaSessionMetadata(metadata.title, metadata.artist.orEmpty(), metadata.album.orEmpty(), artworkJson(metadata.artwork))
    }
    LaunchedEffect(state != null, state?.playing) {
        val current = state ?: return@LaunchedEffect
        setMediaSessionPlaybackState(current.playing)
    }
    LaunchedEffect(state?.actions.orEmpty()) {
        val wanted = state?.actions.orEmpty()
        (registered - wanted).forEach { clearMediaSessionAction(it.id); registered.remove(it) }
        (wanted - registered).forEach { if (installMediaSessionAction(it.id, handlers.getValue(it))) registered.add(it) }
    }
    val position = state?.position
    LaunchedEffect(position?.positionMillis?.div(1000L), position?.durationMillis, position?.playbackRate, state?.playing) {
        val current = position ?: return@LaunchedEffect
        setMediaSessionPositionState(current.positionMillis / 1000.0, current.durationMillis / 1000.0, current.playbackRate)
    }
}

private fun artworkJson(artwork: List<MediaSessionArtwork>): String = buildJsonArray {
    artwork.forEach { entry ->
        addJsonObject {
            put("src", entry.url)
            entry.sizes?.let { put("sizes", it) }
        }
    }
}.toString()
