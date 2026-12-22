package org.viptv.app.features.player

import androidx.compose.runtime.Composable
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
import org.viptv.app.state.*
import org.viptv.app.state.ApplicationState
import org.viptv.app.features.live.LiveSurf
import org.viptv.app.features.live.LiveSurfOverlay
import org.viptv.engine.wire.Card
import org.viptv.app.connection.seasonNumber
import org.viptv.app.connection.skipCredits
import org.viptv.app.connection.sameLookupIdentity
import org.viptv.engine.wire.SourceCandidate

@Composable
internal fun PlayerRoute(state: ApplicationState, controller: ApplicationController, television: Boolean,
    phone: Boolean, browser: Boolean, backChanged: ((() -> Unit)?) -> Unit,
    fullscreen: Boolean = false, toggleFullscreen: (() -> Unit)? = null,
    pictureInPicture: Boolean = false, togglePictureInPicture: (() -> Unit)? = null) {
    val detail = state.detail
    val loaded = (detail?.episodes ?: state.downloadedEpisodes(state.sourceTitle)) + state.playbackSeason
    val episodes = playerEpisodes(state.sourceTitle, loaded)
    val nextEpisode = state.nextEpisode ?: nextEpisodeAfter(state.sourceTitle, loaded)
    LaunchedEffect(state.playback, state.selectedProfile, state.sourceTitle?.identity, state.sourceTitle?.provider_id, state.sourceTitle?.parent_identity) {
        controller.loadNextEpisode()
        controller.loadPlaybackSeason()
    }
    val fallback = state.nextFallbackSource()
    val current = state.currentPlayback()
    val preferences = current.input?.preferences ?: state.preferences?.preferences
    val title = state.sourceTitle?.let { card ->
        val episode = card.identity.episode
        val summary = state.summaryCards[card.parent_identity?.id ?: card.identity.id]
        val detailItem = detail?.item?.takeIf { episode != null || sameLookupIdentity(it.identity, card.identity) }
        val logo = card.logo ?: detailItem?.logo ?: summary?.logo
        val landscape = card.landscape ?: detailItem?.landscape ?: summary?.landscape
        val poster = card.poster ?: detailItem?.poster ?: summary?.poster
        if (episode != null && detail != null) card.copy(
            title = detail.item.title,
            subtitle = "S${episode.seasonNumber()} E${episode.episode} · ${card.title}",
            logo = logo,
            landscape = landscape,
            poster = poster,
        ) else if (logo != card.logo || landscape != card.landscape || poster != card.poster) card.copy(
            logo = logo,
            landscape = landscape,
            poster = poster,
        ) else card
    }
    LaunchedEffect(state.sourceTitle) { controller.stillWatching.playing(state.sourceTitle) }
    IdlePlayerClose(controller.playerIdle, state.paused, presented = state.presentation != null,
        failed = state.playbackFailure != null, close = controller::closeIdlePlayer)
    val devicePlayback = rememberDevicePlaybackState().value
    val show = state.sourceTitle?.parent_identity?.let { parent ->
        detail?.item?.takeIf { sameLookupIdentity(it.identity, parent) }?.title
            ?: state.downloads.firstOrNull { it.card.parent_identity == parent }?.seriesTitle
    }
    val surf = controller.liveSurf.takeIf { it.owns(state.sourceTitle) }
    val activeLiveChannel = surf?.view?.shown ?: surf?.playing
        ?: state.sourceTitle?.takeIf {
            current.input?.live == true || it.isLiveCard() || isLiveChannelTitle(it) || controller.livePlaybackChannel != null
        }?.let { card ->
            state.liveSurfChannels().firstOrNull { it.channel.card == card }
                ?: state.liveRecent.firstOrNull { it.card == card }?.let {
                    org.viptv.app.features.live.LiveSurfChannel(it, it.number.takeIf { n -> n > 0 } ?: 1L)
                }
        }
    LaunchedEffect(activeLiveChannel?.id) {
        activeLiveChannel?.id?.let { id ->
            val channels = surf?.around(id).orEmpty().ifEmpty { listOf(id) }
            controller.loadLiveSurfGuides(channels)
        }
    }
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
    LiveSurfOverlay(surf.takeUnless { guide != null }, state.liveGuides, controller::loadLiveSurfGuides,
        showBanner = !phone && (television || !nonTvControlsVisible)) {
        PlayerView(state, controller, television, phone, browser, surfBack, fullscreen, toggleFullscreen, title, episodes, nextEpisode, fallback, current, preferences, devicePlayback, show, surf,
            pictureInPicture = pictureInPicture, togglePictureInPicture = togglePictureInPicture,
            liveChannel = activeLiveChannel,
            controlsVisibleChanged = { nonTvControlsVisible = it },
            close = if (guideable && !guideOpen && !state.liveReconnecting && state.playbackFailure == null && state.startup == null && current.input != null) ({ guideOpen = true }) else controller::closePlayer, guide = guide,
            openGuide = if (guideable) ({ guideOpen = true }) else null)
    }
}

