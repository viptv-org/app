package org.viptv.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.LayoutCoordinates
import org.viptv.app.features.live.LiveGuidePlayer
import org.viptv.app.features.live.LiveRoute
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.Color
import org.viptv.app.features.settings.rememberDevicePlaybackState
import org.viptv.app.features.settings.rememberReducedMotion
import org.viptv.app.features.sources.providerLabel
import org.viptv.app.features.sources.qualityLabel
import org.viptv.app.player.DevicePlaybackSurface
import org.viptv.app.player.PlaybackSurface
import org.viptv.app.player.PlayerFact
import org.viptv.app.state.*
import org.viptv.app.state.ApplicationState
import org.viptv.app.features.live.LiveSurf
import org.viptv.app.features.live.LiveSurfOverlay
import org.viptv.engine.wire.Card
import org.viptv.app.connection.skipCredits
import org.viptv.engine.wire.SourceCandidate

@Composable
internal fun PlayerRoute(state: ApplicationState, controller: ApplicationController, television: Boolean,
    phone: Boolean, browser: Boolean, backChanged: ((() -> Unit)?) -> Unit,
    fullscreen: Boolean = false, toggleFullscreen: (() -> Unit)? = null,
    pictureInPicture: Boolean = false, togglePictureInPicture: (() -> Unit)? = null, surface: PlaybackSurface = DevicePlaybackSurface,
    mini: MiniPlayer? = null) {
    val session = LocalPlayerSession.current
    val playing = state.playingTitle()
    val nextPlayable = controller.nextEpisodePlayable(playing.next)
    if (session == null) {
        LaunchedEffect(state.playback, state.selectedProfile, state.sourceTitle?.identity, state.sourceTitle?.provider_id, state.sourceTitle?.parent_identity) {
            controller.loadNextEpisode()
            controller.loadPlaybackSeason()
        }
        LaunchedEffect(state.sourceTitle) { controller.stillWatching.playing(state.sourceTitle) }
    }
    val fallback = state.nextFallbackSource()
    val current = state.currentPlayback()
    val preferences = current.input?.preferences ?: state.preferences?.preferences
    IdlePlayerClose(controller.playerIdle, state.paused, presented = state.presentation != null,
        failed = state.playbackFailure != null, close = controller::closeIdlePlayer)
    val devicePlayback = rememberDevicePlaybackState().value
    val surf = controller.playingSurf(state)
    val activeLiveChannel = controller.playingChannel(state, current.input)
    LaunchedEffect(activeLiveChannel?.id) { activeLiveChannel?.id?.let { controller.loadPlayingGuides(surf, it) } }
    var nonTvControlsVisible by remember { mutableStateOf(false) }
    val latestSurf by rememberUpdatedState(surf)
    val surfBack = remember(backChanged) { { handler: (() -> Unit)? -> backChanged(handler?.let { back -> { if (latestSurf?.clearEntry() != true) back() } }) } }
    val guideable = television && surf?.playing != null
    var guideOpen by remember { mutableStateOf(false) }
    if (!guideable && guideOpen) SideEffect { guideOpen = false }
    val guide: (@Composable ((LayoutCoordinates) -> Unit) -> Unit)? = surf?.playing?.takeIf { guideable && guideOpen }?.let { playing ->
        { window -> LiveRoute(state, controller, true, LiveGuidePlayer(playing.id, window, resume = { guideOpen = false },
            tune = { id -> controller.chooseLiveChannel(id); guideOpen = false })) }
    }
    val liveFavourite = if ((television || mini != null) && !guideOpen) state.tvLiveFavourite(current.input) { input ->
        if (!guideOpen) controller.togglePlayingFavorite(input)
    } else null
    LiveSurfOverlay(surf.takeUnless { guide != null || mini != null }, state.liveGuides, controller::loadLiveSurfGuides,
        showBanner = !phone && (television || !nonTvControlsVisible)) {
        PlayerView(state, controller, television, phone, browser, surfBack, fullscreen, toggleFullscreen, playing, fallback, current, preferences, devicePlayback, surf,
            observe = if (session == null) ({ fact -> controller.observePlaybackFor(current.input, fact) }) else ({}),
            pictureInPicture = pictureInPicture, togglePictureInPicture = togglePictureInPicture,
            liveChannel = activeLiveChannel,
            controlsVisibleChanged = { nonTvControlsVisible = it },
            close = if (guideable && !guideOpen && !state.liveReconnecting && state.playbackFailure == null && state.startup == null && current.input != null) ({ guideOpen = true }) else controller::closePlayer, guide = guide,
            openGuide = if (guideable) ({ guideOpen = true }) else null, nextPlayable = nextPlayable, surface = surface, liveFavourite = liveFavourite, mini = mini)
    }
}

