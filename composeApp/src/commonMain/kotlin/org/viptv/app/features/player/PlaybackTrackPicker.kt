package org.viptv.app.features.player

import org.viptv.app.components.FocusLazyColumn as LazyColumn

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.composables.icons.lucide.*
import org.viptv.app.components.AccessibleIconButton
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.dismissScrim
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.rememberArriveFade
import org.viptv.app.components.revealedOnFailure
import org.viptv.app.components.insetFocusOutline
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.subtitleMode
import org.viptv.app.features.settings.PhonePreferenceDialog
import org.viptv.app.features.settings.PhonePreferenceField
import org.viptv.app.features.settings.PhonePreferenceSegments
import org.viptv.app.features.settings.SubtitleColourSwatches
import org.viptv.app.features.settings.SubtitleShadowNote
import org.viptv.app.features.settings.SubtitleStyleSetting
import org.viptv.app.features.settings.choosePanel
import org.viptv.app.features.settings.panelChoices
import org.viptv.app.features.settings.panelSelected
import org.viptv.app.features.settings.phonePreferenceLanguage
import org.viptv.app.features.settings.subtitleModeLabel
import org.viptv.app.features.settings.subtitleStyleSettings
import org.viptv.app.player.*
import org.viptv.app.state.PLAYER_SETTINGS_TARGET
import org.viptv.app.state.preferenceTarget
import org.viptv.app.theme.Palette

