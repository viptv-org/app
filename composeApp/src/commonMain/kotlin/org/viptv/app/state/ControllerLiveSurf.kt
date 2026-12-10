package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.viptv.app.connection.LiveGuideSource
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.liveSources
import org.viptv.app.connection.perChannelLiveGuides
import org.viptv.app.features.live.LiveSurfChannel
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

internal fun ApplicationState.liveSurfChannels(): List<LiveSurfChannel> =
    livePage?.channels.orEmpty().mapIndexed { index, channel -> LiveSurfChannel(channel, channel.number.takeIf { it > 0 } ?: (index + 1L)) }

internal fun ApplicationController.chooseLiveChannel(id: String): Boolean = liveSurf.choose(id, mutable.value.liveSurfChannels())

internal fun ApplicationController.liveGuideSource(): LiveGuideSource = perChannelLiveGuides(connection, local)

internal fun ApplicationController.tuneLive(target: LiveSurfChannel) {
    if (mutable.value.screen != Screen.Player) return
    val profile = mutable.value.selectedProfile ?: return
    if (mutable.value.sourceTitle == target.channel.card && mutable.value.playback != null) return
    sourceMemory.rememberChannel(profile, target.id)
    run {
        val sources = try { local?.liveSources(profile, target.id) ?: requireNotNull(connection).liveSources(profile, target.id) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if ((failure as? RemoteFailure)?.sessionExpired == true) throw failure; emptyList() }
        if (liveSurf.playing?.id != target.id || mutable.value.screen != Screen.Player) return@run
        val first = sources.firstOrNull()
        if (first == null) { liveSurf.unplayable(target.id); return@run }
        livePlaybackChannel = target.id
        sourcesDiscoveryComplete = false
        updateState { next -> next.copy(sourceTitle = target.channel.card, sources = sources, sourceProducers = emptyList(),
            sourceGroups = org.viptv.app.connection.SourceGroups(), playbackFailure = null) }
        playSource(first)
    }
}

internal fun ApplicationController.openLiveSources(target: LiveSurfChannel) {
    closePlayer()
    playLive(target.id)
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
