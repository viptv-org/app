package org.viptv.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupProperties
import com.composables.icons.lucide.*
import org.viptv.app.components.AccessibleIconButton
import org.viptv.app.components.InputPopup
import org.viptv.app.components.TextButton
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.features.settings.SubtitleSettingFailure
import org.viptv.app.state.PLAYER_SETTINGS_TARGET
import org.viptv.app.state.preferenceTarget
import org.viptv.app.components.requestPlacedFocus
import org.viptv.app.components.TvRingRoomScroll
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
import org.viptv.app.theme.Palette

@Composable
internal fun PlaybackTrackPicker(tracks: PlaybackTracks, choose: (PlayerCommand.SelectTrack) -> Unit,
    close: () -> Unit, phone: Boolean,
    preferences: ProfilePreferences, onPreferences: (ProfilePreferences) -> Unit, shownBox: String, insets: WindowInsets, bottomInset: Dp = 76.dp, openSettings: (() -> Unit)? = null,
    pendingSubtitle: SubtitleSelection? = null, subtitleError: SubtitleSelection? = null, retrySubtitle: () -> Unit = {},
    pendingAudio: Int? = null, audioError: Int? = null, retryAudio: () -> Unit = {}, subtitleSync: SubtitleSyncSession? = null,
    offsets: PlaybackOffsets? = null, openSync: (SyncKind) -> Unit = {}, onExternalScreen: Boolean = false,
    discovery: ProviderSubtitleDiscovery = ProviderSubtitleDiscovery.Ready, retryDiscovery: () -> Unit = {},
    restoreSync: SyncKind? = null, restoreSettings: Boolean = false, presses: TrackPanelPresses = remember { TrackPanelPresses() }) {
    val select = { choice: PlayerCommand.SelectTrack -> presses.pressed(choice); choose(choice) }
    val support = offsets?.supported?.collectAsState()?.value
    val audioTiming = offsets?.audioUi?.collectAsState()?.value
    val mutations = LocalPendingMutation.current
    val saveTarget = preferenceTarget(PLAYER_SETTINGS_TARGET)
    val saving = mutations.isPending(saveTarget)
    val revealed = Modifier.revealedOnFailure(saveTarget)
    val timing = subtitleSync?.ui?.collectAsState()?.value
    val selectedSubtitle = tracks.subtitles.firstOrNull { it.selected }
    val groups = remember(tracks.subtitles) { providerSubtitleGroups(tracks.subtitles) }
    var expanded by remember { mutableStateOf(groups.firstOrNull { it.selected && it.releases.size > 1 }?.language) }
    val reveal = rememberArriveFade()
    var dialog by remember { mutableStateOf<PhonePreferenceField?>(null) }
    var draft by remember(preferences) { mutableStateOf(preferences) }
    val apply = { next: ProfilePreferences -> draft = next; onPreferences(next) }
    val initial = remember { FocusRequester() }
    val groupFocus = remember { FocusRequester() }
    val settingsFocus = remember { FocusRequester() }
    val syncFocus = remember { FocusRequester() }
    val closeFocus = remember { FocusRequester() }
    val latestClose by rememberUpdatedState(close)
    val dismissBack = {
        if (expanded != null) {
            expanded = null
            groupFocus.requestPlacedFocus()
        } else latestClose()
        Unit
    }
    InputPopup(onDismissRequest = dismissBack, properties = PopupProperties(focusable = true)) {
        BoxWithConstraints(Modifier.fillMaxSize().alpha(reveal)) {
            Box(Modifier.fillMaxSize().dismissScrim(close))
            val stacked = phone || maxWidth < 600.dp
            val rowHeight = if (stacked) 60.dp else 64.dp
            val panelHeight = if (stacked) maxHeight * .8f else minOf(600.dp, (maxHeight - maxOf(112.dp, bottomInset + 16.dp)).coerceAtLeast(0.dp))
            val panel = Modifier.align(if (stacked) Alignment.BottomCenter else Alignment.BottomEnd)
                .padding(start = 16.dp, end = if (stacked) 16.dp else 24.dp, bottom = if (stacked) 16.dp else bottomInset)
                .then(if (stacked) Modifier.windowInsetsPadding(insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)) else Modifier)
                .then(if (stacked) Modifier else Modifier.widthIn(max = 680.dp)).fillMaxWidth().heightIn(max = panelHeight)
            Column(panel.clip(RoundedCornerShape(16.dp)).background(Palette.surface)
                .semantics { paneTitle = "Audio and subtitles" }
                .border(1.dp, Palette.raised, RoundedCornerShape(16.dp))
                .padding(horizontal = if (stacked) 16.dp else 20.dp, vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth().then(if (stacked) Modifier.pointerInput(close) {
                    var downward = 0f
                    detectVerticalDragGestures(onDragStart = { downward = 0f }, onDragEnd = { if (downward >= 40.dp.toPx()) close() }) { change, amount ->
                        change.consume()
                        downward += amount
                    }
                } else Modifier), verticalAlignment = Alignment.CenterVertically) {
                    Text("Audio & subtitles", Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    AccessibleIconButton(Lucide.X, "Close track selection", close, modifier = Modifier.focusRequester(closeFocus), iconSize = 18.dp, wash = null)
                }
                if (!stacked) Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    SectionLabel("Audio", Modifier.weight(1f))
                    SectionLabel("Subtitles", Modifier.weight(1f))
                }
                val audio: @Composable () -> Unit = {
                    AudioColumn(tracks.audio, select, presses, Modifier.fillMaxWidth(), pendingAudio, audioError, retryAudio, rowHeight, stacked)
                }
                val subtitles: @Composable () -> Unit = {
                    SubtitlesColumn(tracks.subtitles, groups, select, presses, Modifier.fillMaxWidth(), pendingSubtitle, subtitleError, retrySubtitle,
                        onExternalScreen, expanded, { expanded = it }, initial, groupFocus, rowHeight, discovery, retryDiscovery, stacked)
                }
                val appearance: @Composable () -> Unit = {
                    SectionLabel("Appearance")
                    SubtitleSettings(draft, apply, shownBox, row = !stacked, saving = saving) { dialog = it }
                    if (mutations.failure(saveTarget) != null) SubtitleSettingFailure(saveTarget, revealed)
                    if (onExternalScreen) CaptionLookNote()
                }
                var audioWidth by remember { mutableFloatStateOf(0f) }
                val separator = Modifier.drawWithContent {
                    drawContent()
                    drawRect(Palette.raised, Offset(audioWidth + 8.dp.toPx(), 0f), Size(1.dp.toPx(), size.height))
                }
                if (!stacked && panelHeight >= 480.dp) {
                    Row(Modifier.weight(1f).fillMaxWidth().then(separator), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        TrackPanelScroll(Modifier.weight(1f).fillMaxHeight().onGloballyPositioned { audioWidth = it.size.width.toFloat() }, audio)
                        TrackPanelScroll(Modifier.weight(1f).fillMaxHeight(), subtitles)
                    }
                    HorizontalDivider(color = Palette.raised)
                    TrackPanelScroll(Modifier.fillMaxWidth().heightIn(max = 206.dp).padding(top = 8.dp), appearance)
                } else TrackPanelScroll(Modifier.weight(1f, fill = false).fillMaxWidth()) {
                    if (stacked) {
                        audio()
                        subtitles()
                    } else Row(Modifier.fillMaxWidth().then(separator), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Box(Modifier.weight(1f).onGloballyPositioned { audioWidth = it.size.width.toFloat() }) { audio() }
                        Box(Modifier.weight(1f)) { subtitles() }
                    }
                    HorizontalDivider(color = Palette.raised)
                    appearance()
                }
                HorizontalDivider(color = Palette.raised)
                Column(Modifier.padding(top = 6.dp)) {
                    SectionLabel("Synchronization")
                    val subtitleReason = when {
                        selectedSubtitle == null -> SUBTITLES_OFF
                        onExternalScreen || support?.subtitles != true -> "Subtitle timing unavailable for this track"
                        else -> null
                    }
                    val audioReason = "Audio timing unavailable here".takeUnless { support?.audio == true }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SyncPanelEntry("Subtitle sync", subtitleReason ?: timing?.let(::subtitleTimingStatus) ?: "Original timing",
                            subtitleReason == null, Modifier.weight(1f).then(if (restoreSync == SyncKind.Subtitle) Modifier.focusRequester(syncFocus) else Modifier)) {
                            openSync(SyncKind.Subtitle)
                        }
                        SyncPanelEntry("Audio sync", audioReason ?: audioTiming?.let(::audioTimingStatus) ?: "Manual 0.0 s",
                            audioReason == null, Modifier.weight(1f).then(if (restoreSync == SyncKind.Audio) Modifier.focusRequester(syncFocus) else Modifier)) {
                            openSync(SyncKind.Audio)
                        }
                    }
                }
                if (openSettings != null) PlaybackSettingsLink(openSettings, settingsFocus)
            }
        }
        LaunchedEffect(Unit) {
            val target = when {
                restoreSettings && openSettings != null -> settingsFocus
                restoreSync != null -> syncFocus
                else -> initial
            }
            if (!target.focusWhenPlaced()) closeFocus.focusWhenPlaced()
        }
    }
    dialog?.let { field ->
        PhonePreferenceDialog(field, draft, busy = saving, update = apply, close = { dialog = null })
    }
}