@Composable
internal fun PlaybackTrackPicker(tracks: PlaybackTracks, choose: (PlayerCommand.SelectTrack) -> Unit,
    close: () -> Unit, phone: Boolean,
    preferences: ProfilePreferences, onPreferences: (ProfilePreferences) -> Unit, shownBox: String, insets: WindowInsets, bottomInset: Dp = 76.dp, openSettings: (() -> Unit)? = null,
    pendingSubtitle: SubtitleSelection? = null, subtitleError: SubtitleSelection? = null, retrySubtitle: () -> Unit = {},
    pendingAudio: Int? = null, audioError: Int? = null, retryAudio: () -> Unit = {}, subtitleSync: SubtitleSyncSession? = null,
    offsets: PlaybackOffsets? = null, openSync: (SyncKind) -> Unit = {}, onExternalScreen: Boolean = false, presses: TrackPanelPresses = remember { TrackPanelPresses() }) {
    val select = { choice: PlayerCommand.SelectTrack -> presses.pressed(choice); choose(choice) }
    val timing = subtitleSync?.ui?.collectAsState()?.value
    val support = offsets?.supported?.collectAsState()?.value
    val values = offsets?.state?.collectAsState()?.value
    val audioSync: (@Composable () -> Unit)? = if (support?.audio == true && values != null) {
        { PlaybackTrackRow(syncTitle(SyncKind.Audio), offsetLabel(values.audioUs), false, action = true) { openSync(SyncKind.Audio) } }
    } else null
    val subtitlesOn = tracks.subtitles.any { it.selected } || pendingSubtitle is SubtitleSelection.Track
    val providerUnavailable = onExternalScreen && tracks.hasProviderSubtitle
    val subtitleSyncRow: (@Composable () -> Unit)? = if ((support?.subtitles == true || timing?.providerSelected == true) && values != null) {
        { PlaybackTrackRow(syncTitle(SyncKind.Subtitle), if (providerUnavailable) ExternalScreenSubtitleRow
            else if (subtitlesOn) offsetLabel(values.subtitleUs) else SUBTITLES_OFF, false,
            action = true, enabled = subtitlesOn && !providerUnavailable) { openSync(SyncKind.Subtitle) } }
    } else null
    var showTiming by remember(subtitleSync) { mutableStateOf(false) }
    val reveal = rememberArriveFade()
    var dialog by remember { mutableStateOf<PhonePreferenceField?>(null) }
    var draft by remember(preferences) { mutableStateOf(preferences) }
    val apply = { next: ProfilePreferences -> draft = next; onPreferences(next) }
    val initial = remember { FocusRequester() }
    org.viptv.app.components.InputPopup(onDismissRequest = close, properties = PopupProperties(focusable = true)) {
        BoxWithConstraints(Modifier.fillMaxSize().alpha(reveal)) {
            Box(Modifier.fillMaxSize().dismissScrim(close))
            val short = !phone && maxHeight - bottomInset < ShortPanelHeight * LocalDensity.current.fontScale
            val panel = if (phone) Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(0.82f)
                else Modifier.align(Alignment.BottomEnd).padding(end = 150.dp, bottom = bottomInset).widthIn(max = 680.dp).fillMaxWidth().heightIn(max = 600.dp)
            Column(panel.clip(RoundedCornerShape(if (phone) 0.dp else 12.dp)).background(Palette.surface)
                .semantics { paneTitle = if (showTiming) "Subtitle timing" else "Audio and subtitles" }
                .border(1.dp, Palette.raised, RoundedCornerShape(if (phone) 0.dp else 12.dp))
                .then(if (phone) Modifier.windowInsetsPadding(insets.endSheet()) else Modifier)
                .padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (showTiming) "Subtitle timing" else "Audio & subtitles", Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    AccessibleIconButton(Lucide.X, "Close track selection", close, modifier = Modifier.focusRequester(initial), iconSize = 16.dp, wash = null)
                }
                if (showTiming && subtitleSync != null) {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        SubtitleTimingChoices(subtitleSync, offsets = offsets) { label, selected, action ->
                            PlaybackTrackRow(label, null, selected == true, action = selected == null, choose = action)
                        }
                    }
                } else if (phone) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        AudioColumn(tracks.audio, select, presses, scrollable = false, pendingAudio = pendingAudio, audioError = audioError, retryAudio = retryAudio, footer = audioSync)
                        SubtitlesColumn(tracks.subtitles, select, presses, scrollable = false, pendingSubtitle = pendingSubtitle, subtitleError = subtitleError, retrySubtitle = retrySubtitle, footer = subtitleSyncRow, onExternalScreen = onExternalScreen)
                        SubtitleSettings(draft, apply, shownBox, row = false) { dialog = it }
                        if (onExternalScreen) CaptionLookNote()
                    }
                } else Column(Modifier.weight(1f, fill = false).fillMaxWidth().then(if (short) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    var audioWidth by remember { mutableStateOf<Float?>(null) }
                    val dividerGap = with(LocalDensity.current) { 8.dp.toPx() }
                    Row((if (short) Modifier else Modifier.weight(1f, fill = false)).fillMaxWidth()
                        .drawWithContent {
                            drawContent()
                            audioWidth?.let { width ->
                                drawRect(Palette.raised, Offset(width + dividerGap, 0f),
                                    Size(1.dp.toPx(), size.height))
                            }
                        }, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        AudioColumn(tracks.audio, select, presses,
                            (if (tracks.audio.size <= 1 && audioSync == null) Modifier else Modifier.weight(1f))
                                .onGloballyPositioned { audioWidth = it.size.width.toFloat() },
                            scrollable = !short, pendingAudio = pendingAudio, audioError = audioError, retryAudio = retryAudio, footer = audioSync)
                        SubtitlesColumn(tracks.subtitles, select, presses, Modifier.weight(1.4f), scrollable = !short, pendingSubtitle = pendingSubtitle, subtitleError = subtitleError, retrySubtitle = retrySubtitle, footer = subtitleSyncRow, onExternalScreen = onExternalScreen)
                    }
                    HorizontalDivider(color = Palette.raised)
                    SubtitleSettings(draft, apply, shownBox, row = true) { dialog = it }
                    if (onExternalScreen) CaptionLookNote()
                }
                if (!showTiming && timing?.providerSelected == true && !onExternalScreen) PlaybackTrackRow(subtitleTimingLabel(timing), null, false) { showTiming = true }
                if (openSettings != null && !showTiming) PlaybackSettingsLink(openSettings)
            }
        }
        LaunchedEffect(showTiming) { withFrameNanos { }; initial.requestFocus() }
    }
    dialog?.let { field ->
        PhonePreferenceDialog(field, draft, busy = false, update = apply, close = { dialog = null })
    }
}

// Below this the track lists would have no room beside the settings.
private val ShortPanelHeight = 480.dp

internal const val PLAYER_SETTINGS_LINK = "Subtitles & audio settings"

internal const val subtitleTrackErrorCopy = "Couldn't load subtitles."

internal const val audioTrackErrorCopy = "Couldn't switch audio."

