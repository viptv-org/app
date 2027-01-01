package org.viptv.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.player.*
import org.viptv.app.theme.LocalFitToScreen
import org.viptv.app.state.AppNotice
import org.viptv.app.state.MutationKind
import org.viptv.app.state.StartupProgress
import org.viptv.app.state.isLiveCard
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import org.viptv.app.components.LocalActivationKeys
import org.viptv.app.components.LocalTvHoldRelease
import org.viptv.app.components.TvBackdrop
import org.viptv.app.components.TvHoldRelease
import org.viptv.app.components.frameDelay
import org.viptv.app.components.getsFocusBack
import org.viptv.app.components.requestPlacedFocus
import org.viptv.app.components.tvBackdropSource
import org.viptv.app.features.live.LiveSurf

@Composable
internal fun TvPlayerScreen(input: PlaybackInput?, paused: Boolean, toggle: () -> Unit,
    observe: (PlayerFact) -> Unit, close: () -> Unit, title: Card?, extras: TvPlaybackExtras,
    chooseSources: (() -> Unit)?, playEpisode: ((Card) -> Unit)?, retry: (() -> Unit)?, backChanged: ((() -> Unit)?) -> Unit,
    previewFrame: String? = null, scene: TvPlayerScene = TvPlayerScene.Controls, initialFacts: List<PlayerFact> = emptyList(),
    externalFacts: Flow<PlayerFact> = emptyFlow(), previewCommand: ((PlayerCommand) -> Unit)? = null, trackFocus: Int? = null,
    playbackKey: Any? = input, trackChosen: (PlaybackTrackKind, String?) -> Unit = { _, _ -> },
    preferences: ProfilePreferences? = null, updatePreferences: (ProfilePreferences) -> Unit = {},
    canvasColor: Color = Color.Black, openSettings: (() -> Unit)? = null, autoplayNext: Boolean = false, reduceMotion: Boolean = false,
    fallback: PlayerFallbackNotice? = null, stopFallback: (() -> Unit)? = null, audioNotice: String? = null, nextSource: (() -> Unit)? = null,
    slateProvider: String? = null, configureSource: (() -> Unit)? = null,
    failure: PlaybackFailure? = null, failedSource: String? = null, tryAgain: (() -> Unit)? = null, waitNotice: String? = null, startup: StartupProgress? = null,
    stillWatching: StillWatching? = null, stillWatchingEpisodes: Int = 0, show: String? = null, liveSurf: LiveSurf? = null,
    guide: (@Composable ((LayoutCoordinates) -> Unit) -> Unit)? = null, openGuide: (() -> Unit)? = null,
    liveReconnecting: Boolean = false,
    replay: (() -> Unit)? = null, backToDetails: (() -> Unit)? = null, moreLikeThis: (() -> Unit)? = null,
    nextEpisodeLoading: Boolean = false, nextEpisodePlayable: Boolean = true,
    playerNotice: AppNotice? = null,
    sourcesOpen: Boolean = false, closeSources: () -> Unit = {}, sourcePicker: @Composable () -> Unit = {},
    surface: PlaybackSurface = DevicePlaybackSurface) {
    var retainedInput by remember(playbackKey) { mutableStateOf(input) }
    var stateInput by remember(playbackKey) { mutableStateOf(input) }
    SideEffect { if (input != null) retainedInput = input }
    val rendering = input ?: retainedInput
    val episodePicker = LocalEpisodePicker.current
    val state = remember(playbackKey, rendering != null) {
        TvPlayerState(input, initialFacts, scene, title, UpNext(stillWatching)).also { state ->
            state.sync = rendering?.returnToSync
            state.restoreTrackSettings = rendering?.returnToTrackSettings == true
            if (state.restoreTrackSettings && state.sync == null) state.showTracks = true
            state.showEpisodes = rendering?.returnToEpisodePicker == true || episodePicker.awaitingPresentation
        }
    }
    SideEffect {
        state.rendering = rendering; rendering?.returnToTrackSettings = false; rendering?.returnToSync = null; rendering?.returnToEpisodePicker = false
        if (input != null && input !== stateInput) { state.restart(); stateInput = input }
    }
    RestoreTrackChoices(rendering, state.tracks, ready = state.hasPresented) { state.send(it, previewCommand) }
    val activationKeys = LocalActivationKeys.current
    val stopped = state.failed || state.undecodable || failure != null
    LaunchedEffect(stopped) { if (stopped) state.closePanels() }
    val reconnecting = liveReconnecting && !stopped
    val isLive = state.live || rendering?.live == true || liveReconnecting || liveSurf?.playing != null ||
        (title?.isLiveCard() == true && state.duration == null)
    val reconnectLabel = liveReconnectingLabel(liveSurf?.view?.shown?.name ?: title?.title)
    val opening = !reconnecting && startup != null && (rendering == null || !state.hasPresented)
    val canHaveNext = title == null || title.identity.episode != null
    val hasNextEpisode = canHaveNext && extras.nextEpisode != null && playEpisode != null
    val showEnded = !stopped && !reconnecting && !opening && !isLive && state.ended && !state.showNext && !hasNextEpisode && !nextEpisodeLoading
    KeepDisplayAwake(playbackKeepsScreenAwake(rendering != null, paused || input == null, state.ended, stopped))
    val chromeDrawn = !stopped && !reconnecting && !opening && !showEnded && !(state.buffering && !state.hasPresented) && !(state.showNext && hasNextEpisode)
    val latestChromeDrawn by rememberUpdatedState(chromeDrawn)
    val root = remember { FocusRequester() }; val timeline = remember { FocusRequester() }; val audio = remember { FocusRequester() }
    val source = remember { FocusRequester() }
    val latestClose by rememberUpdatedState(close)
    val latestBackToDetails by rememberUpdatedState(backToDetails ?: close)
    val latestShowEnded by rememberUpdatedState(showEnded)
    val latestReplay by rememberUpdatedState(replay)
    val scope = rememberCoroutineScope()
    val latestSourcesOpen by rememberUpdatedState(sourcesOpen)
    val latestCloseSources by rememberUpdatedState(closeSources)
    fun replayPlayback() {
        state.upNext.status(false)
        state.visible = false
        state.send(PlayerCommand.Seek(0L), previewCommand)
        val callback = latestReplay
        if (callback != null) callback() else if (paused) toggle()
    }
    LaunchedEffect(episodePicker.awaitingPresentation, rendering) {
        if (!episodePicker.awaitingPresentation && rendering?.episodeSwitchConfirmed == true) {
            rendering.episodeSwitchConfirmed = false
            state.showEpisodes = false
        }
    }
    val back = {
        if (latestSourcesOpen) {
            latestCloseSources()
        } else if (state.showEpisodes) {
            episodePicker.cancel()
            state.dismissEpisodes()
        } else if (latestShowEnded) {
            latestBackToDetails()
        } else if (state.back(latestClose, latestChromeDrawn)) scope.launch {
            withFrameNanos { }
            if (state.visible && !state.showTracks && !state.showNext && !state.showEpisodes) {
                if (!state.focusAudio && (state.duration ?: 0) > 0 && !isLive) timeline.requestFocus() else audio.requestFocus()
            } else if (!state.showTracks && !state.showNext && !state.showEpisodes) root.requestFocus()
        }
        Unit
    }
    DisposableEffect(state) { backChanged(back); onDispose { backChanged(null) } }
    // A stream whose clock advances without a presented frame is a black screen this TV cannot decode; surface it instead of playing nothing.
    LaunchedEffect(state) { while (true) { delay(1000); if (state.checkFirstFrame()) observe(PlayerFact.Undecodable) } }
    var slateNotice by remember(playbackKey) { mutableStateOf(false) }
    var slateFocused by remember { mutableStateOf(false) }
    val slateConfigure = remember { FocusRequester() }
    val slateChoose = remember { FocusRequester() }
    fun noteSlate(fact: PlayerFact) { if (fact is PlayerFact.ProbableErrorSlate) slateNotice = true }
    LaunchedEffect(slateNotice) {
        if (slateNotice) { frameDelay(slateNoticeVisibleMillis); slateNotice = false }
        // Only take focus back when the notice had it; the viewer may be anywhere else.
        if (slateFocused) { slateFocused = false; withFrameNanos { }; root.requestFocus() }
    }
    LaunchedEffect(externalFacts, state) { externalFacts.collect { noteSlate(it); state.observe(it) } }
    LaunchedEffect(state.scrubSteps) { if (state.scrubSteps > 0 && state.scrub != null) { frameDelay(ScrubCommitMillis); state.commit(previewCommand) } }
    LaunchedEffect(state.controlError) { state.controlError?.let { frameDelay(playbackControlErrorVisibleMillis); state.controlError = null } }
    val fileLength = state.duration
    val skips = remember(extras.skips, fileLength) { extras.skips.within(fileLength) }
    val activeSkip = skips.firstOrNull { state.position in it.startMillis until it.endMillis }
    val skipActive = (activeSkip != null || state.autoSkip.notice != null) && !state.visible
    val audioPrompt = audioNotice?.takeIf { !stopped }
    val audioPromptActive = audioPrompt != null && nextSource != null
    val audioRequester = remember { FocusRequester() }
    LaunchedEffect(audioPromptActive) { if (audioPromptActive) { withFrameNanos { }; audioRequester.requestFocus() } }
    UpNextEffects(state.upNext, upNextTerms(extras.nextEpisode.takeIf { hasNextEpisode && !isLive }, skips, extras.skipCredits,
        state.position.takeIf { state.progressed }, state.duration, stopped, nextEpisodeAutoplays(autoplayNext, title, isLive) && nextEpisodePlayable, stillWatchingEpisodes),
        paused, shown = !stopped && !reconnecting && !opening && !(state.buffering && !state.hasPresented), held = state.showEpisodes) { playEpisode?.invoke(it) }
    LaunchedEffect(showEnded) {
        if (showEnded) { state.showTracks = false; state.showEpisodes = false; state.scrub = null; state.sync = null; state.visible = false }
    }
    LaunchedEffect(state.visible) { if (state.visible) liveSurf?.hideBanner() }
    val guiding = guide != null
    var stage by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var window by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var overlay by remember { mutableStateOf<LayoutCoordinates?>(null) }
    LaunchedEffect(guiding) { if (guiding) { state.visible = false; liveSurf?.hideBanner() } else window = null }
    var sourcesWereOpen by remember { mutableStateOf(false) }
    var returningToSource by remember { mutableStateOf(false) }
    LaunchedEffect(sourcesOpen) {
        if (sourcesOpen) { sourcesWereOpen = true; state.visible = true }
        else if (sourcesWereOpen) {
            sourcesWereOpen = false
            returningToSource = true
            state.reveal()
            source.focusWhenPlaced()
            withFrameNanos { }
            returningToSource = false
        }
    }
    LaunchedEffect(state.visible, paused, state.interaction, state.buffering, state.showTracks, state.showNext, state.showEpisodes, stopped, state.scrub, sourcesOpen) {
        if (state.visible && !sourcesOpen && !paused && !state.buffering && !state.showTracks && !state.showNext && !state.showEpisodes && !stopped && state.scrub == null && input != null) { frameDelay(controlsAutoHideMillis); state.visible = false }
    }
    val nothingFollows = !hasNextEpisode && !nextEpisodeLoading
    LaunchedEffect(rendering, state.position, skips, extras.skipIntros, extras.skipCredits, nothingFollows, paused) {
        if (!paused) state.autoSkip(rendering, skips, { it.skipsItself(extras.skipIntros, extras.skipCredits, fileLength, nothingFollows) }, previewCommand)
    }
    val skippedNotice = state.autoSkip.notice
    LaunchedEffect(skippedNotice) { if (skippedNotice != null) { frameDelay(skippedNoticeMillis); state.autoSkip.notice = null } }
    LaunchedEffect(state.visible) { if (state.visible) state.autoSkip.notice = null }
    val toggleOsd = {
        if (state.visible) { state.visible = false; state.interaction++ } else state.reveal()
    }
    val canFocusChrome = !state.buffering || state.hasPresented
    val timelineDuration = state.duration.takeUnless { isLive }
    val favouriteRelease = LocalTvHoldRelease.current ?: remember { TvHoldRelease() }
    LaunchedEffect(state.visible, canFocusChrome, stopped, reconnecting, state.showTracks, state.showNext, state.showEpisodes, showEnded, timelineDuration, state.focusAudio, skipActive, audioPromptActive, state.sync, opening, guiding, isLive, sourcesOpen) {
        if (guiding || state.sync != null || showEnded || sourcesOpen || returningToSource) Unit
        else if (state.restoreEpisodesFocus) {
            state.episodesFocus.focusWhenPlaced()
            state.restoreEpisodesFocus = false
        } else if (state.visible && !opening && !reconnecting && canFocusChrome && !stopped && !state.showTracks && !state.showNext && !state.showEpisodes && !audioPromptActive) {
            if (!state.focusAudio && !isLive) timeline.focusWhenPlaced() else audio.focusWhenPlaced()
        }
        else if (!state.showTracks && !state.showNext && !stopped && !state.showEpisodes && !skipActive && !audioPromptActive) root.focusWhenPlaced()
    }
    CompositionLocalProvider(LocalSubtitleClearance provides (LocalSubtitleClearance.current ?: remember { SubtitleClearance() }),
        LocalCaptionLook provides preferences?.let(::captionLook)) {
    TvBackdrop(Modifier.fillMaxSize().drawBehind { drawRect(canvasColor, blendMode = BlendMode.Src) }.focusRequester(root).onFocusChanged { state.rootFocused = it.isFocused }.onPreviewKeyEvent { event ->
        if (favouriteRelease.consumes(event)) return@onPreviewKeyEvent true
        if (guiding) return@onPreviewKeyEvent if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) { back(); true } else false
        if (event.type == KeyEventType.KeyDown) { state.interaction++; if (event.key.cancelsCountdown) state.upNext.countdown.cancel() }
        val surfing = liveSurf?.takeIf { it.playing != null && !state.showTracks && state.sync == null && !state.showEpisodes && !state.showNext && !showEnded }
        if (event.type == KeyEventType.KeyDown && surfing != null && surfing.key(event.key, dpad = (!state.visible || !latestChromeDrawn) && !stopped && !slateNotice)) true
        else if (state.sync != null) false
        else if (state.showTracks && event.key != Key.Escape) false
        else if (state.showTracks && event.type == KeyEventType.KeyDown) {
            state.showTracks = false; state.reveal(audio = true); true
        }
        else if (event.type == KeyEventType.KeyUp && event.key in listOf(Key.DirectionLeft, Key.DirectionRight) &&
            (state.timelineFocused || state.scrub != null)) true
        else if (event.type != KeyEventType.KeyDown) false else when (event.key) {
            Key.Escape -> { back(); true }
            Key.Guide -> openGuide?.let { it(); true } ?: false
            Key.Spacebar, Key.MediaPlayPause -> if (activationKeys) {
                if (!stopped && !showEnded) { if (isLive) toggleOsd() else { state.reveal(); toggle() } }; true
            } else false
            Key.MediaFastForward -> if (activationKeys) { if (!stopped && !showEnded) { if (isLive) toggleOsd() else state.skip(MediaSkipMillis, previewCommand) }; true } else false
            Key.MediaRewind -> if (activationKeys) { if (!stopped && !showEnded) { if (isLive) toggleOsd() else state.skip(-MediaSkipMillis, previewCommand) }; true } else false
            Key.DirectionLeft, Key.DirectionRight -> if (!stopped && !state.showNext && !showEnded && (state.timelineFocused || state.rootFocused || !state.visible)) {
                val delta = if (event.key == Key.DirectionLeft) -1 else 1
                when {
                    isLive && liveSurf != null -> { liveSurf.step(delta); state.interaction++; true }
                    isLive -> false
                    else -> { state.step(delta); true }
                }
            } else false
            Key.DirectionCenter, Key.Enter -> if (!stopped && !state.showNext && !showEnded && (state.timelineFocused || state.rootFocused)) {
                if (isLive) toggleOsd()
                else if (state.scrub != null) state.commit(previewCommand)
                else if (!state.visible) state.reveal()
                else { state.reveal(); toggle() }
                true
            } else false
            Key.DirectionDown -> if (state.timelineFocused) { state.commit(previewCommand); state.visible = false; root.requestFocus(); true }
                else if (!state.visible && !stopped && !state.buffering && !state.showNext && !showEnded) { state.reveal(); true } else false
            Key.DirectionUp -> if (!stopped && !state.buffering && !state.showNext && !showEnded && !state.showTracks && !state.showEpisodes && slateNotice) {
                (if (configureSource != null) slateConfigure else slateChoose).requestFocus(); true
            } else if (!stopped && !state.buffering && !state.showNext && !showEnded && !state.showTracks && !state.showEpisodes && (state.timelineFocused || state.rootFocused || !state.visible)) {
                state.commit(previewCommand); state.reveal(audio = true); true
            } else false
            else -> if (event.key != Key.Back && !state.visible && !stopped && !state.buffering && !state.showNext && !showEnded && !state.showTracks && !state.showEpisodes) {
                state.reveal(); false
            } else false
        }
    }.getsFocusBack().focusable()) {
        val scale = maxWidth / 1920.dp
        val failureStyle = tvFailureStyle(scale)
        Box(Modifier.fillMaxSize().onGloballyPositioned { stage = it }) {
            if (input == null && previewFrame != null) AsyncImage(previewFrame, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (rendering != null && !stopped) surface(rendering, paused || input == null, LocalFitToScreen.current, Modifier.fillMaxSize().guideWindow(stage, window.takeIf { guiding }), {
                if (input === rendering) { noteSlate(it); state.observe(it, paused); observe(it) }
            }, state.commands)
            if (input != null && previewFrame != null && episodePicker.awaitingPresentation)
                AsyncImage(previewFrame, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        if (state.showNext && !stopped) Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color.Black.copy(alpha = .35f),
            .45f to Color.Black.copy(alpha = .55f), 1f to Color.Black.copy(alpha = .82f))))
        when {
            stopped ->
                if (fallback != null) PlayerFallbackPage(fallback, stopFallback, failureStyle)
                else PlayerFailurePage(failureStyle, failureHeadline(isLive, failure),
                    failure = if (state.undecodable) PlaybackFailure.Undecodable else failure,
                    source = failedSource, positionMillis = state.position, live = isLive,
                    description = extras.failureDescription,
                    primary = failureAction(failure, tryAgain, retry, extras.fallbackLabel),
                    choose = chooseSources?.let(::chooseSourceAction),
                    back = close)
            reconnecting ->
                TvLiveReconnecting(reconnectLabel, scale, cancelHint = startup != null || !state.hasPresented)
            opening ->
                StartupProgressScreen(startup, title,
                    artWidth = 640.dp * scale, artMaxHeight = 420.dp * scale,
                    titleSize = (44 * scale).sp, statusSize = (30 * scale).sp, statusGap = 56.dp * scale, reduceMotion = reduceMotion, backdrop = true, cancelHint = true)
            state.buffering && !state.hasPresented -> TvPlayerBuffer(title, extras, scale)
            !isLive && state.showNext && hasNextEpisode -> {
                val next = requireNotNull(extras.nextEpisode)
                val play = {
                    state.upNext.countdown.cancel()
                    if (nextEpisodePlayable) state.upNext.take()?.let { playEpisode?.invoke(it) } else playEpisode?.invoke(next)
                    Unit
                }
                if (state.upNext.asking) TvStillWatching(show, next, scale, play, close)
                else TvNextEpisode(title, next, scale, play, state::keepWatching, extras.creditsLabel, state.upNext.countdown, state.ended, reduceMotion,
                    backToDetails = { state.upNext.close(); latestBackToDetails() })
            }
            showEnded ->
                PlaybackEndPanel(tvEndStyle(scale), title, replay = { replayPlayback() }, backToDetails = { latestBackToDetails() },
                    moreLikeThis = moreLikeThis)
            else -> {
                TvControlsVisibility(state.visible && !state.showTracks && !state.showEpisodes && state.sync == null) {
                    CompositionLocalProvider(LocalTvHoldRelease provides favouriteRelease) {
                        TvPlayerControls(state, title, extras, scale, timeline, audio, source, paused,
                            toggle = toggle, previewCommand = previewCommand, chooseSources = chooseSources, playEpisode = playEpisode)
                    }
                }
                val skip = activeSkip
                if (state.sync != null) Unit
                else if (!state.visible && skippedNotice != null) TvSkippedNotice(skippedNotice, scale) { state.undoSkip(skippedNotice, previewCommand) }
                else if (!state.visible && skip != null) TvSkipPrompt(skip, state.position, scale) { state.skip(skip, previewCommand) }
            }
        }
        if (!stopped && !reconnecting && state.hasPresented && (state.buffering || input == null && rendering != null))
            androidx.compose.material3.CircularProgressIndicator(Modifier.align(androidx.compose.ui.Alignment.Center).size(48.dp * scale), color = Palette.text)
        if (state.showTracks && !stopped) TvPlaybackTrackPicker(state.tracks, preferences ?: rendering?.preferences ?: ProfilePreferences(), updatePreferences, scale,
            { choice ->
                if (choice is PlayerCommand.SelectTrack) when (choice.kind) {
                    PlaybackTrackKind.Subtitle -> state.chooseSubtitle(choice.id, previewCommand)
                    PlaybackTrackKind.Audio -> choice.id?.let { state.chooseAudio(it, previewCommand) } ?: state.send(choice, previewCommand)
                } else state.send(choice, previewCommand)
                (choice as? PlayerCommand.SelectTrack)?.let { pick ->
                    trackChosen(pick.kind, (if (pick.kind == PlaybackTrackKind.Audio) state.tracks.audio else state.tracks.subtitles)
                        .firstOrNull { it.id == pick.id }?.language)
                }
            }, { state.showTracks = false; state.restoreTiming = null; state.restoreTrackSettings = false; state.reveal(audio = true) }, trackFocus,
            dismissChanged = { state.dismissTracks = it }, openSettings = openSettings,
            pendingSubtitle = state.pendingSubtitle, subtitleError = state.subtitleError, subtitleSync = rendering?.subtitleSync,
            pendingAudio = state.pendingAudio, audioError = state.audioError,
            offsets = rendering?.offsets, openSync = { kind -> state.showTracks = false; state.visible = false; state.sync = kind },
            discovery = rendering?.providerDiscovery?.collectAsState()?.value ?: ProviderSubtitleDiscovery.Ready,
            retryDiscovery = { rendering?.retryProviderDiscovery?.invoke() }, restoreSync = state.restoreTiming, restoreSettings = state.restoreTrackSettings,
            presses = state.presses)
        val syncing = state.sync
        if (syncing != null && rendering != null && !stopped)
            PlaybackSyncOverlay(syncing, rendering.offsets, state::dismissTiming, scale = scale, tv = true, focusMemory = state.syncFocus)
        if (state.showEpisodes && !stopped && !sourcesOpen) TvPlayerEpisodePicker(episodePicker.previousEpisodes ?: extras.episodes, scale,
            episodePicker.previousTitle ?: title, { episode ->
            val choose = episodePicker.choose
            if (choose != null) choose(episode) else { state.dismissEpisodes(); playEpisode?.invoke(episode) }
        }, { episodePicker.cancel(); state.dismissEpisodes() }, show, state.episodeMemory)
        if (slateNotice && !stopped && !showEnded && !state.showTracks && !state.showNext && !state.showEpisodes)
            TvSlateNotice(slateProvider, scale, configureSource, chooseSources, slateConfigure, slateChoose) { slateFocused = it }
        else if (!showEnded) audioPrompt?.let { TvAudioNotice(it, scale, nextSource, audioRequester) }
        if (guide != null && !stopped) Box(Modifier.fillMaxSize().onGloballyPositioned { overlay = it }.drawBehind {
            val bounds = overlay?.let { from -> window?.takeIf { it.isAttached && from.isAttached }?.let { from.localBoundingBoxOf(it, false) } }
            if (bounds == null) drawRect(Palette.background)
            else clipPath(Path().apply { addRoundRect(RoundRect(bounds, CornerRadius(14.dp.toPx() * scale))) }, ClipOp.Difference) { drawRect(Palette.background) }
        }) { guide { window = it } }
        if (sourcesOpen) sourcePicker()
        val panelHidesNotice = state.showTracks || guiding && playerNotice?.target?.kind == MutationKind.LiveFavorite
        (state.controlError?.takeIf { !stopped && !reconnecting } ?: playerNotice?.unlessInPanel(panelHidesNotice)?.text ?: waitNotice?.takeIf { !stopped && !paused && !sourcesOpen })?.let { PlayerNoticePill(it, television = true, phone = false, topInset = 0.dp, scale = scale) }
    }
    }
}

private fun Modifier.guideWindow(stage: LayoutCoordinates?, window: LayoutCoordinates?): Modifier = layout { measurable, constraints ->
    val bounds = stage?.let { from -> window?.takeIf { it.isAttached && from.isAttached }?.let { from.localBoundingBoxOf(it, false) } }
    if (bounds == null) {
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    } else {
        val placeable = measurable.measure(Constraints.fixed(bounds.width.roundToInt().coerceAtLeast(1), bounds.height.roundToInt().coerceAtLeast(1)))
        layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(bounds.left.roundToInt(), bounds.top.roundToInt()) }
    }
}

private const val FocusPlacementFrames = 30

// A request made before its control is placed is dropped, so the chrome waits out the frames its 200 ms fade takes to place them.
internal suspend fun FocusRequester.focusWhenPlaced(): Boolean {
    repeat(FocusPlacementFrames) {
        if (requestPlacedFocus()) return true
        withFrameNanos { }
    }
    return false
}
