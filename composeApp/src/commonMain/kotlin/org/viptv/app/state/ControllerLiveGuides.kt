package org.viptv.app.state

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.viptv.app.connection.*
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.LiveGuide
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal const val LiveRecentLimit = 20
private const val LiveGuideConcurrency = 4
internal const val LiveGuideBatchLimit = 60
private const val LiveGuideHorizonSeconds = 6 * 60 * 60L
internal val LiveGuideRetryDelays = listOf(4.seconds, 10.seconds)

internal fun interface LiveGuideBatch {
    suspend fun guides(profile: String, channels: List<String>): List<LiveGuide>
}

internal fun LiveContext.perChannelGuides(): LiveGuideBatch = LiveGuideBatch { profile, channels ->
    val permits = Semaphore(LiveGuideConcurrency)
    coroutineScope {
        channels.map { channel ->
            async {
                permits.withPermit {
                    val fetched = try { device?.liveGuide(profile, channel) ?: requireNotNull(remote).liveGuide(profile, channel) }
                    catch (error: CancellationException) { throw error }
                    catch (error: Exception) {
                        if (error is RemoteFailure && error.status == 401) throw error
                        null
                    }
                    fetched?.takeIf { it.channel_id == channel } ?: unavailableGuide(channel)
                }
            }
        }.awaitAll()
    }
}

internal fun ApplicationController.guideBatch(context: LiveContext): LiveGuideBatch {
    val single = context.perChannelGuides()
    val remote = context.remote?.takeIf { context.device == null } ?: return single
    return LiveGuideBatch { profile, channels ->
        if (liveGuideRouteMissing) return@LiveGuideBatch single.guides(profile, channels)
        val from = org.viptv.app.features.live.liveClock().originMillis / 1000
        try {
            channels.chunked(LiveGuideBatchLimit).flatMap { remote.liveGuides(profile, it, from, from + LiveGuideHorizonSeconds) }
        } catch (error: CancellationException) { throw error }
        catch (error: RemoteFailure) {
            when (error.status) {
                401 -> throw error
                404, 405 -> { liveGuideRouteMissing = true; single.guides(profile, channels) }
                else -> channels.map(::unavailableGuide)
            }
        } catch (error: Exception) { channels.map(::unavailableGuide) }
    }
}

private fun unavailableGuide(channel: String) = LiveGuide(channel_id = channel, programs = emptyList(),
    availability = Availability.TEMPORARILYUNAVAILABLE, reason = "Guide temporarily unavailable")

private fun ApplicationController.ownsLiveGuide(context: LiveContext): Boolean =
    ownsLive(context, visible = false) && liveDirectoryRequest == context.directory && mutable.value.screen in LiveGuideScreens

fun ApplicationController.loadLiveGuides(channels: List<String>) {
    val state = mutable.value
    if (state.screen !in LiveGuideScreens) return
    liveGuideWindow = channels.toSet()
    liveGuideRetries.keys.retainAll(liveGuideWindow)
    val known = (state.livePage?.channels.orEmpty() + state.liveRecent).mapTo(HashSet()) { it.id }
    fetchLiveGuides(channels.distinct().filter { channel ->
        channel in known &&
            channel !in liveGuideInFlight &&
            (state.liveGuides[channel]?.availability == Availability.TEMPORARILYUNAVAILABLE ||
                liveGuideFetchedAt[channel]?.elapsedNow()?.let { it < 5.minutes } != true)
    })
}

private fun ApplicationController.fetchLiveGuides(wanted: List<String>) {
    if (wanted.isEmpty()) return
    val parent = liveGuideBatchJob?.takeIf { it.isActive } ?: SupervisorJob(scope.coroutineContext[Job]).also { liveGuideBatchJob = it }
    liveGuideInFlight.addAll(wanted)
    val context = liveContext()
    val operation = generation
    scope.launch(parent) {
        val guides = try {
            try { liveGuideBatch(context).guides(context.profile, wanted) }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (ownsLiveGuide(context)) run { throw error }
                return@launch
            }
        } finally {
            liveGuideInFlight.removeAll(wanted.toSet())
        }
        if (!ownsLiveGuide(context) || generation != operation) return@launch
        val fetched = TimeSource.Monotonic.markNow()
        guides.filter { it.availability != Availability.TEMPORARILYUNAVAILABLE }.forEach { liveGuideFetchedAt[it.channel_id] = fetched }
        updateState { next ->
            next.copy(liveGuides = next.liveGuides + guides.filterNot {
                it.availability == Availability.TEMPORARILYUNAVAILABLE && next.liveGuides[it.channel_id]?.availability == Availability.AVAILABLE
            }.associateBy { it.channel_id })
        }
        retryLiveGuides(guides.filter { it.availability == Availability.TEMPORARILYUNAVAILABLE }.map { it.channel_id }, parent)
    }
}

private fun ApplicationController.retryLiveGuides(channels: List<String>, parent: Job) {
    channels.filter { it in liveGuideWindow }.groupBy { liveGuideRetries[it] ?: 0 }.forEach { (attempt, group) ->
        val wait = LiveGuideRetryDelays.getOrNull(attempt) ?: return@forEach
        scope.launch(parent) {
            delay(wait)
            if (mutable.value.screen !in LiveGuideScreens) return@launch
            val due = group.filter {
                it in liveGuideWindow && it !in liveGuideInFlight && (liveGuideRetries[it] ?: 0) == attempt &&
                    mutable.value.liveGuides[it]?.availability == Availability.TEMPORARILYUNAVAILABLE
            }
            due.forEach { liveGuideRetries[it] = attempt + 1 }
            fetchLiveGuides(due)
        }
    }
}
