package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.viptv.app.connection.LiveGuideSource
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.channelNotFound
import org.viptv.app.connection.liveChannels
import org.viptv.app.connection.liveChannelsWarming
import org.viptv.app.connection.perChannelLiveGuides
import org.viptv.app.features.live.LiveSurfChannel
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.LiveChannel
import kotlin.time.Duration.Companion.minutes

internal fun ApplicationState.liveSurfChannels(): List<LiveSurfChannel> =
    livePage?.channels.orEmpty().mapIndexed { index, channel -> LiveSurfChannel(channel, channel.number.takeIf { it > 0 } ?: (index + 1L)) }

internal fun ApplicationController.chooseLiveChannel(id: String): Boolean {
    val channels = mutable.value.liveSurfChannels()
    if (channels.none { it.id == id }) return liveSurf.choose(id, recentLiveSurfChannels())
    return liveSurf.choose(id, channels, scopeLiveSurf())
}

internal fun ApplicationController.startLiveSurf(id: String) {
    val channels = mutable.value.liveSurfChannels()
    if (channels.none { it.id == id }) liveSurf.start(recentLiveSurfChannels(), id)
    else liveSurf.start(channels, id, scopeLiveSurf())
}

private fun ApplicationController.recentLiveSurfChannels(): List<LiveSurfChannel> {
    val state = mutable.value
    val profile = state.selectedProfile ?: return emptyList()
    return sourceMemory.recentChannels(profile).mapNotNull(state::liveChannel)
        .filter { channel -> state.liveQuery.connection_id.let { it == null || it == channel.connection_id } }
        .mapIndexed { index, channel -> LiveSurfChannel(channel, channel.number.takeIf { it > 0 } ?: (index + 1L)) }
}

private fun ApplicationController.scopeLiveSurf(): Boolean {
    liveSurfQuery = mutable.value.liveQuery
    liveSurfNext = mutable.value.livePage?.next_cursor?.toLongOrNull()
    return liveSurfNext == null
}

private const val LiveSurfPageSize = 200L

internal suspend fun ApplicationController.liveSurfPage(): List<LiveChannel>? {
    val query = liveSurfQuery ?: return null
    val offset = liveSurfNext ?: return null
    val profile = mutable.value.selectedProfile ?: return null
    val wanted = query.copy(offset = offset, limit = LiveSurfPageSize)
    val page = local?.liveChannels(profile, wanted) ?: requireNotNull(connection).liveChannels(profile, wanted)
    if (liveSurfQuery !== query || liveSurfNext != offset || mutable.value.selectedProfile != profile) return emptyList()
    liveSurfNext = page.next_cursor?.toLongOrNull()?.takeIf { it > offset }
    return page.channels.filter { query.connection_id == null || it.connection_id == query.connection_id }
}

internal fun ApplicationController.liveGuideSource(): LiveGuideSource = perChannelLiveGuides(connection, local)

internal fun ApplicationController.tuneLive(target: LiveSurfChannel) {
    if (mutable.value.screen != Screen.Player) return
    val profile = mutable.value.selectedProfile ?: return
    if (mutable.value.sourceTitle == target.channel.card && mutable.value.playback != null) return
    cancelLiveRecovery()
    sourceMemory.rememberChannel(profile, target.id)
    run {
        val sources = try { liveSourcesOf(connection, local, profile, target.id) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if ((failure as? RemoteFailure)?.sessionExpired == true) throw failure
                if (failure is RemoteFailure && (failure.liveChannelsWarming || failure.channelNotFound)) {
                    updateState { it.copy(error = failure.message, errorCode = failure.code) }
                }
                emptyList()
            }
        if (liveSurf.playing?.id != target.id || mutable.value.screen != Screen.Player) return@run
        val first = sources.firstOrNull()
        if (first == null) { liveSurf.unplayable(target.id); return@run }
        livePlaybackChannel = target.id
        liveFailoverTried.clear()
        liveGatewayFallback.clear()
        liveAutoFailover = true
        sourcesDiscoveryComplete = false
        updateState { next -> next.copy(sourceTitle = target.channel.card, sources = sources, sourceProducers = emptyList(),
            sourceGroups = org.viptv.app.connection.SourceGroups(), playbackFailure = null) }
        playSource(first, forceGateway = false, choice = SourceChoice.None)
    }
}

internal fun ApplicationController.openLiveSources(target: LiveSurfChannel) {
    closePlayer()
    chooseLiveSources(target.id)
}

internal fun ApplicationController.loadLiveSurfGuides(channels: List<String>) {
    liveSurfGuideRetries.show(channels)
    val wanted = channels.distinct().filter { id ->
        mutable.value.liveGuides[id]?.availability == Availability.TEMPORARILYUNAVAILABLE ||
            liveGuideFetchedAt[id]?.elapsedNow()?.let { it < 1.minutes } != true
    }
    liveSurfGuideJob?.cancel(); liveSurfGuideJob = null
    fetchLiveSurfGuides(wanted)
}

private fun ApplicationController.fetchLiveSurfGuides(wanted: List<String>) {
    if (wanted.isEmpty()) return
    val profile = mutable.value.selectedProfile ?: return
    val remote = connection
    val device = local
    val source = liveGuideSource()
    val parent = liveSurfGuideJob?.takeIf { it.isActive } ?: SupervisorJob(scope.coroutineContext[Job]).also { liveSurfGuideJob = it }
    scope.launch(parent) {
        val result = try { source.guides(profile, wanted) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { return@launch }
        if (mutable.value.selectedProfile != profile || connection !== remote || local !== device) return@launch
        result.failures.forEach { (channel, failure) ->
            if (failure.channelNotFound) {
                dropLiveChannel(channel)
                updateState { it.copy(error = failure.message, errorCode = failure.code) }
            }
        }
        val guides = result.guides.values.toList() + result.failures.filterValues { it.liveChannelsWarming }
            .map { (channel, failure) -> unavailableGuide(channel, failure.message ?: "Guide temporarily unavailable") }
        showLiveGuides(guides)
        retryUnavailableGuides(liveSurfGuideRetries, guides.filterNot { it.channel_id in result.failures.keys }, parent, ::fetchLiveSurfGuides)
    }
}
