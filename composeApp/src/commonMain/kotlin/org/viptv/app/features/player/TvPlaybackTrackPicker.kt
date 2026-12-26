package org.viptv.app.features.player

import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.components.TvAction
import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.rememberTvDrawerMotion
import org.viptv.app.components.tvBackdropBlur
import org.viptv.app.components.tvSurfaceInk
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.features.settings.SubtitleStyleSetting
import org.viptv.app.player.*
import org.viptv.app.theme.Palette

@Composable
internal fun TvPlaybackTrackPicker(tracks: PlaybackTracks, preferences: ProfilePreferences, updatePreferences: (ProfilePreferences) -> Unit,
    scale: Float, send: (PlayerCommand) -> Unit,
    close: () -> Unit, initialSubtitle: Int? = null, dismissChanged: ((() -> Unit)?) -> Unit,
    openSettings: (() -> Unit)? = null, pendingSubtitle: SubtitleSelection? = null,
    subtitleError: SubtitleSelection? = null, pendingAudio: Int? = null, audioError: Int? = null, subtitleSync: SubtitleSyncSession? = null,
    offsets: PlaybackOffsets? = null, openSync: (SyncKind) -> Unit = {}, presses: TrackPanelPresses = remember { TrackPanelPresses() }) {
    val select = { choice: PlayerCommand.SelectTrack -> presses.pressed(choice); send(choice) }
    val timing = subtitleSync?.ui?.collectAsState()?.value
    val support = offsets?.supported?.collectAsState()?.value
    val values = offsets?.state?.collectAsState()?.value
    val subtitlesOn = tracks.subtitles.any { it.selected } || pendingSubtitle is SubtitleSelection.Track
    var showTiming by remember(subtitleSync) { mutableStateOf(false) }
    var styling by remember { mutableStateOf<SubtitleStyleSetting?>(null) }
    val initial = remember { FocusRequester() }
    val subtitleFocus = tracks.subtitles.find { it.id == initialSubtitle } ?: tracks.subtitles.find { it.selected }
    val preferAudio = tracks.subtitles.isEmpty() && tracks.audio.isNotEmpty()
    val audioFocus = tracks.audio.find { it.selected } ?: tracks.audio.firstOrNull()
    val motion = rememberTvDrawerMotion(close)
    DisposableEffect(motion.dismiss) {
        dismissChanged { if (styling == null) motion.dismiss() else styling = null }
        onDispose { dismissChanged(null) }
    }
        Box(Modifier.fillMaxSize().focusProperties { onExit = { cancelFocusChange() } }.focusGroup()
            .semantics { paneTitle = "Audio and subtitles" }) {
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(540.dp * scale).subtitleObstacle()
                .graphicsLayer { translationY = this.size.height * (1f - motion.progress.value) }
                .clip(RoundedCornerShape(topStart = 24.dp * scale, topEnd = 24.dp * scale))
                .tvBackdropBlur(30.dp * scale).background(Color(0xFF161618).copy(alpha = .9f))
                .padding(start = 76.dp * scale, top = 48.dp * scale, bottom = if (openSettings != null) 28.dp * scale else 0.dp)) {
                if (showTiming && subtitleSync != null) {
                    LazyColumn(Modifier.weight(1f).width(1000.dp * scale), tvScale = scale) {
                        item {
                            SubtitleTimingChoices(subtitleSync, 24 * scale / 14, offsets) { label, selected, action ->
                                TvTrackRow(label, selected == true, scale, if (label == "Earlier by 0.5 s") initial else null,
                                    selectionState = selected, choose = action)
                            }
                        }
                    }
                } else Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(80.dp * scale)) {
                    TvTrackColumn("Audio", Modifier.width(520.dp * scale), scale) {
                        if (tracks.audio.size <= 1) item { Text("Default audio", color = Palette.secondary, fontSize = (24 * scale).sp) }
                        else items(tracks.audio, key = { it.id }) { track ->
                            val pending = pendingAudio == track.id
                            val failed = audioError == track.id
                            val unsaved = presses.unsaved(PlaybackTrackKind.Audio, listOf(track.id))
                            TvTrackRow(track.label, (track.selected && pendingAudio == null) || pending, scale,
                            if (preferAudio && track.id == audioFocus?.id) initial else null, pending = pending,
                            error = if (failed) audioTrackErrorCopy else unsaved.reason, modifier = unsaved.reveal) { select(PlayerCommand.SelectTrack(PlaybackTrackKind.Audio, track.id)) } }
                        if (support?.audio == true && values != null) item(key = "audio-sync") {
                            TvTrackRow("${syncTitle(SyncKind.Audio)}  ${offsetLabel(values.audioUs)}", false, scale, null) { openSync(SyncKind.Audio) }
                        }
                    }
                    TvTrackColumn("Subtitles", Modifier.width(520.dp * scale), scale) {
                        item {
                            val unsaved = presses.unsaved(PlaybackTrackKind.Subtitle, listOf(null))
                            TvTrackRow("Off", tracks.subtitles.none { it.selected } && pendingSubtitle == null || pendingSubtitle is SubtitleSelection.Off, scale,
                            if (!preferAudio && subtitleFocus == null) initial else null,
                            pending = pendingSubtitle is SubtitleSelection.Off,
                            error = if (subtitleError is SubtitleSelection.Off) subtitleTrackErrorCopy else unsaved.reason, modifier = unsaved.reveal) { select(PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, null)) } }
                        items(tracks.subtitles, key = { it.id }) { track ->
                            val pending = (pendingSubtitle as? SubtitleSelection.Track)?.id == track.id
                            val failed = (subtitleError as? SubtitleSelection.Track)?.id == track.id
                            val unsaved = presses.unsaved(PlaybackTrackKind.Subtitle, listOf(track.id))
                            TvTrackRow(track.label, (track.selected && pendingSubtitle == null) || pending, scale,
                            if (!preferAudio && track.id == subtitleFocus?.id) initial else null, pending = pending,
                            error = if (failed) subtitleTrackErrorCopy else unsaved.reason, modifier = unsaved.reveal) { select(PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, track.id)) } }
                        if ((support?.subtitles == true || timing?.providerSelected == true) && values != null) item(key = "subtitle-sync") {
                            TvTrackRow("${syncTitle(SyncKind.Subtitle)}  ${if (subtitlesOn) offsetLabel(values.subtitleUs) else SUBTITLES_OFF}", false, scale, null,
                                enabled = subtitlesOn) { openSync(SyncKind.Subtitle) }
                        }
                    }
                    TvSubtitleStyleColumn(preferences, updatePreferences, presses, styling, { styling = it }, Modifier.width(520.dp * scale), scale,
                        timing = if (timing?.providerSelected == true) {
                            { TvTrackRow(subtitleTimingLabel(timing), false, scale, null) { showTiming = true } }
                        } else null)
                }
                if (openSettings != null && !showTiming) TvAction(Modifier.width(520.dp * scale).heightIn(min = 64.dp * scale), scale, activate = openSettings,
                    background = Color.Transparent, arrangement = Arrangement.Start, contentPadding = PaddingValues(horizontal = 20.dp * scale)) { tint ->
                    Box(Modifier.width(40.dp * scale)) { Icon(Lucide.Settings, null, Modifier.size(24.dp * scale), tint) }
                    Text(PLAYER_SETTINGS_LINK, Modifier.weight(1f), color = tvSurfaceInk().body,
                        fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp, fontWeight = FontWeight.Medium)
                    Icon(Lucide.ChevronRight, null, Modifier.size(24.dp * scale), tint)
                }
            }
        }
        LaunchedEffect(showTiming) { withFrameNanos { }; initial.requestFocus() }
}