@Composable
private fun PlayerView(state: ApplicationState, controller: ApplicationController, television: Boolean, phone: Boolean, browser: Boolean,
    backChanged: ((() -> Unit)?) -> Unit, fullscreen: Boolean, toggleFullscreen: (() -> Unit)?, title: Card?, episodes: List<Card>, nextEpisode: Card?,
    fallback: SourceCandidate?, current: CurrentPlayback, preferences: org.viptv.app.connection.ProfilePreferences?,
    devicePlayback: org.viptv.app.features.settings.DevicePlaybackPreferences, show: String?, liveSurf: LiveSurf?,
    liveChannel: org.viptv.app.features.live.LiveSurfChannel?,
    controlsVisibleChanged: (Boolean) -> Unit,
    close: () -> Unit, guide: (@Composable ((LayoutCoordinates) -> Unit) -> Unit)?, openGuide: (() -> Unit)?,
    pictureInPicture: Boolean = false, togglePictureInPicture: (() -> Unit)? = null) {
    val detail = state.detail
    val fallbackNotice = state.fallbackNotice
    val isLive = current.input?.live == true || state.liveReconnecting || liveChannel != null || liveSurf?.playing != null ||
        state.sourceTitle?.let { it.isLiveCard() || isLiveChannelTitle(it) } == true
    val retry = fallback?.let { { controller.retrySource(it) } }
        ?: state.playingSource?.takeIf { isLive }?.let { { controller.retrySource(it) } }
    val hasRelated = state.sourceTitle?.let { card ->
        detail?.takeIf { detailMatchesPlayback(it, card) }?.recommendations?.isNotEmpty() == true
    } == true
    PlayerScreen(current.input, state.paused, controller::pausePlayback,
        { fact -> controller.observePlaybackFor(current.input, fact) }, close,
        title, phone = phone, canvasColor = if (browser) Color.Transparent else Color.Black, television = television,
        tvExtras = TvPlaybackExtras(sourceLabel = state.playingSource?.providerLabel(),
            sourceQuality = state.playingSource?.qualityLabel(), episodes = episodes,
            skips = current.segments, skipIntros = preferences?.skip_intros != false, skipCredits = preferences?.skipCredits != false,
            nextEpisode = nextEpisode.takeIf { preferences?.next_episode_button != false }, fallbackLabel = fallback?.label,
            failureDescription = state.openFailureDescription() ?: state.standInDescription()),
        chooseSources = if (state.sourceTitle?.direct_play == true && !isLive) null else controller::chooseAnotherSource, playEpisode = controller::playEpisode,
        retry = retry, tryAgain = controller::retryStandIn, backChanged = backChanged,
        playbackKey = playerScreenKey(current.key, state.playbackFailure),
        trackChosen = controller::rememberTrackChoice, openSettings = controller::openPlayerSettings,
        preferences = state.preferences?.preferences, updatePreferences = controller::savePlaybackPreferences,
        autoplayNext = devicePlayback.autoplayNext, reduceMotion = rememberReducedMotion(),
        fallback = fallbackNotice?.let { PlayerFallbackNotice(it.reason, it.next.label, it.next.fallbackFacts()) },
        stopFallback = if (fallbackNotice != null) controller::stopBestMatchFallback else null,
        audioNotice = state.audioNotice, dismissAudioNotice = controller::dismissAudioNotice,
        slateProvider = state.playingSource?.presentation?.provider_name?.takeIf { it.isNotBlank() },
        configureSource = controller::openPlayerAddons,
        nextSource = if (state.bestMatch != null) controller::playNextSource else null,
        startup = state.startup,
        fullscreen = fullscreen, toggleFullscreen = toggleFullscreen,
        pictureInPicture = pictureInPicture, togglePictureInPicture = togglePictureInPicture,
        failure = state.playbackFailure, failedSource = state.playingSource?.failureName(),
        stillWatching = controller.stillWatching, stillWatchingEpisodes = devicePlayback.stillWatchingEpisodes, show = show,
        desktopShortcuts = !television && !phone && !browser, liveSurf = liveSurf, guide = guide, openGuide = openGuide,
        liveChannel = liveChannel, liveGuides = state.liveGuides, controlsVisibleChanged = controlsVisibleChanged,
        liveReconnecting = state.liveReconnecting,
        replay = controller::replayPlayback, setPaused = controller::setPlaybackPaused,
        backToDetails = { controller.openDetailsFromPlayer(focusRelated = false) },
        moreLikeThis = if (hasRelated) ({ controller.openDetailsFromPlayer(focusRelated = true) }) else null,
        nextEpisodeLoading = state.nextEpisodeLoading,
        sourcesOpen = state.playerSources, closeSources = controller::closePlayerSources,
        sourcePicker = { PlayerSourcePicker(state, television, tablet = phone, browser = browser,
            choose = controller::pickPlayerSource, close = controller::closePlayerSources, retry = controller::retryPlayerSources,
            manageAddons = controller::openPlayerAddons, configureSource = controller::configureSource) },
        mediaCard = state.sourceTitle)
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
