package org.viptv.app.features.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import org.viptv.app.components.getsFocusBack
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.connection.ProfilePreferences
import com.composables.icons.lucide.*
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import org.viptv.app.player.*
import org.viptv.app.state.AppNotice
import org.viptv.app.state.StartupProgress
import org.viptv.app.state.isLiveCard
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import coil3.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import org.viptv.app.LocalBrowserPlayerFullscreenHost
import org.viptv.app.components.LocalActivationKeys
import org.viptv.app.components.LocalPointerHover
import org.viptv.app.components.hiddenPointerIcon
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.BackControl
import org.viptv.app.components.IconButton
import org.viptv.app.components.closesOnBack
import org.viptv.app.components.Motion
import org.viptv.app.components.motionSpec
import org.viptv.app.components.frameDelay
import org.viptv.app.components.isKeyboardFocusVisible
import org.viptv.app.components.requestPlacedFocus

@Composable
fun PlayerScreen(input: PlaybackInput?, paused: Boolean, toggle: () -> Unit,
    observe: (PlayerFact) -> Unit, close: () -> Unit, title: Card? = null, preview: PlayerFact.Progress? = null, phone: Boolean = false, previewFrame: String? = null, canvasColor: Color = Color.Black,
    television: Boolean = false, tvExtras: TvPlaybackExtras = TvPlaybackExtras(), chooseSources: (() -> Unit)? = null,
    playEpisode: ((Card) -> Unit)? = null, retry: (() -> Unit)? = null, backChanged: ((() -> Unit)?) -> Unit = {}, playbackKey: Any? = input,
    trackChosen: (PlaybackTrackKind, String?) -> Unit = { _, _ -> },
    controlInsets: WindowInsets = WindowInsets.safeDrawing,
    externalFacts: Flow<PlayerFact> = emptyFlow(),
    openSettings: (() -> Unit)? = null,
    autoplayNext: Boolean = false, reduceMotion: Boolean = false, startup: StartupProgress? = null,
    fallback: PlayerFallbackNotice? = null, stopFallback: (() -> Unit)? = null, audioNotice: String? = null, dismissAudioNotice: () -> Unit = {}, nextSource: (() -> Unit)? = null,
    slateProvider: String? = null, configureSource: (() -> Unit)? = null,
    preferences: ProfilePreferences? = null, updatePreferences: (ProfilePreferences) -> Unit = {},
    fullscreen: Boolean = false, toggleFullscreen: (() -> Unit)? = null,
    pictureInPicture: Boolean = false, togglePictureInPicture: (() -> Unit)? = null,
    failure: PlaybackFailure? = null, failedSource: String? = null, tryAgain: (() -> Unit)? = null, waitNotice: String? = null,
    stillWatching: StillWatching? = null, stillWatchingEpisodes: Int = 0, show: String? = null,
    desktopShortcuts: Boolean = false, liveSurf: org.viptv.app.features.live.LiveSurf? = null,
    guide: (@Composable ((androidx.compose.ui.layout.LayoutCoordinates) -> Unit) -> Unit)? = null, openGuide: (() -> Unit)? = null,
    liveChannel: org.viptv.app.features.live.LiveSurfChannel? = null,
    liveGuides: Map<String, org.viptv.engine.wire.LiveGuide> = emptyMap(),
    liveNowMillis: Long? = null,
    controlsVisibleChanged: (Boolean) -> Unit = {},
    liveReconnecting: Boolean = false,
    replay: (() -> Unit)? = null,
    backToDetails: (() -> Unit)? = null,
    moreLikeThis: (() -> Unit)? = null,
    setPaused: ((Boolean) -> Unit)? = null,
    nextEpisodeLoading: Boolean = false, nextEpisodePlayable: Boolean = true,
    playerNotice: AppNotice? = null, dismissPlayerNotice: () -> Unit = {},
    sourcesOpen: Boolean = false, closeSources: () -> Unit = {}, sourcePicker: @Composable () -> Unit = {}, mediaCard: Card? = null,
    externalScreen: ExternalScreen? = LocalPlayerSession.current?.externalScreen,
    screenPicker: ExternalScreenPicker? = LocalPlayerSession.current?.screenPicker,
    picture: PlayerPicture? = LocalPlayerSession.current?.picture,
    surface: PlaybackSurface = DevicePlaybackSurface,
    localFailure: Boolean = false, neverPlayed: Boolean = true, failurePositionMillis: Long? = null,
    pictureInPictureEnabled: Boolean = true, mini: MiniPlayer? = null) {
    val shownAudioNotice = visibleAudioNotice(audioNotice, dismissAudioNotice)
    LaunchedEffect(playerNotice?.serial) {
        if (playerNotice == null) return@LaunchedEffect
        frameDelay(playerNoticeMillis)
        dismissPlayerNotice()
    }
    if (television) {
        val televisionChannel = liveSurf?.view?.shown ?: liveSurf?.playing ?: liveChannel
        val televisionLive = input?.live == true || liveReconnecting || televisionChannel != null ||
            title?.let { it.isLiveCard() || isLiveChannelTitle(it) } == true
        val sessionMetadata = rememberPlaybackSessionMetadata(input, title, mediaCard, show, televisionLive, televisionChannel,
            televisionChannel?.let { liveGuides[it.id]?.programs }.orEmpty(), liveNowMillis)
        CompositionLocalProvider(LocalPlaybackSessionMetadata provides sessionMetadata) {
            TvPlayerScreen(input, paused, toggle, observe, close, title, tvExtras, chooseSources, playEpisode, retry, backChanged,
                previewFrame = previewFrame, initialFacts = listOfNotNull(preview), externalFacts = externalFacts, playbackKey = playbackKey,
                trackChosen = trackChosen, preferences = preferences, updatePreferences = updatePreferences,
                canvasColor = canvasColor, openSettings = openSettings, autoplayNext = autoplayNext, reduceMotion = reduceMotion,
                fallback = fallback, stopFallback = stopFallback, audioNotice = shownAudioNotice, nextSource = nextSource,
                slateProvider = slateProvider, configureSource = configureSource,
                failure = failure, failedSource = failedSource, tryAgain = tryAgain, waitNotice = waitNotice, startup = startup,
                stillWatching = stillWatching, stillWatchingEpisodes = stillWatchingEpisodes, show = show, liveSurf = liveSurf,
                guide = guide, openGuide = openGuide, liveReconnecting = liveReconnecting,
                replay = replay, backToDetails = backToDetails, moreLikeThis = moreLikeThis, nextEpisodeLoading = nextEpisodeLoading,
                nextEpisodePlayable = nextEpisodePlayable, playerNotice = playerNotice,
                sourcesOpen = sourcesOpen, closeSources = closeSources, sourcePicker = sourcePicker, surface = surface)
        }
        return
    }
    val session = LocalPlayerSession.current
    val commands = remember(playbackKey) { MutableSharedFlow<PlayerCommand>(extraBufferCapacity = 16) }
    var playerSizePx by remember { mutableStateOf(IntSize.Zero) }
    var timelineTopPx by remember { mutableStateOf(Float.NaN) }
    var chromeTopPx by remember { mutableStateOf(Float.NaN) }
    var headerBottomPx by remember { mutableStateOf(Float.NaN) }
    var position by remember(playbackKey) { mutableStateOf(input?.let { it.positionMillis + it.timelineOffsetMillis } ?: preview?.positionMillis ?: 0) }
    var duration by remember(playbackKey) { mutableStateOf(input?.believedMillis ?: preview?.durationMillis) }
    var buffered by remember(playbackKey) { mutableStateOf(emptyList<BufferedRange>()) }
    var tracks by remember(playbackKey) { mutableStateOf(PlaybackTracks()) }
    var seekTarget by remember(playbackKey) { mutableStateOf<Long?>(null) }
    var seekPending by remember(playbackKey) { mutableStateOf<Long?>(null) }
    var seekMark by remember(playbackKey) { mutableStateOf(kotlin.time.TimeSource.Monotonic.markNow()) }
    var placedInput by remember(playbackKey) { mutableStateOf(input) }
    if (input != null && input !== placedInput) {
        placedInput = input
        if (seekTarget == null) position = input.positionMillis + input.timelineOffsetMillis
    }
    val keep = LocalPlayerKeep.current
    val kept = remember(playbackKey) { (keep ?: PlayerKeep()).of(playbackKey, stillWatching) }
    val autoSkip = kept.autoSkip
    var retainedInput by remember(playbackKey) { mutableStateOf(input) }
    SideEffect { if (input != null) retainedInput = input }
    val rendering = input ?: retainedInput
    val chrome = playerChromePolicy(input, title, duration, renderingLive = rendering?.live == true,
        liveReconnecting = liveReconnecting, liveChannel = liveChannel != null, liveSurfPlaying = liveSurf?.playing != null)
    val isLive = chrome.live
    val returnedToSettings = remember(playbackKey) { rendering?.returnToTrackSettings == true }
    val returnedToSync = remember(playbackKey) { rendering?.returnToSync }
    SideEffect { rendering?.returnToTrackSettings = false; rendering?.returnToSync = null }
    var showTracks by remember(playbackKey) { mutableStateOf(returnedToSettings && returnedToSync == null) }
    var restoreTrackSettings by remember(playbackKey) { mutableStateOf(returnedToSettings) }
    var restoreSync by remember(playbackKey) { mutableStateOf<SyncKind?>(null) }
    var restoringTracksControl by remember(playbackKey) { mutableStateOf(false) }
    val tracksFocus = remember { FocusRequester() }
    val syncFocus = remember(playbackKey) { SyncFocusMemory() }
    var locked by remember(playbackKey) { mutableStateOf(false) }
    var sync by remember(playbackKey) { mutableStateOf(returnedToSync) }
    val pointerHover = LocalPointerHover.current && !phone
    val pictureInPictureWindow by PictureInPictureWindow.active.collectAsState()
    var visible by remember(if (phone) playbackKey else Unit) { mutableStateOf(true) }
    var interaction by remember { mutableStateOf(0) }
    var seekHeld by remember { mutableStateOf(false) }
    val previousChannel = if (isLive && liveSurf != null) ({ liveSurf.step(-1); interaction++; visible = true }) else null
    val nextChannel = if (isLive && liveSurf != null) ({ liveSurf.step(1); interaction++; visible = true }) else null
    var playbackActive by remember(playbackKey) { mutableStateOf(false) }
    var menuOpen by remember(playbackKey) { mutableStateOf(false) }
    var pointerPressed by remember { mutableStateOf(false) }
    var pointerOverControls by remember { mutableStateOf(false) }
    val topControlsHover = remember { MutableInteractionSource() }
    val bottomControlsHover = remember { MutableInteractionSource() }
    val topHovered by topControlsHover.collectIsHoveredAsState()
    val bottomHovered by bottomControlsHover.collectIsHoveredAsState()
    val pointerTracker = remember { PlayerPointerTracker() }
    val pointerActivity = remember { MutableStateFlow(0L) }
    val devicePlayback = org.viptv.app.features.settings.rememberDevicePlaybackState()
    var volume by remember { mutableStateOf(devicePlayback.value.volume.coerceIn(0f, 1f)) }
    var unmutedVolume by remember { mutableStateOf(devicePlayback.value.unmutedVolume.coerceIn(0.05f, 1f)) }
    var speed by remember(playbackKey) { mutableStateOf(if (isLive) 1.0 else rendering?.chosenSpeed ?: session?.speed ?: 1.0) }
    var controlError by remember(playbackKey) { mutableStateOf<String?>(null) }
    val playerFocus = remember { FocusRequester() }
    val streamsFocus = remember { FocusRequester() }
    var streamsFocused by remember { mutableStateOf(false) }
    var restoringStreams by remember { mutableStateOf(false) }
    var playerHasFocus by remember { mutableStateOf(false) }
    var controlsFocused by remember { mutableStateOf(false) }
    var hadControlsFocus by remember { mutableStateOf(false) }
    val presses = remember(playbackKey) { TrackPanelPresses() }
    var pendingSubtitle by remember(playbackKey) { mutableStateOf<SubtitleSelection?>(null) }
    var subtitleError by remember(playbackKey) { mutableStateOf<SubtitleSelection?>(null) }
    var pendingAudio by remember(playbackKey) { mutableStateOf<Int?>(null) }
    var audioError by remember(playbackKey) { mutableStateOf<Int?>(null) }
    var slateNotice by remember(playbackKey) { mutableStateOf(false) }
    var buffering by remember(playbackKey) { mutableStateOf(input != null) }
    var failed by remember(playbackKey, input) { mutableStateOf(false) }
    var undecodable by remember(playbackKey, input) { mutableStateOf(false) }
    val stopped = failed || failure != null
    var fill by remember(title?.identity) { (keep ?: PlayerKeep()).fillOf(title?.identity) }
    val toggleFill = { fill = !fill; interaction++; visible = true }
    val upNext = session?.upNext(playbackKey) ?: kept.upNext
    val ended = upNext.ended
    val episodePicker = LocalEpisodePicker.current
    var episodesOpen by remember(playbackKey) { mutableStateOf(rendering?.returnToEpisodePicker == true || episodePicker.awaitingPresentation) }
    SideEffect { rendering?.returnToEpisodePicker = false }
    LaunchedEffect(episodePicker.awaitingPresentation, rendering) {
        if (!episodePicker.awaitingPresentation && rendering?.episodeSwitchConfirmed == true) {
            rendering.episodeSwitchConfirmed = false
            episodesOpen = false
        }
    }
    val episodeMemory = remember(playbackKey) { EpisodePickerMemory() }
    val phonePanel by remember(playbackKey, upNext) { derivedStateOf {
        if (upNext.episode != null) PhonePlaybackPanel.Next else if (episodesOpen) PhonePlaybackPanel.Episodes else null
    } }
    var restorePanel by remember(playbackKey) { mutableStateOf<PhonePlaybackPanel?>(null) }
    var progressed by remember(playbackKey) { mutableStateOf(preview != null) }
    val episodesFocus = remember { FocusRequester() }; val nextFocus = remember { FocusRequester() }
    val episodes = if (chrome.showsEpisodes) phonePlaybackEpisodes(title, tvExtras.episodes) else emptyList()
    val next = tvExtras.nextEpisode.takeIf { chrome.showsNext }
    val seriesEpisode = chrome.showsEpisodes && title?.identity?.episode != null
    val episodeTitle = phone && seriesEpisode
    val fileLength = duration
    val skips = remember(tvExtras.skips, fileLength) { tvExtras.skips.within(fileLength) }
    val activeSkip = if (chrome.showsTimeline) skips.skipRuns().firstOrNull { position in it } else null
    val playNext = { next?.let { playEpisode?.invoke(it) }; Unit }
    val openEpisodes = if (seriesEpisode) ({ episodesOpen = true; interaction++; Unit }) else null
    val nextEnabled = next != null && playEpisode != null
    val hasNextEpisode = seriesEpisode && next != null && playEpisode != null
    val previousEpisode = if (seriesEpisode && playEpisode != null) previousEpisodeBefore(title, episodes) else null
    val showEnded = !stopped && !liveReconnecting && startup == null && !isLive && ended && phonePanel == null && !hasNextEpisode && !nextEpisodeLoading
    KeepDisplayAwake(playbackKeepsScreenAwake(rendering != null, paused || input == null, ended, stopped))
    val latestEpisodes by rememberUpdatedState(episodes)
    val latestPlayEpisode by rememberUpdatedState(playEpisode)
    val latestPlaybackKey by rememberUpdatedState(playbackKey)
    val latestTitle by rememberUpdatedState(title)
    val latestClose by rememberUpdatedState(close)
    val latestBackToDetails by rememberUpdatedState(backToDetails ?: close)
    val latestReplay by rememberUpdatedState(replay)
    val latestStopped by rememberUpdatedState(stopped)
    fun dismissPanel() {
        restorePanel = phonePanel
        if (phonePanel == PhonePlaybackPanel.Next) upNext.dismiss() else {
            episodePicker.cancel()
            episodesOpen = false
        }
        visible = true; interaction++
    }
    fun dismissTracks() {
        showTracks = false
        restoreTrackSettings = false
        restoreSync = null
        restoringTracksControl = true
        visible = true
        interaction++
    }
    fun dismissTiming() {
        restoreTrackSettings = false
        restoreSync = sync
        sync = null
        showTracks = true
        interaction++
    }
    LaunchedEffect(restoringTracksControl, showTracks, sync) {
        if (restoringTracksControl && !showTracks && sync == null) {
            tracksFocus.focusWhenPlaced()
            restoringTracksControl = false
        }
    }
    val latestSourcesOpen by rememberUpdatedState(sourcesOpen)
    val latestCloseSources by rememberUpdatedState(closeSources)
    val phoneBack = {
        when { latestSourcesOpen -> latestCloseSources()
            sync != null -> dismissTiming()
            showTracks -> dismissTracks()
            phonePanel != null -> dismissPanel()
            showEnded -> latestBackToDetails()
            locked -> { locked = false; visible = true }
            else -> latestClose() }
    }
    val latestPhoneBack by rememberUpdatedState(phoneBack)
    val keyboardBack = {
        when { latestSourcesOpen -> latestCloseSources()
            sync != null -> dismissTiming()
            showTracks -> dismissTracks()
            phonePanel != null -> dismissPanel()
            showEnded -> latestBackToDetails()
            fullscreen && toggleFullscreen != null -> { toggleFullscreen(); interaction++; visible = true }
            else -> latestClose() }
    }
    val latestKeyboardBack by rememberUpdatedState(keyboardBack)
    DisposableEffect(phone, playbackKey) {
        backChanged { if (phone) latestPhoneBack() else latestKeyboardBack() }
        onDispose { backChanged(null) }
    }
    LaunchedEffect(restorePanel, phonePanel) {
        val restoring = restorePanel
        if (restoring != null && phonePanel == null) {
            if (restoring == PhonePlaybackPanel.Episodes) episodesFocus.focusWhenPlaced()
            else if (phone && next != null && playEpisode != null) nextFocus.focusWhenPlaced()
            restorePanel = null
        }
    }
    DisposableEffect(upNext) {
        val opened = { showTracks = false; locked = false }
        val withdrawn = { visible = true; interaction++; Unit }
        upNext.opened = opened
        upNext.withdrawn = withdrawn
        onDispose {
            if (upNext.opened === opened) upNext.opened = {}
            if (upNext.withdrawn === withdrawn) upNext.withdrawn = {}
        }
    }
    val upNextTerms = upNextTerms(next.takeIf { hasNextEpisode }, skips, tvExtras.skipCredits, position.takeIf { progressed }, duration,
        stopped, nextEpisodeAutoplays(autoplayNext, title, isLive) && nextEpisodePlayable, stillWatchingEpisodes)
    if (session == null) UpNextEffects(upNext, upNextTerms, paused, held = episodesOpen) { latestPlayEpisode?.invoke(it) }
    else LaunchedEffect(upNext, episodesOpen) { session.hold(upNext, episodesOpen) }
    fun playUpNext() {
        if (latestPlaybackKey == playbackKey && latestTitle?.let(::cardLookupKey) == title?.let(::cardLookupKey)) {
            val candidate = next ?: return
            upNext.countdown.cancel()
            if (nextEpisodePlayable) upNext.take()?.let { latestPlayEpisode?.invoke(it) } else latestPlayEpisode?.invoke(candidate)
        }
    }
    val latestPlayNext by rememberUpdatedState(playNext)
    val offersNext = seriesEpisode && nextEnabled
    val upNextOpen = offersNext && upNext.due(upNextTerms)
    val nextOffer = remember { { latestPlayNext() } }
    DisposableEffect(offersNext, upNextOpen) {
        if (offersNext) PictureInPictureWindow.offerNext(nextOffer, upNextOpen)
        onDispose { PictureInPictureWindow.withdrawNext(nextOffer) }
    }
    LaunchedEffect(showEnded) {
        if (showEnded) { showTracks = false; locked = false; sync = null; mini?.ended() }
    }
    LaunchedEffect(stopped) {
        if (stopped) {
            showTracks = false; locked = false; sync = null; restoreSync = null; restoreTrackSettings = false
            menuOpen = false; episodesOpen = false; restorePanel = null
            upNext.stop()
        }
    }
    LaunchedEffect(paused) { if (paused) visible = true }
    var sourcesWereOpen by remember { mutableStateOf(false) }
    LaunchedEffect(sourcesOpen) {
        if (sourcesOpen) {
            sourcesWereOpen = true
            visible = true
            interaction++
        } else if (sourcesWereOpen) {
            sourcesWereOpen = false
            visible = true
            interaction++
            restoringStreams = true
            repeat(FocusRestoreFrames) {
                withFrameNanos { }
                if (!latestSourcesOpen && streamsFocus.requestPlacedFocus()) {
                    restoringStreams = false
                    return@LaunchedEffect
                }
            }
            restoringStreams = false
        }
    }
    fun revealControls() { interaction++; visible = true }
    fun send(command: PlayerCommand) { commands.tryEmit(command); interaction++; visible = true; controlError = null }
    fun setSpeed(value: Double) {
        if (isLive) return
        speed = value
        rendering?.viewerChoseSpeed(value)
        send(PlayerCommand.Speed(value))
    }
    fun setPlayerVolume(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        volume = clamped
        if (clamped > 0f) unmutedVolume = clamped
        devicePlayback.setVolume(clamped, unmutedVolume)
        send(PlayerCommand.Volume(clamped))
    }
    var miniVolume by remember { mutableStateOf(false) }
    var miniVolumeTurn by remember { mutableStateOf(0) }
    LaunchedEffect(miniVolumeTurn) { if (miniVolume) { frameDelay(miniVolumeShowMillis); miniVolume = false } }
    fun adjustVolume(delta: Float) {
        val next = adjustDesktopVolume(volume, delta)
        if (next != volume) setPlayerVolume(next) else revealControls()
        if (mini != null) { miniVolume = true; miniVolumeTurn++ }
    }
    fun toggleMute() { setPlayerVolume(toggleMuteVolume(volume, unmutedVolume)) }
    fun chooseSubtitle(id: Int?) {
        if (pendingSubtitle != null || pendingAudio != null) return
        rendering?.viewerChoseTrack(PlaybackTrackKind.Subtitle, id)
        val selection = SubtitleSelection.of(id)
        pendingSubtitle = selection.takeUnless { it.resolved(tracks) }
        subtitleError = null; controlError = null
        send(PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, id))
    }
    val subtitle = tracks.subtitles.firstOrNull { it.selected }?.id
    SideEffect { if (subtitle != null) kept.subtitle = subtitle }
    fun toggleSubtitles() {
        chooseSubtitle(if (subtitle != null) null else kept.subtitle?.takeIf { id -> tracks.subtitles.any { it.id == id } } ?: tracks.subtitles.firstOrNull()?.id)
    }
    fun retrySubtitle() { subtitleError?.let { chooseSubtitle(it.idOrNull) } }
    fun chooseAudio(id: Int) {
        if (pendingAudio != null || pendingSubtitle != null || tracks.audio.any { it.id == id && it.selected }) return
        rendering?.viewerChoseTrack(PlaybackTrackKind.Audio, id)
        pendingAudio = id; audioError = null; controlError = null; send(PlayerCommand.SelectTrack(PlaybackTrackKind.Audio, id))
    }
    fun retryAudio() { audioError?.let(::chooseAudio) }
    fun seekTo(value: Long, reveal: Boolean, automatic: Boolean = false, chosen: Boolean = !automatic) { if (chrome.showsSeek) {
        val target = seekLanding(value, position, rendering.seekLimit(duration))
        seekTarget = target; seekPending = target; position = target; seekMark = kotlin.time.TimeSource.Monotonic.markNow()
        rendering?.place?.sought(target, chosen)
        if (!automatic) { autoSkip.seeked(target); upNext.seeked(target) }
        if (reveal) send(PlayerCommand.Seek(target)) else { commands.tryEmit(PlayerCommand.Seek(target, automatic)); interaction++; if (!automatic) controlError = null }
    } }
    fun seek(value: Long) { seekTo(value, reveal = true) }
    fun replayPlayback() {
        upNext.status(false)
        visible = false
        seekTo(0L, reveal = false)
        val callback = latestReplay
        if (callback != null) callback() else if (paused) toggle()
    }
    fun skipSegment(run: SkipRun) { if (seekTarget == null) seekTo(run.endMillis, reveal = false, chosen = false) }
    val nothingFollows = !hasNextEpisode && !nextEpisodeLoading
    LaunchedEffect(rendering, position, skips, tvExtras.skipIntros, tvExtras.skipCredits, nothingFollows, paused) {
        val due = autoSkip.due(rendering, position, skips) { it.skipsItself(tvExtras.skipIntros, tvExtras.skipCredits, fileLength, nothingFollows) }
        if (due != null && !paused && seekTarget == null) { seekTo(due.endMillis, reveal = false, automatic = true); autoSkip.skipped(due) }
    }
    LaunchedEffect(autoSkip.notice) { if (autoSkip.notice != null) { frameDelay(skippedNoticeMillis); autoSkip.notice = null } }
    fun undoSkip(run: SkipRun) { autoSkip.undo(run); seekTo(run.startMillis, reveal = false) }
    val latestPaused by rememberUpdatedState(paused)
    fun applyFact(fact: PlayerFact) {
        seekPending?.let { target -> if (fact.settlesSeek(target) || seekMark.elapsedNow().inWholeSeconds >= SeekAbandonSeconds) seekPending = null }
        when (fact) {
            is PlayerFact.Properties -> {
                volume = fact.volume
                if (fact.volume > 0f) unmutedVolume = fact.volume
            }
            is PlayerFact.Tracks -> {
                tracks = fact.options
                pendingSubtitle?.takeIf { it.resolved(fact.options) }?.let { pendingSubtitle = null }
                pendingAudio?.takeIf { id -> fact.options.audio.firstOrNull { it.selected }?.id == id }?.let { pendingAudio = null }
            }
            is PlayerFact.Buffered -> buffered = fact.ranges
            is PlayerFact.Progress -> {
                progressed = true
                duration = fact.durationOr(duration, rendering)
                if (seekTarget == null || kotlin.math.abs(fact.positionMillis - seekTarget!!) <= 1500 || seekMark.elapsedNow().inWholeSeconds >= SeekAbandonSeconds) {
                    position = fact.positionMillis; seekTarget = null
                }
            }
            is PlayerFact.Startup, is PlayerFact.Working, is PlayerFact.PauseChanged, PlayerFact.Stuck -> Unit
            is PlayerFact.Status -> {
                buffering = !stopped && fact.name in PlaybackWaitingStatuses
                upNext.status(fact.endsTitle(rendering))
                if (fact.name == "Playing") playbackActive = true
            }
            is PlayerFact.Presentation -> Unit
            is PlayerFact.ControlFailed -> when {
                fact.control == PlaybackControl.Track && pendingSubtitle != null -> { subtitleError = pendingSubtitle; pendingSubtitle = null }
                fact.control == PlaybackControl.Track && pendingAudio != null -> { audioError = pendingAudio; pendingAudio = null }
                else -> { if (fact.control == PlaybackControl.Seek) seekTarget = null; controlError = fact.control.errorCopy }
            }
            PlayerFact.ProbableErrorSlate -> slateNotice = true
            PlayerFact.Failed, PlayerFact.Undecodable, is PlayerFact.CutShort -> if (!fact.stopsRenderer(rendering)) buffering = !latestPaused else {
                buffering = false; failed = true; if (fact == PlayerFact.Undecodable) undecodable = true
            }
        }
    }
    LaunchedEffect(externalFacts, playbackKey) { externalFacts.collect(::applyFact) }
    LaunchedEffect(controlError) { if (controlError != null) { frameDelay(playbackControlErrorVisibleMillis); controlError = null } }
    LaunchedEffect(slateNotice) { if (slateNotice) { frameDelay(slateNoticeVisibleMillis); slateNotice = false } }
    val activationKeys = LocalActivationKeys.current
    val keyboardFocusVisible = isKeyboardFocusVisible()
    val playerKeys = LocalDesktopPlayerKeyHost.current
    val browserFullscreenHost = LocalBrowserPlayerFullscreenHost.current
    val waiting = buffering || seekPending != null || input == null && rendering != null
    val reconnecting = liveReconnecting && !stopped
    RestoreTrackChoices(rendering, tracks, ready = progressed && (tracks.audio.isNotEmpty() || tracks.subtitles.isNotEmpty() || playbackActive)) {
        commands.emit(it)
    }
    val controlsShown = (visible || seekHeld) && !locked && phonePanel == null && !showEnded && sync == null && startup == null && !(phone && showTracks || stopped)
    val modalOverlayOpen = sourcesOpen || menuOpen || showTracks || phonePanel != null || showEnded || sync != null || stopped || startup != null
    val displayedLiveChannel = liveSurf?.view?.shown ?: liveChannel
    val reconnectLabel = liveReconnectingLabel(displayedLiveChannel?.name ?: title?.title)
    val displayedLivePrograms = displayedLiveChannel?.let { liveGuides[it.id]?.programs }.orEmpty()
    var liveClockMillis by remember(liveNowMillis) { mutableStateOf(liveNowMillis ?: org.viptv.app.features.live.liveClock().nowMillis) }
    LaunchedEffect(isLive, controlsShown, liveNowMillis) {
        if (liveNowMillis != null) { liveClockMillis = liveNowMillis; return@LaunchedEffect }
        if (!isLive || !controlsShown && mini == null) return@LaunchedEffect
        while (true) { liveClockMillis = org.viptv.app.features.live.liveClock().nowMillis; frameDelay(15_000) }
    }
    LaunchedEffect(controlsShown) {
        controlsVisibleChanged(controlsShown)
        if (controlsShown && liveSurf?.view?.banner == true && liveSurf.view.shown?.id == liveSurf.playing?.id) {
            liveSurf.hideBanner()
        }
    }
    val sessionMetadata = rememberPlaybackSessionMetadata(input, title, mediaCard, show, isLive, displayedLiveChannel,
        displayedLivePrograms, liveClockMillis)
    val sessionNext = if (isLive) nextChannel != null else hasNextEpisode
    val sessionPrevious = if (isLive) previousChannel != null else previousEpisode != null
    val mediaState = mediaSessionState(MediaSessionSnapshot(
        metadata = sessionMetadata,
        live = isLive,
        ended = ended,
        stopped = stopped,
        paused = paused,
        positionMillis = position,
        durationMillis = duration,
        playbackRate = speed,
        seekable = chrome.showsSeek,
        next = sessionNext,
        previous = sessionPrevious,
    ))
    val pause = setPaused ?: { wanted -> if (wanted != paused) toggle() }
    PlayerMediaSession(
        state = mediaState,
        onPlay = { if (!stopped) pause(false) },
        onPause = { pause(true) },
        onSeek = { millis -> seekTo(millis, reveal = false) },
        onNext = { if (isLive) nextChannel?.invoke() else playNext() },
        onPrevious = { if (isLive) previousChannel?.invoke() else previousEpisode?.let { playEpisode?.invoke(it) } },
    )
    DisposableEffect(Unit) { onDispose { controlsVisibleChanged(false) } }
    val latestModalOverlayOpen by rememberUpdatedState(modalOverlayOpen)
    LaunchedEffect(desktopShortcuts, controlsFocused, keyboardFocusVisible, modalOverlayOpen) {
        if (desktopShortcuts && controlsFocused && !keyboardFocusVisible && !modalOverlayOpen && !streamsFocused && !restoringStreams) {
            playerFocus.requestPlacedFocus()
        }
    }
    LaunchedEffect(desktopShortcuts, playbackKey) {
        if (desktopShortcuts && !latestModalOverlayOpen && !restoringStreams) {
            withFrameNanos { }
            if (!latestModalOverlayOpen && !restoringStreams) playerFocus.requestPlacedFocus()
        }
    }
    var wasModalOpen by remember { mutableStateOf(false) }
    var modalWasSourcePicker by remember { mutableStateOf(false) }
    LaunchedEffect(desktopShortcuts, modalOverlayOpen) {
        if (!desktopShortcuts) {
            wasModalOpen = false
            modalWasSourcePicker = false
            return@LaunchedEffect
        }
        if (modalOverlayOpen) {
            wasModalOpen = true
            modalWasSourcePicker = latestSourcesOpen
        } else if (wasModalOpen) {
            wasModalOpen = false
            val skipPlayerFocus = modalWasSourcePicker
            modalWasSourcePicker = false
            if (!skipPlayerFocus) {
                withFrameNanos { }
                if (!latestModalOverlayOpen && !restoringStreams) playerFocus.requestPlacedFocus()
            }
        }
    }
    LaunchedEffect(desktopShortcuts, controlsShown) {
        if (desktopShortcuts && !controlsShown && hadControlsFocus && !latestModalOverlayOpen && !restoringStreams) {
            hadControlsFocus = false
            withFrameNanos { }
            if (!latestModalOverlayOpen && !restoringStreams) playerFocus.requestPlacedFocus()
        }
    }
    var seenFullscreen by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(desktopShortcuts, fullscreen) {
        val previous = seenFullscreen
        seenFullscreen = fullscreen
        if (desktopShortcuts && previous != null && previous != fullscreen && !latestModalOverlayOpen && !restoringStreams && (playerHasFocus || fullscreen)) {
            withFrameNanos { }
            if (!latestModalOverlayOpen && !restoringStreams) playerFocus.requestPlacedFocus()
        }
    }
    val miniControls = remember { MiniControls() }
    val handleDesktopShortcut: (KeyEvent) -> Boolean = { event ->
        val surfHandled = if (mini != null && returnsToPlayer(event)) { mini.openPlayer(); true } else if (event.type == KeyEventType.KeyDown && liveSurf != null && !modalOverlayOpen && !locked) {
            when (event.key) {
                Key.ChannelUp, Key.PageUp -> { liveSurf.step(1); true }
                Key.ChannelDown, Key.PageDown -> { liveSurf.step(-1); true }
                Key.LastChannel -> { liveSurf.last(); true }
                else -> null
            }
        } else null
        surfHandled ?: when (val action = desktopPlayerShortcut(event, controlsFocused || miniControls.focused)) {
            null -> false
            DesktopPlayerAction.BackOrExitFullscreen -> {
                if (menuOpen || sourcesOpen) false
                else {
                    when {
                        sync != null -> dismissTiming()
                        showTracks -> dismissTracks()
                        phonePanel != null -> dismissPanel()
                        showEnded -> latestBackToDetails()
                        fullscreen && toggleFullscreen != null -> { toggleFullscreen(); revealControls() }
                        else -> close()
                    }
                    true
                }
            }
            DesktopPlayerAction.ToggleFullscreen -> {
                if (toggleFullscreen != null && !menuOpen && !showTracks && phonePanel == null && sync == null && !locked && !stopped) {
                    toggleFullscreen()
                    revealControls()
                    true
                } else false
            }
            DesktopPlayerAction.TogglePlayPause -> {
                if (!modalOverlayOpen && !locked) {
                    revealControls()
                    toggle()
                    true
                } else false
            }
            is DesktopPlayerAction.SeekBy -> {
                if (!modalOverlayOpen && !locked) {
                    if (chrome.showsSeek) seek(position + action.deltaMillis) else revealControls()
                    true
                } else false
            }
            is DesktopPlayerAction.VolumeBy -> {
                if (!modalOverlayOpen && !locked) {
                    adjustVolume(action.delta)
                    true
                } else false
            }
            DesktopPlayerAction.ToggleMute -> {
                if (!modalOverlayOpen && !locked) {
                    toggleMute()
                    true
                } else false
            }
        }
    }
    val latestFallbackShortcut by rememberUpdatedState<(KeyEvent) -> Boolean>({ event ->
        val handled = handleDesktopShortcut(event)
        if (handled && !latestModalOverlayOpen && !restoringStreams) playerFocus.requestPlacedFocus()
        handled
    })
    val latestMenuActions by rememberUpdatedState(DesktopPlayerMenuActions(
        togglePlayPause = { if (!modalOverlayOpen && !locked) { revealControls(); toggle() } },
        skipBackward = { if (!modalOverlayOpen && !locked) { if (chrome.showsSeek) seek(position - DesktopJumpSeekMillis) else revealControls() } },
        skipForward = { if (!modalOverlayOpen && !locked) { if (chrome.showsSeek) seek(position + DesktopJumpSeekMillis) else revealControls() } },
    ))
    DisposableEffect(playerKeys, desktopShortcuts) {
        if (!desktopShortcuts || playerKeys == null) return@DisposableEffect onDispose { }
        playerKeys.handler = { event -> latestFallbackShortcut(event) }
        playerKeys.requestFocus = { if (!latestModalOverlayOpen) playerFocus.requestPlacedFocus() }
        playerKeys.togglePlayPause = { latestMenuActions.togglePlayPause() }
        playerKeys.skipBackward = { latestMenuActions.skipBackward() }
        playerKeys.skipForward = { latestMenuActions.skipForward() }
        onDispose {
            playerKeys.handler = null
            playerKeys.requestFocus = null
            playerKeys.togglePlayPause = null
            playerKeys.skipBackward = null
            playerKeys.skipForward = null
        }
    }
    val latestBrowserFullscreenShortcut by rememberUpdatedState<() -> Boolean>({
        if (!phone && toggleFullscreen != null && !modalOverlayOpen && !locked) {
            toggleFullscreen()
            revealControls()
            true
        } else false
    })
    DisposableEffect(browserFullscreenHost, desktopShortcuts, phone) {
        if (browserFullscreenHost == null || desktopShortcuts || phone) return@DisposableEffect onDispose { }
        browserFullscreenHost.toggleFromShortcut = { latestBrowserFullscreenShortcut() }
        onDispose { browserFullscreenHost.toggleFromShortcut = null }
    }
    val systemWindow = picture?.takeIf { it.offered }
    val offersScreens = screenPicker != null && (screenPicker.offered || externalScreen != null)
    DisposableEffect(screenPicker, controlsShown) {
        screenPicker?.controls(controlsShown)
        onDispose { screenPicker?.controls(false) }
    }
    val controlsHovered = controlsShown && (topHovered || bottomHovered || pointerOverControls)
    val hasPlayback = input != null || playbackActive
    val shouldAutoHide = visible && !seekHeld && !sourcesOpen && !paused && !buffering && !ended && phonePanel == null && !showTracks &&
        !stopped && startup == null && hasPlayback && screenPicker?.choosing != true &&
        (!pointerHover || !controlsHovered && !menuOpen && !pointerPressed)
    LaunchedEffect(shouldAutoHide, pointerHover, interaction) {
        if (!shouldAutoHide) return@LaunchedEffect
        val timeout = if (pointerHover) pointerControlsAutoHideMillis else controlsAutoHideMillis
        pointerActivity.collectLatest {
            frameDelay(timeout)
            visible = false
        }
    }
    val hideCursor = pointerHover && !sourcesOpen && !visible && !paused && !locked && !stopped && !reconnecting &&
        phonePanel == null && !showTracks && sync == null && startup == null
    val surfaceCursor = when {
        hideCursor -> hiddenPointerIcon() ?: PointerIcon.Default
        pointerHover -> PointerIcon.Default
        else -> null
    }
    val panelBottomInset = if (timelineTopPx.isFinite() && playerSizePx.height > 0)
        with(LocalDensity.current) { (playerSizePx.height - timelineTopPx + 12.dp.toPx()).toDp() } else 76.dp
    val chromeHeight = if (chromeTopPx.isFinite() && playerSizePx.height > 0)
        with(LocalDensity.current) { (playerSizePx.height - chromeTopPx).toDp() } else 0.dp
    val elsewhere = pictureElsewhere(externalScreen, picture?.place == PicturePlace.Window, tracks.hasProviderSubtitle)
    val elsewhereInHeader = elsewhere != null && with(LocalDensity.current) {
        pictureElsewhereLabelTop(playerSizePx.height, chromeHeight) < headerBottomPx }
    val shownBox = rememberShownSubtitleBox(preferences)
    CompositionLocalProvider(LocalSubtitleClearance provides (LocalSubtitleClearance.current ?: remember { SubtitleClearance() }),
        LocalCaptionLook provides preferences?.let(::captionLook).let { look ->
            if (mini == null) look else (look ?: captionLook(ProfilePreferences())).readableAt(with(LocalDensity.current) { playerSizePx.height.toDp() }) }) {
    Box(Modifier.fillMaxSize().drawBehind { drawRect(canvasColor, blendMode = BlendMode.Src) }.onGloballyPositioned { playerSizePx = it.size }) {
        if (input == null && previewFrame != null) AsyncImage(previewFrame, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        if (rendering != null && !stopped) {
            rendering.initialVolume = volume
            CompositionLocalProvider(LocalPlaybackSessionMetadata provides sessionMetadata) {
                surface(rendering, paused || input == null, fill && mini == null, Modifier.fillMaxSize(), { fact ->
                    if (input === rendering) { applyFact(fact); observe(fact) }
                }, commands)
            }
        }
        if (input != null && previewFrame != null && episodePicker.awaitingPresentation)
            AsyncImage(previewFrame, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        if (elsewhere != null && !stopped) {
            PictureElsewhereBackdrop()
            if (startup == null && !reconnecting && !showEnded && phonePanel == null && !(elsewhereInHeader && controlsShown))
                PictureElsewhereLabel(elsewhere, if (elsewhereInHeader) 0.dp else chromeHeight)
        }
        if (mini != null) {
            val channel = displayedLiveChannel.takeIf { isLive }
            val upNextStage = upNext.episode?.takeIf { !stopped }?.let { if (upNext.asking) MiniStage.StillWatching(it, show) else MiniStage.UpNext(it, upNext.countdown) }
            PlayerOverlayHost(Modifier.fillMaxSize().focusRequester(playerFocus).onFocusChanged { playerHasFocus = it.hasFocus }.getsFocusBack().focusable()
                .onPreviewKeyEvent { event ->
                    val pressed = event.type == KeyEventType.KeyDown
                    if (pressed && event.key.cancelsCountdown) upNext.countdown.cancel()
                    when {
                        handleDesktopShortcut(event) -> { miniControls.byKey(); true }
                        pressed && event.key == Key.Tab && !miniControls.focused -> { miniControls.enter(); true }
                        else -> false
                    }
                }) {
                MiniPlayerOverlay(mini, miniControls, MiniPlayback(
                    title = channel?.let(::miniChannelTitle) ?: title?.title ?: "Playback",
                    line = if (isLive) miniProgrammeLine(displayedLivePrograms, liveClockMillis) else miniLine(mediaCard ?: title, position, duration),
                    live = isLive, paused = paused, positionMillis = position, durationMillis = duration, buffered = buffered, skips = skips, volume = volume,
                    subtitles = if (tracks.subtitles.isEmpty()) null else pendingSubtitle?.let { it != SubtitleSelection.Off } ?: (subtitle != null),
                    favourite = tvExtras.liveFavourite,
                    stage = when {
                        stopped && fallback == null -> MiniStage.Failed(failureHeadline(isLive, if (undecodable) PlaybackFailure.Undecodable else failure, localFailure && neverPlayed))
                        stopped || startup != null -> MiniStage.Waiting(covered = true)
                        upNextStage != null -> upNextStage
                        reconnecting -> MiniStage.Waiting(covered = false, label = reconnectLabel)
                        waiting -> MiniStage.Waiting(covered = false)
                        else -> MiniStage.Picture
                    },
                    skip = activeSkip?.left(position), skipped = autoSkip.notice,
                    notice = if (miniVolume) volumeNotice(volume) else controlError ?: playerNotice?.text ?: shownAudioNotice ?: waitNotice?.takeIf { !paused },
                ), MiniActions(
                    toggle = { interaction++; toggle() }, seek = { seek(it) }, seekBy = { seek(position + it) }, volume = { setPlayerVolume(it) },
                    volumeBy = { adjustVolume(it * DesktopVolumeStep) }, mute = { toggleMute() }, subtitles = { toggleSubtitles() },
                    previousChannel = previousChannel, nextChannel = nextChannel, skip = { skipSegment(it) }, undo = { undoSkip(it) },
                    playNext = { playUpNext() }, credits = { dismissPanel() },
                ))
            }
        } else if (!pictureInPictureWindow) {
            PlayerOverlayHost(Modifier.fillMaxSize()
                .onGloballyPositioned { pointerTracker.rootOrigin = it.positionInRoot() }
                .then(if (desktopShortcuts) Modifier.focusRequester(playerFocus).onFocusChanged { playerHasFocus = it.hasFocus }.getsFocusBack().focusable() else Modifier)
                .then(if (pointerHover) Modifier.pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            pointerPressed = event.changes.any { it.pressed }
                            val change = event.changes.firstOrNull() ?: continue
                            if (change.type != PointerType.Mouse) continue
                            when (event.type) {
                                PointerEventType.Enter -> {
                                    val entered = !pointerTracker.inside
                                    pointerTracker.inside = true
                                    pointerTracker.lastLocal = change.position
                                    pointerOverControls = pointerTracker.overControls()
                                    if (entered && !locked && !latestStopped && sync == null) {
                                        if (!visible) visible = true
                                        pointerActivity.value++
                                    }
                                }
                                PointerEventType.Move -> {
                                    // Comparing position suppresses synthetic moves emitted when the overlay unmounts.
                                    val moved = !pointerTracker.inside || pointerTracker.lastLocal != change.position
                                    pointerTracker.inside = true
                                    pointerTracker.lastLocal = change.position
                                    pointerOverControls = pointerTracker.overControls()
                                    if (moved && !locked && !latestStopped && sync == null) {
                                        if (!visible) visible = true
                                        pointerActivity.value++
                                    }
                                }
                                PointerEventType.Exit -> {
                                    pointerTracker.inside = false
                                    pointerTracker.lastLocal = null
                                    pointerOverControls = false
                                }
                                PointerEventType.Press, PointerEventType.Release -> {
                                    pointerTracker.inside = true
                                    pointerTracker.lastLocal = change.position
                                    pointerOverControls = pointerTracker.overControls()
                                }
                            }
                        }
                    }
                } else Modifier)
                .closesOnBack(sourcesOpen, close = closeSources)
                .onPreviewKeyEvent { event ->
                if (sourcesOpen || sync != null) false
                else if (desktopShortcuts) {
                    if (handleDesktopShortcut(event)) true
                    else if (event.type != KeyEventType.KeyDown) false
                    else if (sync == null && !visible && !locked && !menuOpen && !showTracks && phonePanel == null && !showEnded && !stopped &&
                        !event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed && event.key != Key.Tab) {
                        revealControls(); true
                    } else false
                } else if (event.type != KeyEventType.KeyDown) false else when (event.key) {
                    Key.ChannelUp, Key.PageUp -> if (liveSurf != null && !modalOverlayOpen && !locked) { liveSurf.step(1); interaction++; true } else false
                    Key.ChannelDown, Key.PageDown -> if (liveSurf != null && !modalOverlayOpen && !locked) { liveSurf.step(-1); interaction++; true } else false
                    Key.LastChannel -> if (liveSurf != null && !modalOverlayOpen && !locked) { liveSurf.last(); interaction++; true } else false
                    Key.Escape -> if (menuOpen) false else {
                        if (phone) latestPhoneBack()
                        else if (showTracks) dismissTracks()
                        else if (phonePanel != null) dismissPanel()
                        else if (showEnded) latestBackToDetails()
                        else if (fullscreen && toggleFullscreen != null) { toggleFullscreen(); revealControls() }
                        else close()
                        true
                    }
                    Key.F -> if (!phone && toggleFullscreen != null && !modalOverlayOpen && !locked &&
                        !event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed && !event.isShiftPressed) {
                        browserFullscreenHost?.markComposeHandled()
                        toggleFullscreen()
                        revealControls()
                        true
                    } else false
                    Key.Spacebar -> if (activationKeys && !controlsFocused && !showEnded) { if (!stopped) { visible = true; interaction++; toggle() }; true } else false
                    Key.MediaPlayPause -> if (activationKeys && !showEnded) { if (!stopped) { visible = true; interaction++; toggle() }; true } else false
                    Key.MediaFastForward -> if (activationKeys && !showEnded) { seek(position + MediaSkipMillis); true } else false
                    Key.MediaRewind -> if (activationKeys && !showEnded) { seek(position - MediaSkipMillis); true } else false
                    else -> if (sync == null && !visible && !locked && !showEnded) { visible = true; interaction++; true } else false
                }
            }) {
                val surfaceClickLabel = sync?.let { "Close ${syncTitle(it)}" } ?: when {
                    desktopShortcuts -> if (paused) "Play" else "Pause"
                    visible -> "Hide controls"
                    else -> "Show controls"
                }
                Box(Modifier.fillMaxSize()
                    .then(if (surfaceCursor != null) Modifier.pointerHoverIcon(surfaceCursor, overrideDescendants = true) else Modifier)
                    .pointerClickable(interactionSource = remember { MutableInteractionSource() }, indication = null,
                        enabled = !locked && !stopped && !showEnded && startup == null,
                        onClickLabel = surfaceClickLabel,
                        onDoubleClick = if (desktopShortcuts && toggleFullscreen != null) ({
                            toggleFullscreen?.invoke()
                            visible = true
                            interaction++
                        }) else null) {
                        if (desktopShortcuts && !playerHasFocus) playerFocus.requestPlacedFocus()
                        when {
                            sync != null -> dismissTiming()
                            // Desktop viewers expect a click on the picture to play/pause; double-click is fullscreen.
                            desktopShortcuts -> {
                                if (!visible) visible = true
                                interaction++
                                toggle()
                            }
                            else -> {
                                visible = !visible
                                interaction++
                            }
                        }
                    })
                if (locked) FilledIconButton(onClick = { locked = false; visible = true; interaction++ },
                    modifier = Modifier.align(Alignment.CenterStart).windowInsetsPadding(controlInsets.only(WindowInsetsSides.Horizontal)).padding(start = 32.dp).size(56.dp)) {
                    Icon(Lucide.LockKeyholeOpen, "Unlock controls", Modifier.size(24.dp))
                }
                AnimatedVisibility(controlsShown,
                    modifier = Modifier.fillMaxSize(), enter = fadeIn(motionSpec(tween(Motion.arrive, easing = Motion.standard))),
                    exit = fadeOut(motionSpec(tween(Motion.leave, easing = Motion.exit)))) {
                DisposableEffect(Unit) {
                    onDispose {
                        pointerTracker.topBounds = null
                        pointerTracker.bottomBounds = null
                        pointerOverControls = false
                    }
                }
                Box(Modifier.fillMaxSize().onFocusChanged {
                    controlsFocused = it.hasFocus
                    if (controlsShown) hadControlsFocus = it.hasFocus
                }) {
                    val bottomScrimStart = if (isLive && displayedLiveChannel != null) 0.52f else 0.75f
                    val bottomScrimAlpha = if (isLive && displayedLiveChannel != null) 0.90f else 0.8f
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.5f),
                        0.25f to Color.Transparent, bottomScrimStart to Color.Transparent, 1f to Color.Black.copy(alpha = bottomScrimAlpha))))
                    Row(Modifier.align(Alignment.TopStart).then(if (offersScreens) Modifier.fillMaxWidth() else Modifier)
                        .windowInsetsPadding(controlInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .hoverable(topControlsHover)
                        .onGloballyPositioned {
                            pointerTracker.topBounds = it.boundsInRoot()
                            pointerOverControls = pointerTracker.overControls()
                        }
                        .heightIn(min = PlayerHeaderHeight)
                        .padding(PlayerHeaderPadding)
                        .onGloballyPositioned { headerBottomPx = it.positionInRoot().y + it.size.height }, verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(PlayerHeaderSpacing)) {
                        BackControl(close, desktop = !phone)
                        val namesTitle = !isLive || displayedLiveChannel == null
                        val titleWidth = if (offersScreens) Modifier.weight(1f) else Modifier
                        if (namesTitle || elsewhereInHeader) Column(titleWidth) {
                            if (namesTitle) PlayerHeaderName(title?.title ?: "Playback")
                            if (elsewhere != null && elsewhereInHeader) PictureElsewhereHeaderLine(elsewhere)
                            else if (namesTitle) title?.subtitle?.let { PlayerHeaderSubtitle(it) }
                        } else if (offersScreens) Spacer(titleWidth)
                        if (offersScreens) {
                            val opacity = transition.animateFloat({ motionSpec(if (targetState == EnterExitState.Visible) tween(Motion.arrive, easing = Motion.standard)
                                else tween(Motion.leave, easing = Motion.exit)) }, "screen picker") { if (it == EnterExitState.Visible) 1f else 0f }
                            // The glyph, not the 44 dp target around it, ends on the gutter.
                            Box(Modifier.offset(x = 12.dp).size(44.dp)) {
                                if (!sourcesOpen) screenPicker.button(screenPicker, { opacity.value }, Modifier.fillMaxSize())
                            }
                        }
                    }
                    if (phone) org.viptv.app.cast.CastButton(org.viptv.app.cast.CastButtonStyle.Player, Modifier.align(Alignment.TopEnd)
                        .windowInsetsPadding(controlInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(18.dp))
                    if (phone && !reconnecting) CentredClearOfChrome(chromeHeight, controlInsets, Modifier.fillMaxSize()) {
                        PhoneTransport(paused, { interaction++; toggle() }, { seek(position + it) }, seekEnabled = chrome.showsSeek,
                            buffering = waiting && startup == null, previousChannel = previousChannel, nextChannel = nextChannel)
                    }
                    BoxWithConstraints(Modifier.align(Alignment.BottomCenter).fillMaxWidth().testTag(PlayerChromeTag)
                        .hoverable(bottomControlsHover)
                        .onGloballyPositioned {
                            chromeTopPx = it.positionInRoot().y
                            pointerTracker.bottomBounds = it.boundsInRoot()
                            pointerOverControls = pointerTracker.overControls()
                        }.subtitleObstacle()
                        .windowInsetsPadding(controlInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))) {
                        val gutter = if (!phone && maxWidth < CompactButtonsBelow) 12.dp else 24.dp
                        Column(Modifier.fillMaxWidth().padding(horizontal = gutter, vertical = 12.dp)) {
                            Box(Modifier.onGloballyPositioned { timelineTopPx = it.positionInRoot().y }) {
                                if (!chrome.showsTimeline) {
                                    LivePlayerBanner(
                                        channel = displayedLiveChannel,
                                        last = liveSurf?.view?.last,
                                        programs = displayedLivePrograms,
                                        nowMillis = liveClockMillis,
                                        phone = phone,
                                        unplayable = displayedLiveChannel != null && displayedLiveChannel.id == liveSurf?.view?.unplayable,
                                        onLast = liveSurf?.let { surf -> { surf.last(); interaction++; visible = true } },
                                    )
                                } else PlaybackTimeline(position, duration, { seek(it) }, remaining = phone, skips = skips, buffered = buffered,
                                    held = { seekHeld = it; revealControls() })
                            }
                            if (phone) {
                                PhonePlaybackToolbar(speed, { setSpeed(it) }, { locked = true }, { showTracks = true },
                                    episodes = openEpisodes,
                                    episodesEnabled = playEpisode != null || episodePicker.choose != null,
                                    next = if (episodeTitle && next != null) playNext else null,
                                    nextEnabled = nextEnabled, episodesFocus = episodesFocus, nextFocus = nextFocus,
                                    fill = fill, toggleFill = toggleFill,
                                    live = isLive, streams = if (isLive) chooseSources else null,
                                    streamsFocus = streamsFocus, streamsFocusedChanged = { streamsFocused = it }, tracksFocus = tracksFocus)
                            }
                            else PlaybackButtons(paused, { interaction++; toggle() }, { seek(position + it) }, volume,
                                { setPlayerVolume(it) }, speed, { setSpeed(it) }, { showTracks = true }, seekEnabled = chrome.showsSeek,
                                streams = chooseSources, streamLabel = tvExtras.sourceLabel,
                                streamsFocus = streamsFocus, streamsFocusedChanged = { streamsFocused = it },
                                next = if (seriesEpisode && next != null) playNext else null, nextEnabled = nextEnabled,
                                episodes = openEpisodes, episodesEnabled = playEpisode != null || episodePicker.choose != null,
                                fill = fill, toggleFill = toggleFill,
                                fullscreen = fullscreen, toggleFullscreen = toggleFullscreen,
                                pictureInPicture = systemWindow?.on ?: pictureInPicture,
                                togglePictureInPicture = systemWindow?.let { { interaction++; it.toggle() } } ?: togglePictureInPicture,
                                pictureInPictureEnabled = systemWindow?.enabled ?: pictureInPictureEnabled,
                                menuOpenChanged = { menuOpen = it },
                                toggleMute = { toggleMute() },
                                live = isLive,
                                previousChannel = previousChannel,
                                nextChannel = nextChannel, tracksFocus = tracksFocus, episodesFocus = episodesFocus)
                        }
                    }
                }
                }
                if (showTracks && !stopped) PlaybackTrackPicker(tracks, { choice ->
                    if (choice.kind == PlaybackTrackKind.Subtitle) chooseSubtitle(choice.id)
                    else choice.id?.let(::chooseAudio) ?: send(choice)
                    trackChosen(choice.kind, (if (choice.kind == PlaybackTrackKind.Audio) tracks.audio else tracks.subtitles)
                        .firstOrNull { it.id == choice.id }?.language)
                }, { dismissTracks() }, phone,
                    preferences ?: rendering?.preferences ?: ProfilePreferences(), updatePreferences, shownBox, controlInsets, bottomInset = panelBottomInset, openSettings,
                    pendingSubtitle = pendingSubtitle, subtitleError = subtitleError, retrySubtitle = { retrySubtitle() },
                    pendingAudio = pendingAudio, audioError = audioError, retryAudio = { retryAudio() }, subtitleSync = rendering?.subtitleSync,
                    offsets = rendering?.offsets, openSync = { kind -> showTracks = false; visible = false; sync = kind },
                    onExternalScreen = externalScreen != null,
                    discovery = rendering?.providerDiscovery?.collectAsState()?.value ?: ProviderSubtitleDiscovery.Ready,
                    retryDiscovery = { rendering?.retryProviderDiscovery?.invoke() }, restoreSync = restoreSync, restoreSettings = restoreTrackSettings,
                    presses = presses)
                val syncing = sync
                if (syncing != null && rendering != null && !stopped)
                    PlaybackSyncOverlay(syncing, rendering.offsets, { dismissTiming() },
                        Modifier.windowInsetsPadding(controlInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
                        phone = phone, focusMemory = syncFocus)
                if (phonePanel == PhonePlaybackPanel.Episodes && !stopped && !sourcesOpen) PhoneEpisodePicker(episodePicker.previousTitle ?: title,
                    episodePicker.previousEpisodes ?: episodes, { selected ->
                    if (latestPlaybackKey == playbackKey && latestTitle?.let(::cardLookupKey) == title?.let(::cardLookupKey)) {
                        latestEpisodes.find { cardLookupKey(it) == cardLookupKey(selected) }?.let { episode ->
                            val choose = episodePicker.choose
                            if (choose != null) choose(episode) else { dismissPanel(); latestPlayEpisode?.invoke(episode) }
                        }
                    }
                }, { dismissPanel() }, controlInsets, phone, show, episodeMemory)
                if (!stopped) upNext.episode?.let { candidate ->
                    if (upNext.asking) StillWatchingPrompt(show, candidate, { playUpNext() }, latestClose, controlInsets)
                    else PhoneNextEpisode(candidate, { playUpNext() }, { dismissPanel() }, controlInsets, upNext.countdown, reduceMotion)
                }
                if (showEnded) PlaybackEndPanel(if (phone) PhoneEndStyle else DesktopEndStyle, title,
                    replay = { replayPlayback() }, backToDetails = { latestBackToDetails() }, moreLikeThis = moreLikeThis, insets = controlInsets)
                val failureStyle = if (phone) PhoneFailureStyle else DesktopFailureStyle
                when {
                    stopped && fallback != null -> PlayerFallbackPage(fallback, stopFallback, failureStyle, controlInsets)
                    stopped -> PlayerFailurePage(failureStyle, failureHeadline(isLive, failure, localFailure && neverPlayed),
                        failure = if (undecodable) PlaybackFailure.Undecodable else failure,
                        source = failedSource, positionMillis = failurePositionMillis ?: position, live = isLive,
                        description = tvExtras.failureDescription,
                        primary = failureAction(failure, tryAgain, retry, tvExtras.fallbackLabel, localFailure),
                        choose = chooseSources?.let { chooseSourceAction(localFailure, it) },
                        back = close, title = title, insets = controlInsets)
                    reconnecting -> {
                        if (!controlsShown && !locked) BackControl(close, Modifier.align(Alignment.TopStart)
                            .windowInsetsPadding(controlInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(24.dp),
                            desktop = !phone)
                        if (phone && controlsShown) CentredClearOfChrome(chromeHeight, controlInsets, Modifier.fillMaxSize()) {
                            LiveReconnectingNotice(reconnectLabel)
                        } else {
                            LiveReconnectingNotice(reconnectLabel, Modifier.align(Alignment.Center)
                                .windowInsetsPadding(controlInsets.only(WindowInsetsSides.Horizontal)).padding(24.dp))
                        }
                    }
                    else -> {
                        if (startup != null) StartupProgressScreen(startup, title, artWidth = if (phone) 300.dp else 440.dp,
                            artMaxHeight = if (phone) 220.dp else 320.dp, reduceMotion = reduceMotion, backdrop = !phone,
                            close = close, insets = controlInsets, desktop = !phone)
                        else if (waiting && !(phone && controlsShown)) CircularProgressIndicator(Modifier.align(Alignment.Center).size(40.dp), color = Palette.text)
                    }
                }
                if (!stopped && !showEnded && slateNotice && phonePanel == null && !showTracks)
                    PlayerSlateNotice(slateProvider, phone, controlInsets, if (phone) panelBottomInset else 104.dp, configureSource, chooseSources)
                else if (!stopped && !showEnded) shownAudioNotice?.let { PhoneAudioNotice(it, controlInsets, nextSource) }
                val skippedNotice = autoSkip.notice
                if (!locked && phonePanel == null && !showEnded && !showTracks && sync == null && !stopped) {
                    val promptBottom = maxOf(panelBottomInset, 104.dp)
                    if (skippedNotice != null) PlayerSkippedNotice(skippedNotice, controlInsets, promptBottom) { undoSkip(skippedNotice) }
                    else if (activeSkip != null) PlayerSkipPrompt(activeSkip.left(position), controlInsets, promptBottom) { skipSegment(activeSkip) }
                }
                if (sourcesOpen) sourcePicker()
                (controlError?.takeIf { !stopped && !reconnecting } ?: playerNotice?.unlessInPanel(showTracks)?.text ?: waitNotice?.takeIf { !stopped && !paused && !sourcesOpen })?.let { notice ->
                    val topInset = with(LocalDensity.current) { controlInsets.getTop(this).toDp() }
                    PlayerNoticePill(notice, television = false, phone = phone, topInset = topInset)
                }
            }
        }
    }
    }
}

private class PlayerPointerTracker {
    var inside = false
    var lastLocal: Offset? = null
    var rootOrigin = Offset.Zero
    var topBounds: Rect? = null
    var bottomBounds: Rect? = null

    fun overControls(): Boolean {
        val local = lastLocal ?: return false
        val root = local + rootOrigin
        return topBounds?.contains(root) == true || bottomBounds?.contains(root) == true
    }
}

private const val FocusRestoreFrames = 30
private const val miniVolumeShowMillis = 1_500L

private fun volumeNotice(volume: Float) = "Volume ${(volume * 100).roundToInt()}%"

private fun returnsToPlayer(event: KeyEvent): Boolean = event.type == KeyEventType.KeyDown && (event.key == Key.Escape || event.key == Key.F) &&
    !event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed && !event.isShiftPressed

private enum class PhonePlaybackPanel { Episodes, Next }

internal fun WindowInsets.endSheet(): WindowInsets = only(WindowInsetsSides.Vertical + WindowInsetsSides.End)
