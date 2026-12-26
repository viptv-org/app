package org.viptv.app.features.player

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
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import org.viptv.app.components.TvAction
import org.viptv.app.components.closesOnBack
import org.viptv.app.components.readsInFull
import org.viptv.app.components.dismissScrim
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
    offsets: PlaybackOffsets? = null, openSync: (SyncKind) -> Unit = {}, discovery: ProviderSubtitleDiscovery = ProviderSubtitleDiscovery.Ready,
    retryDiscovery: () -> Unit = {}, restoreSync: SyncKind? = null, restoreSettings: Boolean = false, presses: TrackPanelPresses = remember { TrackPanelPresses() }) {
    val select = { choice: PlayerCommand.SelectTrack -> presses.pressed(choice); send(choice) }
    val timing = subtitleSync?.ui?.collectAsState()?.value
    val support = offsets?.supported?.collectAsState()?.value
    val audioTiming = offsets?.audioUi?.collectAsState()?.value
    val selected = tracks.subtitles.firstOrNull { it.id == initialSubtitle } ?: tracks.subtitles.firstOrNull { it.selected }
    val embedded = tracks.subtitles.filterNot { it.fromProvider }
    val providers = remember(tracks.subtitles) { providerSubtitleGroups(tracks.subtitles) }
    var expanded by remember { mutableStateOf(providers.find { it.selected && it.releases.size > 1 }?.language) }
    var styling by remember { mutableStateOf<SubtitleStyleSetting?>(null) }
    val initial = remember { FocusRequester() }
    val releaseFocus = remember { FocusRequester() }
    val providerFocus = remember { FocusRequester() }
    var usedLanguage by remember { mutableStateOf<String?>(null) }
    val audioSync = remember { FocusRequester() }
    val subtitleTiming = remember { FocusRequester() }
    val settings = remember { FocusRequester() }
    val motion = rememberTvDrawerMotion(close)
    val focus = LocalFocusManager.current
    LaunchedEffect(expanded, usedLanguage) {
        when {
            usedLanguage == null -> Unit
            expanded == usedLanguage -> releaseFocus.focusWhenPlaced()
            expanded == null -> providerFocus.focusWhenPlaced()
        }
    }
    fun dismissBack() {
        when {
            styling != null -> styling = null
            expanded != null -> { usedLanguage = expanded; expanded = null }
            else -> motion.dismiss()
        }
    }
    DisposableEffect(motion.dismiss, expanded, styling) {
        dismissChanged(::dismissBack)
        onDispose { dismissChanged(null) }
    }
    BoxWithConstraints(Modifier.fillMaxSize().repeatPlayerRows().closesOnBack(dismissOnKeyUp = true, close = ::dismissBack)
        .focusProperties { onExit = { cancelFocusChange() } }.focusGroup()
        .semantics { paneTitle = "Audio and subtitles" }) {
        Box(Modifier.fillMaxSize().dismissScrim(motion.dismiss))
        Column(Modifier.align(Alignment.BottomCenter).padding(horizontal = 96.dp * scale, vertical = 54.dp * scale)
            .fillMaxWidth().heightIn(max = minOf(maxHeight - 108.dp * scale, 600.dp * scale)).subtitleObstacle()
            .graphicsLayer { translationY = (this.size.height + 54.dp.toPx() * scale) * (1f - motion.progress.value) }
            .clip(RoundedCornerShape(24.dp * scale)).tvBackdropBlur(30.dp * scale).background(Palette.surface.copy(alpha = .96f))
            .padding(horizontal = 32.dp * scale, vertical = 16.dp * scale), verticalArrangement = Arrangement.spacedBy(8.dp * scale)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Audio & subtitles", Modifier.weight(1f), color = Palette.text, fontSize = (30 * scale).sp, fontWeight = FontWeight.SemiBold)
                TvAction(Modifier.size(64.dp * scale).semantics { contentDescription = "Close track selection" }, scale, round = true, activate = motion.dismiss) {
                    Icon(Lucide.X, null, Modifier.size(26.dp * scale), it)
                }
            }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(24.dp * scale)) {
                TvTrackColumn("Audio", Modifier.weight(1f), scale) {
                    if (tracks.audio.size <= 1) item { TvTrackHeading("Default audio", scale) }
                    else items(tracks.audio, key = { it.id }) { track ->
                        val unsaved = presses.unsaved(PlaybackTrackKind.Audio, listOf(track.id))
                        TvTrackRow(track.name ?: track.label, track.selected, scale, null, secondary = track.detail, modifier = unsaved.reveal,
                            pending = pendingAudio == track.id, error = if (audioError == track.id) audioTrackErrorCopy else unsaved.reason) {
                            select(PlayerCommand.SelectTrack(PlaybackTrackKind.Audio, track.id))
                        }
                    }
                }
                val selectedIndex = when {
                    selected == null -> 0
                    !selected.fromProvider -> embedded.indexOf(selected) + 2
                    else -> {
                        var index = 3 + maxOf(1, embedded.size) + if (discovery != ProviderSubtitleDiscovery.Ready) 1 else 0
                        for (group in providers) {
                            val release = group.releases.indexOfFirst { it.track.id == selected.id }
                            if (release >= 0) { index += if (group.releases.size > 1) release + 1 else 0; break }
                            index += if (expanded == group.language) group.releases.size + 1 else 1
                        }
                        index
                    }
                }
                TvTrackColumn("Subtitles", Modifier.weight(1f), scale, rememberPageListState((selectedIndex - 2).coerceAtLeast(0))) {
                    item(key = "off") { TvSubtitleChoice(null, "Off", null, tracks.subtitles.none { it.selected }, scale,
                        initial.takeIf { selected == null }, pendingSubtitle, subtitleError, presses, select) }
                    item(key = "embedded") { TvTrackHeading("Embedded tracks", scale) }
                    if (embedded.isEmpty()) item(key = "no-embedded") { TvTrackHeading("No embedded subtitle tracks", scale) }
                    items(embedded, key = { it.id }) { track ->
                        TvSubtitleChoice(track.id, track.embeddedSubtitleTitle(), track.embeddedSubtitleDetail(), track.selected, scale,
                            initial.takeIf { selected?.id == track.id }, pendingSubtitle, subtitleError, presses, select)
                    }
                    item(key = "providers") { TvTrackHeading("Provider subtitles", scale) }
                    if (providers.isEmpty() || discovery != ProviderSubtitleDiscovery.Ready) item(key = "discovery") {
                        when (discovery) {
                            ProviderSubtitleDiscovery.Finding -> TvTrackHeading("Finding subtitles…", scale)
                            ProviderSubtitleDiscovery.Failed -> TvTrackRow("Try again", false, scale, null,
                                secondary = "Couldn't find subtitles. Try again.", choose = retryDiscovery)
                            ProviderSubtitleDiscovery.Ready -> TvTrackHeading("No provider subtitles found", scale)
                        }
                    }
                    providers.forEach { group ->
                        val releases = group.releases
                        if (releases.size > 1) item(key = group.language) {
                            val unsaved = presses.unsaved(PlaybackTrackKind.Subtitle, releases.map { it.track.id }.takeIf { expanded != group.language }.orEmpty())
                            TvTrackRow(group.language, false, scale,
                                providerFocus.takeIf { usedLanguage == group.language }, secondary = "${releases.size} releases",
                                modifier = unsaved.reveal, error = unsaved.reason, expanded = expanded == group.language) {
                                usedLanguage = group.language
                                expanded = group.language.takeUnless { it == expanded }
                            }
                        }
                        if (releases.size == 1 || expanded == group.language) items(releases, key = { it.track.id }) { release ->
                            val request = when {
                                expanded == usedLanguage && usedLanguage == group.language &&
                                    release == (releases.firstOrNull { it.track.selected } ?: releases.first()) -> releaseFocus
                                release.track.id == selected?.id -> initial
                                else -> null
                            }
                            TvSubtitleChoice(release.track.id, release.title, release.detail, release.track.selected, scale, request,
                                pendingSubtitle, subtitleError, presses, select)
                        }
                    }
                }
                TvSubtitleStyleColumn(preferences, updatePreferences, presses, styling, { styling = it }, Modifier.weight(1f), scale)
            }
            HorizontalDivider(color = Palette.raised)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp * scale)) {
                Text("Synchronization", color = Palette.secondary, fontSize = (20 * scale).sp, fontWeight = FontWeight.SemiBold)
                val reason = when {
                    selected == null -> "Select subtitles first"
                    support?.subtitles != true && timing?.providerSelected != true -> "Subtitle timing unavailable for this track"
                    else -> null
                }
                Box(Modifier.weight(1f)) {
                    TvTimingEntry("Subtitle sync", reason, timing?.let(::subtitleTimingStatus) ?: "Original timing",
                        scale, subtitleTiming) { openSync(SyncKind.Subtitle) }
                }
                Box(Modifier.weight(1f)) {
                    TvTimingEntry("Audio sync", "Audio timing unavailable here".takeUnless { support?.audio == true },
                        audioTiming?.let(::audioTimingStatus) ?: "Manual 0.0 s", scale, audioSync) { openSync(SyncKind.Audio) }
                }
                if (openSettings != null) TvAction(Modifier.weight(1.3f).heightIn(min = 72.dp * scale), scale, requester = settings, activate = openSettings,
                    background = Color.Transparent, arrangement = Arrangement.Start, contentPadding = PaddingValues(horizontal = 12.dp * scale)) { tint ->
                    Icon(Lucide.Settings, null, Modifier.size(22.dp * scale), tint)
                    Spacer(Modifier.width(10.dp * scale))
                    Text(PLAYER_SETTINGS_LINK, Modifier.weight(1f), color = tvSurfaceInk().body,
                        fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp, fontWeight = FontWeight.Medium)
                    Icon(Lucide.ChevronRight, null, Modifier.size(22.dp * scale), tint)
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        val target = when {
            restoreSettings && openSettings != null -> settings
            restoreSync == SyncKind.Audio && support?.audio == true -> audioSync
            restoreSync == SyncKind.Subtitle && selected != null -> subtitleTiming
            else -> initial
        }
        if (!target.focusWhenPlaced()) focus.moveFocus(FocusDirection.Enter)
    }
}