@Composable
internal fun TvTrackColumn(label: String, modifier: Modifier, scale: Float, list: LazyListState = rememberPageListState(),
    content: LazyListScope.() -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp * scale)) {
        Text(label, Modifier.padding(start = 20.dp * scale), color = Palette.secondary, fontSize = (24 * scale).sp,
            lineHeight = (30 * scale).sp, fontWeight = FontWeight.SemiBold)
        LazyColumn(state = list, tvScale = scale, verticalArrangement = Arrangement.spacedBy(6.dp * scale), content = content)
    }
}

@Composable
internal fun TvTrackRow(label: String, selected: Boolean, scale: Float, requester: FocusRequester?,
    pending: Boolean = false, error: String? = null, selectionState: Boolean? = null, enabled: Boolean = true, modifier: Modifier = Modifier, choose: () -> Unit) {
    val highlighted = selected && !pending
    TvAction(modifier.fillMaxWidth().heightIn(min = (64 * scale).dp).semantics { selectionState?.let { this.selected = it } }, scale, requester = requester, activate = choose,
        enabled = enabled, keepFocus = true,
        background = Color.Transparent, arrangement = Arrangement.Start, contentPadding = PaddingValues(horizontal = 20.dp * scale)) { tint ->
        val surface = tvSurfaceInk()
        Box(Modifier.width(40.dp * scale)) {
            when {
                pending -> CircularProgressIndicator(Modifier.size(22.dp * scale), strokeWidth = 2.dp, color = surface.ink)
                highlighted -> Icon(Lucide.Check, null, Modifier.size(24.dp * scale), tint)
            }
        }
        Column(Modifier.weight(1f).padding(vertical = if (error == null) 0.dp else 10.dp * scale)) {
            Text(label, color = if (!highlighted) surface.body else surface.ink,
                fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
            if (error != null) Text(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = surface.danger,
                fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp)
        }
    }
}
