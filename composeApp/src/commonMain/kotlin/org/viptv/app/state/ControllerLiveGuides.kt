package org.viptv.app.state

import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.LiveGuide
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal const val LiveRecentLimit = 20
internal const val LiveGuideBatchLimit = 60
private const val LiveGuideHorizonSeconds = 6 * 60 * 60L
internal val LiveGuideRetryDelays = listOf(4.seconds, 10.seconds)

internal class LiveGuideReply(val guides: List<LiveGuide>, val unanswered: Set<String> = emptySet(), val failures: Map<String, RemoteFailure> = emptyMap())

internal fun interface LiveGuideBatch {
    suspend fun guides(profile: String, channels: List<String>): LiveGuideReply
}

internal fun LiveContext.perChannelGuides(): LiveGuideBatch = LiveGuideBatch { profile, channels ->
    val result = perChannelLiveGuides(remote, device).guides(profile, channels)
    val answered = result.guides.keys
    val failures = result.failures
    val failed = failures.mapNotNull { (channel, failure) ->
        if (failure.channelNotFound) null
        else unavailableGuide(channel, if (failure.liveChannelsWarming) failure.message ?: "Guide temporarily unavailable" else "Guide temporarily unavailable")
    }
    val missing = channels.filterNot { it in answered }
    LiveGuideReply(result.guides.values.toList() + failed + missing.filterNot { it in failures }.map(::unavailableGuide), missing.toSet(), failures)
}

private fun unanswered(channels: List<String>, guides: List<LiveGuide>): LiveGuideReply {
    val answered = guides.mapTo(HashSet()) { it.channel_id }
    val missing = channels.filterNot { it in answered }
    return LiveGuideReply(guides + missing.map(::unavailableGuide), missing.toSet())
}

internal fun ApplicationController.guideBatch(context: LiveContext): LiveGuideBatch {
    val single = context.perChannelGuides()
    val remote = context.remote?.takeIf { context.device == null } ?: return single
    return LiveGuideBatch { profile, channels ->
        if (liveGuideRouteMissing) return@LiveGuideBatch single.guides(profile, channels)
        val from = org.viptv.app.features.live.liveClock().originMillis / 1000
        try {
            LiveGuideReply(channels.chunked(LiveGuideBatchLimit).flatMap { retryLiveWarming { remote.liveGuides(profile, it, from, from + LiveGuideHorizonSeconds) } })
        } catch (error: CancellationException) { throw error }
        catch (error: RemoteFailure) {
            when {
                error.status == 401 -> throw error
                error.status == 404 || error.status == 405 -> { liveGuideRouteMissing = true; single.guides(profile, channels) }
                error.liveChannelsWarming -> LiveGuideReply(channels.map { unavailableGuide(it, error.message ?: "Guide temporarily unavailable") }, channels.toSet(), channels.associateWith { error })
                else -> unanswered(channels, emptyList())
            }
        } catch (error: Exception) { unanswered(channels, emptyList()) }
    }
}

internal fun unavailableGuide(channel: String, reason: String = "Guide temporarily unavailable") = LiveGuide(channel_id = channel, programs = emptyList(),
    availability = Availability.TEMPORARILYUNAVAILABLE, reason = reason)

private fun ApplicationController.ownsLiveGuide(context: LiveContext): Boolean =
    ownsLive(context, visible = false) && liveDirectoryRequest == context.directory && mutable.value.screen in LiveGuideScreens

internal class LiveGuideRetries {
    private var window = emptySet<String>()
    private val attempts = mutableMapOf<String, Int>()
    fun show(channels: Collection<String>) { window = channels.toSet(); attempts.keys.retainAll(window) }
    fun clear() { window = emptySet(); attempts.clear() }
    internal fun due(channels: Collection<String>) = channels.filter { it in window }.groupBy { attempts[it] ?: 0 }
    internal fun take(channels: List<String>, attempt: Int) = channels.filter { it in window && (attempts[it] ?: 0) == attempt }
        .onEach { attempts[it] = attempt + 1 }
}

internal fun ApplicationController.showLiveGuides(guides: Collection<LiveGuide>) {
    val fetched = TimeSource.Monotonic.markNow()
    guides.filter { it.availability != Availability.TEMPORARILYUNAVAILABLE }.forEach { liveGuideFetchedAt[it.channel_id] = fetched }
    updateState { next ->
        next.copy(liveGuides = next.liveGuides + guides.filterNot {
            it.availability == Availability.TEMPORARILYUNAVAILABLE && next.liveGuides[it.channel_id]?.availability == Availability.AVAILABLE
        }.associateBy { it.channel_id })
    }
}

internal fun ApplicationController.retryUnavailableGuides(retries: LiveGuideRetries, guides: Collection<LiveGuide>, parent: Job,
    fetch: (List<String>) -> Unit) {
    val unavailable = guides.filter { it.availability == Availability.TEMPORARILYUNAVAILABLE }.map { it.channel_id }
    retries.due(unavailable).forEach { (attempt, group) ->
        val wait = LiveGuideRetryDelays.getOrNull(attempt) ?: return@forEach
        scope.launch(parent) {
            delay(wait)
            if (mutable.value.screen !in LiveGuideScreens) return@launch
            val still = group.filter { it !in liveGuideInFlight && mutable.value.liveGuides[it]?.availability == Availability.TEMPORARILYUNAVAILABLE }
            retries.take(still, attempt).takeIf { it.isNotEmpty() }?.let(fetch)
        }
    }
}

fun ApplicationController.loadLiveGuides(channels: List<String>) {
    val state = mutable.value
    if (state.screen !in LiveGuideScreens) return
    liveGuideRetries.show(channels)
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
        val reply = try {
            try { liveGuideBatch(context).guides(context.profile, wanted) }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (error is RemoteFailure && error.sessionExpired && context.device == null) {
                    if (ownsLiveGuide(context)) expireSession(context.remote, null)
                    return@launch
                }
                unanswered(wanted, emptyList())
            }
        } finally {
            liveGuideInFlight.removeAll(wanted.toSet())
        }
        if (!ownsLiveGuide(context) || generation != operation) return@launch
        reply.failures.forEach { (channel, failure) ->
            if (failure.channelNotFound) {
                dropLiveChannel(channel)
                updateState { it.copy(error = failure.message, errorCode = failure.code) }
            }
        }
        showLiveGuides(reply.guides)
        retryUnavailableGuides(liveGuideRetries, reply.guides.filterNot { it.channel_id in reply.unanswered }, parent, ::fetchLiveGuides)
    }
}
