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
import org.viptv.app.components.dismissScrim
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.rememberArriveFade
import org.viptv.app.components.insetFocusOutline
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.subtitleMode
import org.viptv.app.features.settings.PhonePreferenceDialog
import org.viptv.app.features.settings.PhonePreferenceField
import org.viptv.app.features.settings.PhonePreferenceSegments
import org.viptv.app.features.settings.phonePreferenceLanguage
import org.viptv.app.features.settings.subtitleModeLabel
import org.viptv.app.player.*
import org.viptv.app.theme.Palette

@Composable
internal fun PlaybackTrackPicker(tracks: PlaybackTracks, select: (PlayerCommand.SelectTrack) -> Unit,
    close: () -> Unit, phone: Boolean, setSize: (Float) -> Unit,
    preferences: ProfilePreferences, onPreferences: (ProfilePreferences) -> Unit,
    setBackground: (String?) -> Unit, insets: WindowInsets, bottomInset: Dp = 76.dp, openSettings: (() -> Unit)? = null,
    pendingSubtitle: SubtitleSelection? = null, subtitleError: SubtitleSelection? = null, retrySubtitle: () -> Unit = {},
    pendingAudio: Int? = null, audioError: Int? = null, retryAudio: () -> Unit = {}, subtitleSync: SubtitleSyncSession? = null,
    offsets: PlaybackOffsets? = null, openSync: (SyncKind) -> Unit = {}, onExternalScreen: Boolean = false) {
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
            val panel = if (phone) Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(0.82f)
                else Modifier.align(Alignment.BottomEnd).padding(end = 150.dp, bottom = bottomInset).widthIn(max = 680.dp).fillMaxWidth().heightIn(max = 520.dp)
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
                        AudioColumn(tracks.audio, select, scrollable = false, pendingAudio = pendingAudio, audioError = audioError, retryAudio = retryAudio, footer = audioSync)
                        SubtitlesColumn(tracks.subtitles, select, scrollable = false, pendingSubtitle = pendingSubtitle, subtitleError = subtitleError, retrySubtitle = retrySubtitle, footer = subtitleSyncRow, onExternalScreen = onExternalScreen)
                        SubtitleSettings(draft, apply, setSize, setBackground, row = false) { dialog = it }
                        if (onExternalScreen) CaptionLookNote()
                    }
                } else Column(Modifier.weight(1f, fill = false).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    var audioWidth by remember { mutableStateOf<Float?>(null) }
                    val dividerGap = with(LocalDensity.current) { 8.dp.toPx() }
                    Row(Modifier.weight(1f, fill = false).fillMaxWidth()
                        .drawWithContent {
                            drawContent()
                            audioWidth?.let { width ->
                                drawRect(Palette.raised, Offset(width + dividerGap, 0f),
                                    Size(1.dp.toPx(), size.height))
                            }
                        }, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        AudioColumn(tracks.audio, select,
                            (if (tracks.audio.size <= 1 && audioSync == null) Modifier else Modifier.weight(1f))
                                .onGloballyPositioned { audioWidth = it.size.width.toFloat() },
                            pendingAudio = pendingAudio, audioError = audioError, retryAudio = retryAudio, footer = audioSync)
                        SubtitlesColumn(tracks.subtitles, select, Modifier.weight(1.4f), pendingSubtitle = pendingSubtitle, subtitleError = subtitleError, retrySubtitle = retrySubtitle, footer = subtitleSyncRow, onExternalScreen = onExternalScreen)
                    }
                    HorizontalDivider(color = Palette.raised)
                    SubtitleSettings(draft, apply, setSize, setBackground, row = true) { dialog = it }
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
private fun AudioColumn(tracks: List<PlaybackTrack>, select: (PlayerCommand.SelectTrack) -> Unit, modifier: Modifier = Modifier,
    scrollable: Boolean = true, pendingAudio: Int? = null, audioError: Int? = null, retryAudio: () -> Unit = {},
    footer: (@Composable () -> Unit)? = null) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionLabel("Audio")
        if (tracks.size <= 1) {
            Text("Default audio", fontSize = 14.sp, lineHeight = 20.sp, color = Palette.secondary)
        } else if (scrollable) {
            LazyColumn(Modifier.weight(1f, fill = false), topEdgeFade = false) {
                items(tracks, key = { it.id }) { track -> audioRow(track, select, pendingAudio, audioError, retryAudio) }
            }
        } else Column { tracks.forEach { track -> audioRow(track, select, pendingAudio, audioError, retryAudio) } }
        footer?.invoke()
    }
}

@Composable
private fun audioRow(track: PlaybackTrack, select: (PlayerCommand.SelectTrack) -> Unit,
    pendingAudio: Int?, audioError: Int?, retryAudio: () -> Unit) {
    val pending = pendingAudio == track.id
    PlaybackTrackRow(track.name ?: track.label, track.detail, (track.selected && pendingAudio == null) || pending,
        pending = pending, error = if (audioError == track.id) audioTrackErrorCopy else null,
        retry = if (audioError == track.id) retryAudio else null) { select(PlayerCommand.SelectTrack(PlaybackTrackKind.Audio, track.id)) }
}