@Composable
private fun TvTimingEntry(label: String, unavailable: String?, status: String, scale: Float, focus: FocusRequester,
    open: () -> Unit) {
    if (unavailable == null) TvTrackRow(label, false, scale, focus, secondary = status, choose = open)
    else Column(Modifier.fillMaxWidth().heightIn(min = 80.dp * scale)
        .padding(start = 64.dp * scale, end = 16.dp * scale, top = 10.dp * scale, bottom = 10.dp * scale),
        verticalArrangement = Arrangement.Center) {
        Text(label, color = Palette.secondary, fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp, fontWeight = FontWeight.Medium)
        Text(unavailable, color = Palette.secondary, fontSize = (18 * scale).sp, lineHeight = (24 * scale).sp)
    }
}

@Composable
private fun TvTrackHeading(label: String, scale: Float) {
    Text(label, Modifier.padding(start = 16.dp * scale).semantics { heading() }, color = Palette.secondary,
        fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp, fontWeight = FontWeight.SemiBold)
}

@Composable
internal fun TvTrackColumn(label: String, modifier: Modifier, scale: Float, list: LazyListState = rememberPageListState(),
    above: @Composable () -> Unit = {}, content: LazyListScope.() -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp * scale)) {
        Text(label, Modifier.padding(start = 16.dp * scale).semantics { heading() }, color = Palette.text,
            fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp, fontWeight = FontWeight.SemiBold)
        above()
        LazyColumn(state = list, tvScale = scale, contentPadding = PaddingValues(vertical = 4.dp * scale),
            verticalArrangement = Arrangement.spacedBy(4.dp * scale), content = content)
    }
}

