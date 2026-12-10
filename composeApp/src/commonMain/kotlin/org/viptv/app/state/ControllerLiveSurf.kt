package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.viptv.app.connection.LiveGuideSource
import org.viptv.app.connection.liveSources
import org.viptv.app.connection.perChannelLiveGuides
import org.viptv.app.features.live.LiveSurfChannel
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

internal fun ApplicationState.liveSurfChannels(): List<LiveSurfChannel> =
    livePage?.channels.orEmpty().mapIndexed { index, channel -> LiveSurfChannel(channel, channel.number.takeIf { it > 0 } ?: (index + 1L)) }

internal fun ApplicationController.liveGuideSource(): LiveGuideSource = perChannelLiveGuides(connection, local)

internal fun ApplicationController.tuneLive(target: LiveSurfChannel) {
    if (mutable.value.screen != Screen.Player) return
    val profile = mutable.value.selectedProfile ?: return
    livePlaybackChannel = target.id
    sourcesDiscoveryComplete = false
    updateState { next -> next.copy(sourceTitle = target.channel.card, sources = emptyList(), sourceProducers = emptyList(),
        sourceGroups = org.viptv.app.connection.SourceGroups(), playbackFailure = null) }
    run {
        val sources = local?.liveSources(profile, target.id) ?: requireNotNull(connection).liveSources(profile, target.id)
        if (mutable.value.sourceTitle != target.channel.card) return@run
        updateState { next -> next.copy(sources = sources) }
        val first = sources.firstOrNull()
        if (first != null) { playSource(first); return@run }
        releasePlaybackSession()
        liveSurf.stop()
        updateState { next -> next.copy(playback = null, screen = Screen.Sources, sourceReturnScreen = Screen.Live, findingSources = false) }
    }
}

internal fun ApplicationController.loadLiveSurfGuides(channels: List<String>) {
    val wanted = channels.distinct().filter { id -> liveGuideFetchedAt[id]?.elapsedNow()?.let { it < 1.minutes } != true }
    if (wanted.isEmpty()) return
    val profile = mutable.value.selectedProfile ?: return
    val remote = connection
    val device = local
    val source = liveGuideSource()
    liveSurfGuideJob?.cancel()
    liveSurfGuideJob = scope.launch {
        val guides = try { source.guides(profile, wanted) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { return@launch }
        if (mutable.value.selectedProfile != profile || connection !== remote || local !== device) return@launch
        val fetched = TimeSource.Monotonic.markNow()
        guides.keys.forEach { liveGuideFetchedAt[it] = fetched }
        updateState { next -> next.copy(liveGuides = next.liveGuides + guides) }
    }
}
