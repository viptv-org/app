package org.viptv.app.preview

import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.features.player.*
import org.viptv.app.player.*
import org.viptv.app.state.Screen

internal const val PreviewNativeClip = "https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4"

@Composable
internal fun PreviewTvPlayer(variant: String, go: (Screen) -> Unit, backChanged: ((() -> Unit)?) -> Unit, previewMediaUri: String? = null) {
    val scene = when {
        variant.startsWith("Tracks") -> TvPlayerScene.Tracks
        variant.startsWith("Error") -> TvPlayerScene.Error
        variant.startsWith("Skip") -> TvPlayerScene.Skip
        variant.startsWith("Scrub") -> TvPlayerScene.Scrub
        variant == "BufferFast" -> TvPlayerScene.Buffer
        else -> TvPlayerScene.entries.find { it.name == variant } ?: TvPlayerScene.Controls
    }
    val native = variant == "Native"
    val input = remember(native, previewMediaUri) { if (native) PlaybackInput("tv-player-native-qa", previewMediaUri ?: PreviewNativeClip) else null }
    val facts = remember { MutableSharedFlow<PlayerFact>(extraBufferCapacity = 16) }
    LaunchedEffect(variant) {
        if (variant == "BufferFast") { delay(250); facts.emit(PlayerFact.Status("Playing")) }
    }
    var tracks by remember(variant) { mutableStateOf(when (variant) {
        "TracksInvalidFocus" -> PreviewTvPlayback.tracks.copy(subtitles = PreviewTvPlayback.tracks.subtitles.map { it.copy(selected = false) })
        "TracksAudioOnly" -> PreviewTvPlayback.tracks.copy(subtitles = emptyList())
        "TracksEmpty" -> PlaybackTracks(emptyList(), emptyList())
        else -> PreviewTvPlayback.tracks
    }) }
    var paused by remember { mutableStateOf(true) }
    var preferences by remember { mutableStateOf(ProfilePreferences(subtitle_edge_style = "auto", subtitle_lift = 0)) }
    val duration = 3132000L
    val openSources = { go(Screen.Sources) }
    val previewExtras = when {
        variant == "ErrorBackOnly" -> PreviewTvPlayback.extras.copy(failureDescription = "Playback failed. Go back to choose another item.", fallbackLabel = null)
        scene == TvPlayerScene.Skip -> PreviewTvPlayback.extras.copy(skips = listOf(TvSkipRange(0, 10000)))
        variant == "ScrubNoImage" -> PreviewTvPlayback.extras.copy(thumbnails = emptyList())
        else -> PreviewTvPlayback.extras
    }
    val initialPosition = if (scene != TvPlayerScene.Skip) 842000L else when (variant) { "SkipHalf" -> 5000L; "SkipEnd" -> 10000L; else -> 0L }
    val initial = remember { if (native) emptyList() else listOf(PlayerFact.Progress(initialPosition, duration),
        PlayerFact.Tracks(tracks), PlayerFact.Properties(1f, 1.0)) }
    val command: (PlayerCommand) -> Unit = { value ->
        when (value) {
            is PlayerCommand.Seek -> facts.tryEmit(PlayerFact.Progress(value.positionMillis, duration))
            is PlayerCommand.SelectTrack -> {
                tracks = if (value.kind == PlaybackTrackKind.Audio) tracks.copy(audio = tracks.audio.map { it.copy(selected = it.id == value.id) })
                    else tracks.copy(subtitles = tracks.subtitles.map { it.copy(selected = it.id == value.id) })
                facts.tryEmit(PlayerFact.Tracks(tracks))
            }
            else -> Unit
        }
    }
    TvPlayerScreen(input, paused, { paused = !paused }, { fact ->
        if (native) {
            when (fact) {
                is PlayerFact.Status -> { if (fact.name in listOf("Playing", "Paused", "Ended")) paused = fact.name != "Playing"; println("VIPTV_TV_PLAYER_QA status=${fact.name}") }
                is PlayerFact.Progress -> println("VIPTV_TV_PLAYER_QA position=${fact.positionMillis} duration=${fact.durationMillis}")
                is PlayerFact.Tracks -> println("VIPTV_TV_PLAYER_QA audio=${fact.options.audio.size} subtitles=${fact.options.subtitles.size}")
                PlayerFact.Failed -> println("VIPTV_TV_PLAYER_QA failed")
                else -> Unit
            }
        }
    }, { go(Screen.Home) }, if (native) PreviewData.hero.copy(title = "Flower", subtitle = "Public test clip", logo = null) else PreviewData.playerTitle,
        if (native) TvPlaybackExtras(sourceLabel = "Public test clip") else previewExtras,
        openSources.takeUnless { variant == "ErrorBackOnly" }, { openSources() },
        openSources.takeUnless { variant == "ErrorSourceOnly" || variant == "ErrorBackOnly" }, backChanged,
        previewFrame = if (scene == TvPlayerScene.Skip) PreviewTvPlayback.skipFrame else PreviewTvPlayback.frame,
        scene = scene, initialFacts = initial, externalFacts = facts, previewCommand = if (native) null else command,
        preferences = preferences, updatePreferences = { preferences = it },
        trackFocus = if (variant == "TracksInvalidFocus" || variant == "TracksAudioOnly" || variant == "TracksEmpty") 999
            else if (scene == TvPlayerScene.Tracks) 11 else null)
}