@Composable
private fun SubtitlesColumn(tracks: List<PlaybackTrack>, select: (PlayerCommand.SelectTrack) -> Unit, modifier: Modifier = Modifier,
    scrollable: Boolean = true, pendingSubtitle: SubtitleSelection? = null, subtitleError: SubtitleSelection? = null,
    retrySubtitle: () -> Unit = {}, footer: (@Composable () -> Unit)? = null, onExternalScreen: Boolean = false) {
    val groups = remember(tracks) { groupSubtitleTracks(tracks) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionLabel("Subtitles")
        if (tracks.isEmpty()) {
            Text("No subtitle tracks available", fontSize = 12.sp, color = Palette.secondary)
        } else if (scrollable) {
            LazyColumn(Modifier.weight(1f, fill = false), topEdgeFade = false) {
                item(key = "off") { offRow(tracks, select, pendingSubtitle, subtitleError, retrySubtitle) }
                items(groups, key = { it.ids.joinToString() }) { group -> groupRow(group, select, pendingSubtitle, subtitleError, retrySubtitle, onExternalScreen) }
            }
        } else Column {
            offRow(tracks, select, pendingSubtitle, subtitleError, retrySubtitle)
            groups.forEach { group -> groupRow(group, select, pendingSubtitle, subtitleError, retrySubtitle, onExternalScreen) }
        }
        footer?.invoke()
    }
}

@Composable
private fun offRow(tracks: List<PlaybackTrack>, select: (PlayerCommand.SelectTrack) -> Unit,
    pendingSubtitle: SubtitleSelection?, subtitleError: SubtitleSelection?, retrySubtitle: () -> Unit) {
    val offPending = pendingSubtitle is SubtitleSelection.Off
    val offSelected = (tracks.none { it.selected } && pendingSubtitle == null) || offPending
    PlaybackTrackRow("Off", null, offSelected,
        pending = offPending,
        error = if (subtitleError is SubtitleSelection.Off) subtitleTrackErrorCopy else null,
        retry = if (subtitleError is SubtitleSelection.Off) retrySubtitle else null) {
        select(PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, null))
    }
}

@Composable
private fun groupRow(group: SubtitleGroup, select: (PlayerCommand.SelectTrack) -> Unit,
    pendingSubtitle: SubtitleSelection?, subtitleError: SubtitleSelection?, retrySubtitle: () -> Unit, onExternalScreen: Boolean) {
    val unavailable = onExternalScreen && group.fromProvider
    val pending = (pendingSubtitle as? SubtitleSelection.Track)?.let { it.id in group.ids } == true
    val failedId = (subtitleError as? SubtitleSelection.Track)?.takeIf { it.id in group.ids && !unavailable }?.id
    PlaybackTrackRow(group.primary, if (unavailable) ExternalScreenSubtitleRow else group.source, (group.selected && pendingSubtitle == null) || pending,
        pending = pending, enabled = !unavailable,
        error = if (failedId != null) subtitleTrackErrorCopy else null,
        retry = if (failedId != null) retrySubtitle else null) {
        select(PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, group.ids.first()))
    }
}

@Composable
private fun CaptionLookNote() = Text(ExternalScreenCaptionLook, fontSize = 12.sp, lineHeight = 16.sp, color = Palette.secondary)

@Composable
private fun SubtitleSettings(preferences: ProfilePreferences, update: (ProfilePreferences) -> Unit,
    setSize: (Float) -> Unit, setBackground: (String?) -> Unit, row: Boolean,
    openChoice: (PhonePreferenceField) -> Unit) {
    val sections: List<Pair<String, @Composable (Modifier) -> Unit>> = listOf(
        "Show subtitles" to { modifier ->
            SettingsSelectRow(subtitleModeLabel(preferences.subtitleMode, preferences.preferred_audio_language), modifier) { openChoice(PhonePreferenceField.SubtitleMode) }
        },
        "Language" to { modifier ->
            SettingsSelectRow(phonePreferenceLanguage(preferences.preferred_subtitle_language, false), modifier) { openChoice(PhonePreferenceField.SubtitleLanguage) }
        },
        "Size" to { modifier ->
            PhonePreferenceSegments(listOf("0.75" to "Small", "1.0" to "Medium", "1.25" to "Large"),
                preferences.subtitle_font_scale.toString(), true, modifier) { value ->
                val scale = value.toFloatOrNull() ?: return@PhonePreferenceSegments
                setSize(scale)
                update(preferences.copy(subtitle_font_scale = scale.toDouble()))
            }
        },
        "Background" to { modifier ->
            PhonePreferenceSegments(listOf("none" to "None", "box" to "Box"),
                if (preferences.subtitle_background_color.equals("#00000000", true)) "none" else "box", true, modifier) { selected ->
                val background = if (selected == "none") "#00000000" else
                    preferences.subtitle_background_color.takeUnless { it.equals("#00000000", true) } ?: "#B3000000"
                setBackground(if (selected == "none") null else background)
                update(preferences.copy(subtitle_background_color = background))
            }
        })
    val weights = listOf(1.3f, 1f, 1.5f, 1f)
    if (row) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        sections.forEachIndexed { index, (label, content) ->
            SettingSection(label, Modifier.weight(weights[index]), content)
        }
    } else Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        sections.forEach { (label, content) -> SettingSection(label, Modifier, content) }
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