internal const val PLAYER_SETTINGS_LINK = "Subtitles & audio settings"

internal const val subtitleTrackErrorCopy = "Couldn't select this track. Try again."

internal const val audioTrackErrorCopy = "Couldn't switch audio."

@Composable
private fun TrackPanelScroll(modifier: Modifier, content: @Composable () -> Unit) {
    val scroll = rememberScrollState()
    TvRingRoomScroll(18.dp) {
        Column(modifier.drawWithContent {
            drawContent()
            val fade = 18.dp.toPx().coerceAtMost(size.height)
            if (scroll.canScrollBackward) drawRect(
                Brush.verticalGradient(listOf(Palette.surface, Color.Transparent), startY = 0f, endY = fade),
                size = Size(size.width, fade),
            )
            if (scroll.canScrollForward) drawRect(
                Brush.verticalGradient(listOf(Color.Transparent, Palette.surface), startY = size.height - fade, endY = size.height),
                topLeft = Offset(0f, size.height - fade), size = Size(size.width, fade),
            )
        }.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

@Composable
private fun SyncPanelEntry(title: String, label: String, enabled: Boolean, modifier: Modifier, open: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    Column(modifier.heightIn(min = 48.dp).onFocusChanged { focused = it.isFocused }.insetFocusOutline(focused, 8.dp, width = 2.dp)
        .clip(shape).then(if (enabled) Modifier.pointerClickable(role = Role.Button, onClick = open, shape = shape)
            else Modifier).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.Center) {
        Text(title, color = if (enabled) Palette.text else Palette.secondary, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
        Text(label, color = Palette.secondary, fontSize = 12.sp, lineHeight = 16.sp)
    }
}

@Composable
private fun PlaybackSettingsLink(open: () -> Unit, requester: FocusRequester) {
    var focused by remember { mutableStateOf(false) }
    HorizontalDivider(color = Palette.raised)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).focusRequester(requester).onFocusChanged { focused = it.isFocused }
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
private fun AudioColumn(tracks: List<PlaybackTrack>, select: (PlayerCommand.SelectTrack) -> Unit, presses: TrackPanelPresses, modifier: Modifier,
    pending: Int?, failure: Int?, retry: () -> Unit, rowHeight: Dp, showHeading: Boolean) {
    Column(modifier) {
        if (showHeading) SectionLabel("Audio")
        if (tracks.size <= 1) Text("Default audio", fontSize = 14.sp, lineHeight = 20.sp, color = Palette.secondary)
        else tracks.forEach { track ->
            key(track.id) {
                val unsaved = presses.unsaved(PlaybackTrackKind.Audio, listOf(track.id))
                PlaybackTrackRow(track.name ?: track.label, track.detail, track.selected, unsaved.reveal, pending = pending == track.id,
                    error = if (failure == track.id) audioTrackErrorCopy else unsaved.reason, retry = if (failure == track.id) retry else unsaved.retry,
                    minimumHeight = rowHeight) {
                    select(PlayerCommand.SelectTrack(PlaybackTrackKind.Audio, track.id))
                }
            }
        }
    }
}

@Composable
private fun SubtitlesColumn(tracks: List<PlaybackTrack>, groups: List<ProviderSubtitleGroup>, select: (PlayerCommand.SelectTrack) -> Unit,
    presses: TrackPanelPresses, modifier: Modifier, pending: SubtitleSelection?, failure: SubtitleSelection?, retry: () -> Unit, external: Boolean,
    expanded: String?, expand: (String?) -> Unit, initial: FocusRequester, groupFocus: FocusRequester, rowHeight: Dp,
    discovery: ProviderSubtitleDiscovery, retryDiscovery: () -> Unit, showHeading: Boolean) {
    val selectedTrack = tracks.firstOrNull { it.selected }
    val lastGroup = remember { mutableStateOf<String?>(null) }
    val releaseFocus = remember { FocusRequester() }
    val defaultModifier = Modifier.focusRequester(initial)
    @Composable fun Track(id: Int?, title: String, detail: String?, enabled: Boolean, focus: Modifier) {
        val choice = SubtitleSelection.of(id)
        val unsaved = presses.unsaved(PlaybackTrackKind.Subtitle, listOf(id))
        PlaybackTrackRow(title, detail, selectedTrack?.id == id, focus.then(unsaved.reveal), pending = pending == choice,
            error = if (failure == choice) subtitleTrackErrorCopy else unsaved.reason, retry = if (failure == choice) retry else unsaved.retry,
            enabled = enabled, minimumHeight = rowHeight) {
            select(PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, id))
        }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (showHeading) SectionLabel("Subtitles")
        Track(null, "Off", null, true, if (selectedTrack == null || external && selectedTrack.fromProvider) defaultModifier else Modifier)
        SectionLabel("Embedded tracks")
        val embedded = tracks.filterNot { it.fromProvider }
        if (embedded.isEmpty()) SectionNote("No embedded subtitle tracks")
        embedded.forEach { track -> key(track.id) {
            Track(track.id, track.embeddedSubtitleTitle(), track.embeddedSubtitleDetail(), true, if (track.selected) defaultModifier else Modifier)
        } }
        SectionLabel("Provider subtitles")
        ProviderDiscoveryNote(discovery, groups.isEmpty(), retryDiscovery)
        groups.forEach { group -> key(group.language) {
            val releases = group.releases
            if (releases.size > 1) {
                val unsaved = presses.unsaved(PlaybackTrackKind.Subtitle, releases.map { it.track.id }.takeIf { expanded != group.language }.orEmpty())
                PlaybackTrackRow(group.language, "${releases.size} releases", selected = false,
                    (if (lastGroup.value == group.language) Modifier.focusRequester(groupFocus) else Modifier).then(unsaved.reveal),
                    error = unsaved.reason, retry = unsaved.retry, action = true, minimumHeight = rowHeight, expanded = expanded == group.language) {
                    lastGroup.value = group.language
                    expand(group.language.takeUnless { it == expanded })
                }
            }
            if (releases.size == 1 || expanded == group.language) releases.forEach { release -> key(release.track.id) {
                val focus = when {
                    release.track.selected && !external -> defaultModifier
                    lastGroup.value == group.language && release == releases.first() && !releases.any { it.track.selected } && !external -> Modifier.focusRequester(releaseFocus)
                    else -> Modifier
                }
                Track(release.track.id, release.title, if (external) ExternalScreenSubtitleRow else release.detail, !external, focus)
            } }
        } }
    }
    LaunchedEffect(expanded) {
        if (expanded != null && lastGroup.value == expanded && !external) {
            if (groups.firstOrNull { it.language == expanded }?.selected == true) initial.focusWhenPlaced()
            else releaseFocus.focusWhenPlaced()
        }
    }
}

@Composable
internal fun ProviderDiscoveryNote(discovery: ProviderSubtitleDiscovery, empty: Boolean, retry: () -> Unit) {
    when (discovery) {
        ProviderSubtitleDiscovery.Finding -> SectionNote("Finding subtitles…")
        ProviderSubtitleDiscovery.Failed -> {
            SectionNote("Couldn't find subtitles. Try again.")
            TextButton(onClick = retry) { Text("Try again") }
        }
        ProviderSubtitleDiscovery.Ready -> if (empty) SectionNote("No provider subtitles found")
    }
}

@Composable
private fun SectionNote(label: String) = Text(label, fontSize = 14.sp, lineHeight = 20.sp, color = Palette.secondary)

@Composable
private fun CaptionLookNote() = Text(ExternalScreenCaptionLook, fontSize = 12.sp, lineHeight = 16.sp, color = Palette.secondary)

@Composable
private fun SubtitleSettings(preferences: ProfilePreferences, update: (ProfilePreferences) -> Unit, shownBox: String, row: Boolean, saving: Boolean,
    openChoice: (PhonePreferenceField) -> Unit) {
    val style = subtitleStyleSettings(preferences)
    @Composable fun Section(label: String, modifier: Modifier) = SettingSection(label, modifier) { content ->
        when (val setting = style.firstOrNull { it.row == label }) {
            null -> if (label == "Language") SettingsSelectRow(phonePreferenceLanguage(preferences.preferred_subtitle_language, false), content) { openChoice(PhonePreferenceField.SubtitleLanguage) }
                else SettingsSelectRow(subtitleModeLabel(preferences.subtitleMode, preferences.preferred_audio_language), content) { openChoice(PhonePreferenceField.SubtitleMode) }
            SubtitleStyleSetting.TextColour -> SubtitleColourSwatches(setting.selected(preferences), !saving, content, 44.dp) { update(setting.choose(preferences, it)) }
            else -> {
                PhonePreferenceSegments(setting.panelChoices.map { it to it }, setting.panelSelected(preferences), !saving, content) {
                    update(setting.choosePanel(preferences, it, shownBox)) }
                if (setting == SubtitleStyleSetting.EdgeStyle) SubtitleShadowNote(preferences)
            }
        }
    }
    val rows = listOf(listOf("Show subtitles" to 1.3f, "Language" to 1f, "Size" to 1.5f, "Background" to 1f),
        listOf("Text colour" to null, "Edge style" to 1f, "Position" to 1f)).map { line ->
            line.filter { (label, _) -> label in listOf("Show subtitles", "Language") || style.any { it.row == label } } }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rows.forEach { line ->
            if (row) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                line.forEach { (label, weight) -> Section(label, if (weight == null) Modifier.width(IntrinsicSize.Max) else Modifier.weight(weight)) }
            } else line.forEach { (label, _) -> Section(label, Modifier) }
        }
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
