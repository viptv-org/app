package org.viptv.app.state

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.viptv.app.connection.*
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.LiveGuide
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

internal const val LiveRecentLimit = 20
private const val LiveGuideConcurrency = 4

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
                    fetched?.takeIf { it.channel_id == channel } ?: LiveGuide(channel_id = channel, programs = emptyList(),
                        availability = Availability.TEMPORARILYUNAVAILABLE, reason = "Could not load the program guide.")
                }
            }
        }.awaitAll()
    }
}

fun ApplicationController.loadLiveGuides(channels: List<String>) {
    val state = mutable.value
    if (state.screen != Screen.Live) return
    val known = state.livePage?.channels.orEmpty().mapTo(HashSet()) { it.id }
    val wanted = channels.distinct().filter { channel ->
        channel in known && (state.liveGuides[channel]?.availability == Availability.TEMPORARILYUNAVAILABLE ||
            liveGuideFetchedAt[channel]?.elapsedNow()?.let { it < 1.minutes } != true)
    }
    if (wanted.isEmpty()) return
    liveGuideBatchJob?.cancel()
    val context = liveContext()
    val operation = generation
    liveGuideBatchJob = scope.launch {
        val guides = try { liveGuideBatch(context).guides(context.profile, wanted) }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            if (ownsLive(context)) run { throw error }
            return@launch
        }
        if (!ownsLive(context) || generation != operation) return@launch
        val fetched = TimeSource.Monotonic.markNow()
        guides.forEach { liveGuideFetchedAt[it.channel_id] = fetched }
        updateState { next -> next.copy(liveGuides = next.liveGuides + guides.associateBy { it.channel_id }) }
    }
}