@Composable
private fun PlaybackSettingsLink(open: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    HorizontalDivider(color = Palette.raised)
    Row(Modifier.fillMaxWidth().height(40.dp).onFocusChanged { focused = it.isFocused }
        .insetFocusOutline(focused, 8.dp, width = 2.dp).clip(RoundedCornerShape(8.dp))
        .pointerClickable(role = Role.Button, onClick = open, shape = RoundedCornerShape(8.dp)).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Lucide.Settings, null, Modifier.size(16.dp))
        Text(PLAYER_SETTINGS_LINK, Modifier.weight(1f), fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
        Icon(Lucide.ChevronRight, null, Modifier.size(16.dp), tint = Palette.secondary)
    }
}

@Composable
private fun SectionLabel(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, fontSize = 12.sp, color = Palette.secondary, fontWeight = FontWeight.SemiBold)

@Composable
private fun AudioColumn(tracks: List<PlaybackTrack>, select: (PlayerCommand.SelectTrack) -> Unit, presses: TrackPanelPresses, modifier: Modifier = Modifier,
    scrollable: Boolean = true, pendingAudio: Int? = null, audioError: Int? = null, retryAudio: () -> Unit = {},
    footer: (@Composable () -> Unit)? = null) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionLabel("Audio")
        if (tracks.size <= 1) {
            Text("Default audio", fontSize = 14.sp, lineHeight = 20.sp, color = Palette.secondary)
        } else if (scrollable) {
            LazyColumn(Modifier.weight(1f, fill = false), topEdgeFade = false) {
                items(tracks, key = { it.id }) { track -> audioRow(track, select, presses, pendingAudio, audioError, retryAudio) }
            }
        } else Column { tracks.forEach { track -> audioRow(track, select, presses, pendingAudio, audioError, retryAudio) } }
        footer?.invoke()
    }
}

@Composable
private fun audioRow(track: PlaybackTrack, select: (PlayerCommand.SelectTrack) -> Unit, presses: TrackPanelPresses,
    pendingAudio: Int?, audioError: Int?, retryAudio: () -> Unit) {
    val pending = pendingAudio == track.id
    val unsaved = presses.unsaved(PlaybackTrackKind.Audio, listOf(track.id))
    PlaybackTrackRow(track.name ?: track.label, track.detail, (track.selected && pendingAudio == null) || pending, unsaved.reveal,
        pending = pending, error = if (audioError == track.id) audioTrackErrorCopy else unsaved.reason,
        retry = if (audioError == track.id) retryAudio else unsaved.retry) { select(PlayerCommand.SelectTrack(PlaybackTrackKind.Audio, track.id)) }
}

@Composable
private fun SubtitlesColumn(tracks: List<PlaybackTrack>, select: (PlayerCommand.SelectTrack) -> Unit, presses: TrackPanelPresses, modifier: Modifier = Modifier,
    scrollable: Boolean = true, pendingSubtitle: SubtitleSelection? = null, subtitleError: SubtitleSelection? = null,
    retrySubtitle: () -> Unit = {}, footer: (@Composable () -> Unit)? = null, onExternalScreen: Boolean = false) {
    val groups = remember(tracks) { groupSubtitleTracks(tracks) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionLabel("Subtitles")
        if (tracks.isEmpty()) {
            Text("No subtitle tracks available", fontSize = 12.sp, color = Palette.secondary)
        } else if (scrollable) {
            LazyColumn(Modifier.weight(1f, fill = false), topEdgeFade = false) {
                item(key = "off") { offRow(tracks, select, presses, pendingSubtitle, subtitleError, retrySubtitle) }
                items(groups, key = { it.ids.joinToString() }) { group -> groupRow(group, select, presses, pendingSubtitle, subtitleError, retrySubtitle, onExternalScreen) }
            }
        } else Column {
            offRow(tracks, select, presses, pendingSubtitle, subtitleError, retrySubtitle)
            groups.forEach { group -> groupRow(group, select, presses, pendingSubtitle, subtitleError, retrySubtitle, onExternalScreen) }
        }
        footer?.invoke()
    }
}

@Composable
private fun offRow(tracks: List<PlaybackTrack>, select: (PlayerCommand.SelectTrack) -> Unit, presses: TrackPanelPresses,
    pendingSubtitle: SubtitleSelection?, subtitleError: SubtitleSelection?, retrySubtitle: () -> Unit) {
    val offPending = pendingSubtitle is SubtitleSelection.Off
    val offSelected = (tracks.none { it.selected } && pendingSubtitle == null) || offPending
    val unsaved = presses.unsaved(PlaybackTrackKind.Subtitle, listOf(null))
    PlaybackTrackRow("Off", null, offSelected, unsaved.reveal,
        pending = offPending,
        error = if (subtitleError is SubtitleSelection.Off) subtitleTrackErrorCopy else unsaved.reason,
        retry = if (subtitleError is SubtitleSelection.Off) retrySubtitle else unsaved.retry) {
        select(PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, null))
    }
}

