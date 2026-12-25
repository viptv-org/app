package org.viptv.app.features.player

import org.viptv.app.components.GoneArtwork
import org.viptv.app.connection.sameLookupIdentity
import org.viptv.app.connection.seasonNumber
import org.viptv.app.features.live.LiveSurf
import org.viptv.app.features.live.LiveSurfChannel
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.downloadedEpisodes
import org.viptv.app.state.isLiveCard
import org.viptv.app.state.liveSurfChannels
import org.viptv.app.state.loadLiveSurfGuides
import org.viptv.app.state.summaryCards
import org.viptv.engine.wire.Card

internal class PlayingTitle(val card: Card?, val show: String?, val episodes: List<Card>, val next: Card?)

internal fun ApplicationState.playingTitle(): PlayingTitle {
    val loaded = (detail?.episodes ?: downloadedEpisodes(sourceTitle)) + playbackSeason
    return PlayingTitle(playingCard(), playingShow(), playerEpisodes(sourceTitle, loaded), nextEpisode ?: nextEpisodeAfter(sourceTitle, loaded))
}

private fun ApplicationState.playingCard(): Card? {
    val card = sourceTitle ?: return null
    val episode = card.identity.episode
    val summary = summaryCards[card.parent_identity?.id ?: card.identity.id]
    val detailItem = detail?.item?.takeIf { episode != null || sameLookupIdentity(it.identity, card.identity) }
    val logo = card.logo ?: detailItem?.logo ?: summary?.logo
    val landscape = card.landscape?.takeUnless(GoneArtwork::contains) ?: detailItem?.landscape ?: summary?.landscape
    val poster = card.poster ?: detailItem?.poster ?: summary?.poster
    return if (episode != null && detail != null) card.copy(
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

private fun ApplicationState.playingShow(): String? = sourceTitle?.parent_identity?.let { parent ->
    detail?.item?.takeIf { sameLookupIdentity(it.identity, parent) }?.title
        ?: downloads.firstOrNull { it.card.parent_identity == parent }?.seriesTitle
}

internal fun ApplicationController.playingSurf(state: ApplicationState): LiveSurf? = liveSurf.takeIf { it.owns(state.sourceTitle) }

internal fun ApplicationController.playingChannel(state: ApplicationState, input: PlaybackInput?): LiveSurfChannel? {
    val surf = playingSurf(state)
    return surf?.view?.shown ?: surf?.playing ?: state.sourceTitle?.takeIf {
        input?.live == true || it.isLiveCard() || isLiveChannelTitle(it) || livePlaybackChannel != null
    }?.let { card ->
        state.liveSurfChannels().firstOrNull { it.channel.card == card }
            ?: state.liveRecent.firstOrNull { it.card == card }?.let { LiveSurfChannel(it, it.number.takeIf { n -> n > 0 } ?: 1L) }
    }
}

internal fun ApplicationController.loadPlayingGuides(surf: LiveSurf?, channel: String) =
    loadLiveSurfGuides(surf?.around(channel).orEmpty().ifEmpty { listOf(channel) })

internal class EpisodeSteps(val episodes: List<Card>, val next: Card?, val previous: Card?)

internal fun episodeSteps(title: Card?, loaded: List<Card>, next: Card?, chrome: PlayerChromePolicy): EpisodeSteps {
    val episodes = if (chrome.showsEpisodes) phonePlaybackEpisodes(title, loaded) else emptyList()
    val episode = chrome.showsEpisodes && title?.identity?.episode != null
    return EpisodeSteps(episodes, next.takeIf { episode && chrome.showsNext }, if (episode) previousEpisodeBefore(title, episodes) else null)
}