@Composable
private fun PlayerView(state: ApplicationState, controller: ApplicationController, television: Boolean, phone: Boolean, browser: Boolean,
    backChanged: ((() -> Unit)?) -> Unit, fullscreen: Boolean, toggleFullscreen: (() -> Unit)?, playing: PlayingTitle,
    fallback: SourceCandidate?, current: CurrentPlayback, preferences: org.viptv.app.connection.ProfilePreferences?,
    devicePlayback: org.viptv.app.features.settings.DevicePlaybackPreferences, liveSurf: LiveSurf?, observe: (PlayerFact) -> Unit,
    liveChannel: org.viptv.app.features.live.LiveSurfChannel?,
    controlsVisibleChanged: (Boolean) -> Unit,
    close: () -> Unit, guide: (@Composable ((LayoutCoordinates) -> Unit) -> Unit)?, openGuide: (() -> Unit)?,
    pictureInPicture: Boolean = false, togglePictureInPicture: (() -> Unit)? = null, nextPlayable: Boolean = true, surface: PlaybackSurface,
    liveFavourite: TvLiveFavourite?, mini: MiniPlayer?) {
    val detail = state.detail
    val fallbackNotice = state.fallbackNotice
    val isLive = current.input?.live == true || state.liveReconnecting || liveChannel != null || liveSurf?.playing != null ||
        state.sourceTitle?.let { it.isLiveCard() || isLiveChannelTitle(it) } == true
    val retriesItself = state.playbackFailure?.usesDedicatedRetry == false
    val localFailure = retriesItself && controller.desktopLocalPlayback(state.playingSource)
    val torrentFailure = retriesItself && controller.failedNativeTorrent != null
    val retrySource = if (localFailure || torrentFailure) state.playingSource else fallback ?: state.playingSource?.takeIf { isLive }
    val retry = retrySource?.let { { controller.retrySource(it) } }
    val hasRelated = state.sourceTitle?.let { card ->
        detail?.takeIf { detailMatchesPlayback(it, card) }?.recommendations?.isNotEmpty() == true
    } == true
    val switching = controller.episodeSwitch.collectAsState().value?.takeIf {
        it.current === current.input || it.phase == EpisodeSwitchPhase.Starting && sameTitle(it.episode, state.sourceTitle) ||
            it.phase == EpisodeSwitchPhase.Restoring && current.input == null
    }
    val openingEpisode = switching?.phase == EpisodeSwitchPhase.Starting
    val previous = controller.episodeRollback?.previous.takeIf { openingEpisode }?.playingTitle()
    val metadata = controller.episodeMetadata.collectAsState().value
    val episodeSources = switching?.takeIf { it.phase == EpisodeSwitchPhase.Choosing }?.let { selection ->
        val ranked = selection.ranked ?: return@let null
        state.copy(sourceTitle = selection.episode, sourceListOwner = null, playingSource = null, findingSources = false,
            error = null, openFailure = null, failedOpens = emptyList(), downloadedSources = emptyMap())
            .withSourceList(selection.episode, rows = ranked.rows, groups = ranked.groups, complete = true)
    }
    val closeSources = if (episodeSources != null) controller::cancelEpisodeSwitch else controller::closePlayerSources
    val episodePicker = EpisodePickerState(metadata, pending = switching?.key?.takeUnless { switching.phase == EpisodeSwitchPhase.Failed },
        failed = switching?.key?.takeIf { switching.phase == EpisodeSwitchPhase.Failed }, awaitingPresentation = openingEpisode,
        previousTitle = previous?.card, previousEpisodes = previous?.episodes, choose = controller::choosePlayerEpisode,
        cancel = controller::cancelEpisodeSwitch, retryMetadata = controller::retryEpisodeMetadata)
    CompositionLocalProvider(LocalEpisodePicker provides episodePicker) {
    PlayerScreen(current.input, state.paused, controller::pausePlayback,
        observe, close,
        playing.card, phone = phone, previewFrame = if (switching?.phase == EpisodeSwitchPhase.Restoring) playing.card?.landscape
            else previous?.card?.landscape, canvasColor = if (browser) Color.Transparent else Color.Black, television = television,
        tvExtras = TvPlaybackExtras(sourceLabel = state.playingSource?.providerLabel(),
            sourceQuality = state.playingSource?.qualityLabel(), episodes = playing.episodes,
            skips = current.segments, skipIntros = preferences?.skip_intros != false, skipCredits = preferences?.skipCredits != false,
            nextEpisode = playing.next.takeIf { preferences?.next_episode_button != false }, fallbackLabel = fallback?.label.takeUnless { torrentFailure },
            failureDescription = state.openFailureDescription() ?: state.standInDescription() ?: controller.incompleteDescription(state),
            liveFavourite = liveFavourite),
        chooseSources = if (state.sourceTitle?.direct_play == true && !isLive && !localFailure && !torrentFailure) null else controller::chooseAnotherSource, playEpisode = controller::playEpisode,
        retry = retry, tryAgain = controller::tryPlaybackAgain, waitNotice = state.waitNotice?.text, backChanged = backChanged,
        playbackKey = playerScreenKey(current.key, state.playbackFailure),
        trackChosen = { kind, language ->
            if (kind == org.viptv.app.player.PlaybackTrackKind.Audio) controller.rememberAudioLanguage(language)
        }, openSettings = controller::openPlayerSettings,
        preferences = state.preferences?.preferences, updatePreferences = controller::savePlaybackPreferences,
        autoplayNext = devicePlayback.autoplayNext, reduceMotion = rememberReducedMotion(),
        fallback = fallbackNotice?.let { PlayerFallbackNotice(it.message, it.next?.label.orEmpty(), it.next?.fallbackFacts().orEmpty()) },
        stopFallback = if (fallbackNotice != null) controller::stopBestMatchFallback else null,
        audioNotice = state.audioNotice, dismissAudioNotice = controller::dismissAudioNotice,
        slateProvider = state.playingSource?.presentation?.provider_name?.takeIf { it.isNotBlank() },
        configureSource = controller::openPlayerAddons,
        nextSource = if (state.bestMatch != null) controller::playNextSource else null,
        startup = state.startup,
        fullscreen = fullscreen, toggleFullscreen = toggleFullscreen,
        pictureInPicture = pictureInPicture, togglePictureInPicture = togglePictureInPicture,
        failure = state.playbackFailure, failedSource = state.playingSource?.failureName(),
        stillWatching = controller.stillWatching, stillWatchingEpisodes = devicePlayback.stillWatchingEpisodes, show = playing.show,
        desktopShortcuts = !television && !phone && !browser, liveSurf = liveSurf, guide = guide, openGuide = openGuide,
        liveChannel = liveChannel, liveGuides = state.liveGuides, controlsVisibleChanged = controlsVisibleChanged,
        liveReconnecting = state.liveReconnecting,
        replay = controller::replayPlayback, setPaused = controller::setPlaybackPaused,
        backToDetails = { controller.openDetailsFromPlayer(focusRelated = false) },
        moreLikeThis = if (hasRelated) ({ controller.openDetailsFromPlayer(focusRelated = true) }) else null,
        nextEpisodeLoading = state.nextEpisodeLoading,
        nextEpisodePlayable = nextPlayable, playerNotice = state.playerNotice, dismissPlayerNotice = controller::dismissPlayerNotice,
        sourcesOpen = state.playerSources || episodeSources != null, closeSources = closeSources,
        sourcePicker = { PlayerSourcePicker(episodeSources ?: state, television, tablet = phone, browser = browser,
            choose = if (episodeSources != null) controller::pickEpisodeSource else controller::pickPlayerSource,
            close = closeSources, retry = if (episodeSources != null) controller::cancelEpisodeSwitch else controller::retryPlayerSources,
            manageAddons = controller::openPlayerAddons, configureSource = controller::configureSource) },
        mediaCard = state.sourceTitle, surface = surface,
        localFailure = localFailure, neverPlayed = state.presentation == null, failurePositionMillis = state.openFailure?.positionMillis.takeIf { localFailure },
        pictureInPictureEnabled = browser || state.presentation != null && state.playbackFailure == null && state.openingSource == null && state.startup == null, mini = mini)
    }
}

internal fun SourceCandidate.failureName(): String {
    val provider = presentation?.provider_name?.takeIf { it.isNotBlank() }
    return listOfNotNull(provider, qualityLabel()).joinToString(" ").ifBlank { label.ifBlank { provider_id } }
}

internal fun playerEpisodes(current: Card?, loaded: List<Card>): List<Card> {
    val coordinates = current?.identity?.episode ?: return emptyList()
    return phonePlaybackEpisodes(current, loaded)
        .filter { it.identity.episode?.season == coordinates.season }
        .sortedBy { it.identity.episode?.episode }
}