@Composable
private fun groupRow(group: SubtitleGroup, select: (PlayerCommand.SelectTrack) -> Unit, presses: TrackPanelPresses,
    pendingSubtitle: SubtitleSelection?, subtitleError: SubtitleSelection?, retrySubtitle: () -> Unit, onExternalScreen: Boolean) {
    val unavailable = onExternalScreen && group.fromProvider
    val pending = (pendingSubtitle as? SubtitleSelection.Track)?.let { it.id in group.ids } == true
    val failedId = (subtitleError as? SubtitleSelection.Track)?.takeIf { it.id in group.ids && !unavailable }?.id
    val unsaved = presses.unsaved(PlaybackTrackKind.Subtitle, group.ids)
    PlaybackTrackRow(group.primary, if (unavailable) ExternalScreenSubtitleRow else group.source, (group.selected && pendingSubtitle == null) || pending, unsaved.reveal,
        pending = pending, enabled = !unavailable,
        error = if (failedId != null) subtitleTrackErrorCopy else unsaved.reason,
        retry = if (failedId != null) retrySubtitle else unsaved.retry) {
        select(PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, group.ids.first()))
    }
}

@Composable
private fun CaptionLookNote() = Text(ExternalScreenCaptionLook, fontSize = 12.sp, lineHeight = 16.sp, color = Palette.secondary)

@Composable
private fun SubtitleSettings(preferences: ProfilePreferences, update: (ProfilePreferences) -> Unit, shownBox: String, row: Boolean,
    openChoice: (PhonePreferenceField) -> Unit) {
    val style = subtitleStyleSettings(preferences)
    @Composable fun Section(label: String, modifier: Modifier) = SettingSection(label, modifier) { content ->
        when (val setting = style.firstOrNull { it.row == label }) {
            null -> if (label == "Language") SettingsSelectRow(phonePreferenceLanguage(preferences.preferred_subtitle_language, false), content) { openChoice(PhonePreferenceField.SubtitleLanguage) }
                else SettingsSelectRow(subtitleModeLabel(preferences.subtitleMode, preferences.preferred_audio_language), content) { openChoice(PhonePreferenceField.SubtitleMode) }
            SubtitleStyleSetting.TextColour -> SubtitleColourSwatches(setting.selected(preferences), true, content, 40.dp) { update(setting.choose(preferences, it)) }
            else -> {
                PhonePreferenceSegments(setting.panelChoices.map { it to it }, setting.panelSelected(preferences), true, content) {
                    update(setting.choosePanel(preferences, it, shownBox)) }
                if (setting == SubtitleStyleSetting.EdgeStyle) SubtitleShadowNote(preferences)
            }
        }
    }
    val rows = listOf(listOf("Show subtitles" to 1.3f, "Language" to 1f, "Size" to 1.5f, "Background" to 1f),
        listOf("Text colour" to null, "Edge style" to 1f, "Position" to 1f)).map { line ->
            line.filter { (label, _) -> label in listOf("Show subtitles", "Language") || style.any { it.row == label } } }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        rows.forEach { line ->
            if (row) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                line.forEach { (label, weight) -> Section(label, if (weight == null) Modifier.width(IntrinsicSize.Max) else Modifier.weight(weight)) }
            } else line.forEach { (label, _) -> Section(label, Modifier) }
        }
        val target = preferenceTarget(PLAYER_SETTINGS_TARGET)
        MutationFailure(target, Modifier.revealedOnFailure(target))
    }
}

@Composable
private fun SettingSection(label: String, modifier: Modifier = Modifier, content: @Composable (Modifier) -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionLabel(label)
        content(Modifier.fillMaxWidth())
    }
}

@Composable
private fun SettingsSelectRow(value: String, modifier: Modifier = Modifier, choose: () -> Unit) {
    Row(modifier.height(40.dp).clip(RoundedCornerShape(20.dp)).background(Color(0xFF272727))
        .pointerClickable(role = Role.Button, shape = RoundedCornerShape(20.dp), onClick = choose)
        .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(value, Modifier.weight(1f), fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Palette.text)
        Icon(Lucide.ChevronRight, null, Modifier.size(16.dp), tint = Palette.tertiary)
    }
}