@Composable
private fun TvSubtitleChoice(id: Int?, title: String, secondary: String?, selected: Boolean, scale: Float, requester: FocusRequester?,
    pending: SubtitleSelection?, error: SubtitleSelection?, presses: TrackPanelPresses, select: (PlayerCommand.SelectTrack) -> Unit) {
    val choice = SubtitleSelection.of(id)
    val unsaved = presses.unsaved(PlaybackTrackKind.Subtitle, listOf(id))
    TvTrackRow(title, selected, scale, requester, pending = pending == choice, modifier = unsaved.reveal,
        error = if (error == choice) subtitleTrackErrorCopy else unsaved.reason, selectionState = selected, secondary = secondary) {
        select(PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, id))
    }
}

@Composable
internal fun TvTrackRow(label: String, selected: Boolean, scale: Float, requester: FocusRequester?,
    pending: Boolean = false, error: String? = null, selectionState: Boolean? = null, enabled: Boolean = true,
    secondary: String? = null, expanded: Boolean? = null, compact: Boolean = false, modifier: Modifier = Modifier, choose: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    TvAction(modifier.fillMaxWidth().heightIn(min = (if (compact) 64 else 80).dp * scale).semantics {
        selectionState?.let { this.selected = it }
        expanded?.let { stateDescription = if (it) "Expanded" else "Collapsed" }
    },
        scale, requester = requester, activate = choose, enabled = enabled, keepFocus = enabled, onFocusedChanged = { focused = it },
        background = if (selected) Palette.raised else Color.Transparent, arrangement = Arrangement.Start,
        contentPadding = PaddingValues(horizontal = 16.dp * scale)) { tint ->
        val surface = tvSurfaceInk()
        Box(Modifier.width(32.dp * scale)) {
            when {
                pending -> CircularProgressIndicator(Modifier.size(20.dp * scale), strokeWidth = 2.dp, color = surface.ink)
                selected -> Icon(Lucide.Check, null, Modifier.size(24.dp * scale), tint)
            }
        }
        Spacer(Modifier.width(16.dp * scale))
        Column(Modifier.weight(1f).padding(vertical = if (error == null) 0.dp else 10.dp * scale)) {
            Text(label, Modifier.readsInFull(focused), color = if (selected) surface.ink else surface.body,
                fontSize = ((if (compact) 22 else 24) * scale).sp, lineHeight = ((if (compact) 26 else 30) * scale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
            if (secondary != null) Text(secondary, Modifier.readsInFull(focused), color = surface.body, fontSize = (18 * scale).sp,
                lineHeight = ((if (compact) 20 else 24) * scale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (error != null) Text(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = surface.danger,
                fontSize = (18 * scale).sp, lineHeight = (24 * scale).sp)
        }
        if (expanded != null) Icon(if (expanded) Lucide.ChevronDown else Lucide.ChevronRight, null, Modifier.size(24.dp * scale), tint)
    }
}
