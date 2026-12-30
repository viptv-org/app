package org.viptv.app.state

import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.LiveGuide
import org.viptv.engine.wire.LivePage
import org.viptv.engine.wire.LiveQuery
import kotlin.time.TimeSource
import kotlin.time.Duration.Companion.minutes

internal data class LiveContext(val profile: String, val remote: RemoteConnection?, val device: LocalConnection?, val directory: Long, val favorites: Long, val configuration: Long)
internal fun ApplicationController.liveContext(): LiveContext = LiveContext(requireNotNull(mutable.value.selectedProfile), connection, local, liveDirectoryRequest, liveFavoriteScope, mutable.value.sourceIntegrations.revision)
internal val LiveGuideScreens = setOf(Screen.Live, Screen.Player)
internal fun ApplicationController.ownsLive(context: LiveContext, visible: Boolean = true): Boolean =
    mutable.value.selectedProfile == context.profile && connection === context.remote && local === context.device &&
        liveFavoriteScope == context.favorites && mutable.value.sourceIntegrations.revision == context.configuration &&
        (!visible || liveDirectoryRequest == context.directory && mutable.value.screen in LiveGuideScreens)

internal const val LIVE_TIMEOUT_MESSAGE = "Your server is taking longer than usual to load Live TV. Try again."

private fun LivePage.sourceScoped(group: String): Boolean = connections.any { group.startsWith("${it.id}::") }

internal suspend fun ApplicationController.loadLive(query: LiveQuery, append: Boolean = false) {
    val operation = generation
    val session = sessionOwner()
    val load = Any().also { liveLoad = it }
    awaitPolicyWrites()
    while (!readLive(query, append, operation)) {
        if (liveLoad !== load || generation != operation || !owns(session) || mutable.value.screen !in LiveGuideScreens)
            throw CancellationException("Live TV selection changed")
    }
}

private suspend fun ApplicationController.readLive(query: LiveQuery, append: Boolean, operation: Long): Boolean {
    if (!append) {
        liveDirectoryRequest++; liveGuideRequest++; liveGuideJob?.cancel(); liveGuideBatchJob?.cancel(); liveGuideBatchJob = null; liveGuideInFlight.clear(); liveGuideFetchedAt.clear(); liveGuideRetries.clear()
        updateState { next -> next.copy(liveGuideLoading = false, liveGuideChannel = null, liveGuides = emptyMap(), livePageError = null) }
    }
    val context = liveContext()
    val rules = mutable.value.listingRules
    var wanted = query
    var channels = if (append) mutable.value.livePage?.channels.orEmpty() else emptyList()
    val initiallyVisibleFavorites = channels.count { mutable.value.isLiveFavorite(it.id) }
    val offsets = mutableSetOf<Long>()
    var favoritesLoaded = append
    while (true) {
        if (!offsets.add(wanted.offset)) throw LocalFailure("Could not continue loading channels. Refresh Live TV.")
        val page = try { context.device?.liveChannels(context.profile, wanted) ?: requireNotNull(context.remote).liveChannels(context.profile, wanted) }
            catch (error: Exception) { if (error.isResponseTimeout()) throw LocalFailure(LIVE_TIMEOUT_MESSAGE) else throw error }
        if (!ownsLive(context) || generation != operation) return false
        val isSingleSourceRaw = page.mode == null || page.mode == "raw"
        // With combined sources on, a Raw page that reports one provider still means "All sources" for the caller.
        val combineRaw = isSingleSourceRaw && context.device == null && mutable.value.liveOrganize.settings.combineSources
        val multiSourcePage = !isSingleSourceRaw || combineRaw ||
            page.channels.any { it.connection_id == "combined" || it.connection_id == "lineup" } ||
            page.channels.map { it.connection_id }.distinct().size > 1 ||
            (page.groups.map { it.id } + listOfNotNull(wanted.group_id)).any { page.sourceScoped(it) }
        val selected = when {
            wanted.connection_id != null -> wanted.connection_id
            multiSourcePage -> null
            else -> page.channels.firstOrNull()?.connection_id
        }
        if (isSingleSourceRaw && wanted.connection_id != null && page.channels.any { it.connection_id != wanted.connection_id })
            throw LocalFailure("The server returned channels from a different TV source. Refresh Live TV.")
        wanted = wanted.copy(connection_id = selected)
        channels = (channels + page.channels).distinctBy { it.id }
        updateState { next -> next.copy(liveQuery = wanted, livePage = page.copy(channels = channels), livePageError = null)
            .let { if (append) it.answering(Screen.Live) else it.listed(Screen.Live, rules) } }
        if (!favoritesLoaded) { loadLiveFavorites(context); favoritesLoaded = true }
        if (!ownsLive(context) || generation != operation) return false
        val state = mutable.value
        val next = page.next_cursor?.toLongOrNull()
        val needsFavoritePage = state.liveFavoritesOnly && state.liveFavoritesAvailable && state.liveFavorites.isNotEmpty() &&
            channels.count { state.isLiveFavorite(it.id) } <= initiallyVisibleFavorites && page.next_cursor != null
        if (!needsFavoritePage) break
        if (next == null || next <= wanted.offset || next > 10_000)
            throw LocalFailure("Could not continue loading channels. Refresh Live TV.")
        wanted = wanted.copy(offset = next)
    }
    val selected = mutable.value.liveGuideChannel?.takeIf { id -> channels.any { it.id == id } }
        ?: channels.firstOrNull { !mutable.value.liveFavoritesOnly || mutable.value.isLiveFavorite(it.id) }?.id
    selected?.let { showLiveGuide(it) }
    return true
}

fun ApplicationController.selectLiveConnection(id: String?) {
    if (id != null && mutable.value.livePage?.connections?.none { it.id == id && it.enabled } != false) return
    val query = mutable.value.liveQuery.copy(connection_id = id, group_id = null, offset = 0)
    readList(Screen.Live, pending = { it.awaitingLive(query) }) { loadLive(query) }
}

fun ApplicationController.filterLive(group: String?) {
    val query = mutable.value.liveQuery.copy(group_id = group, offset = 0)
    readList(Screen.Live, pending = { it.copy(liveFavoritesOnly = false).awaitingLive(query) }) { loadLive(query) }
}

fun ApplicationController.searchLive(term: String) {
    val search = term.trim().takeIf { it.isNotEmpty() }
    if (search == mutable.value.liveQuery.search) { run { }; return }
    val query = mutable.value.liveQuery.copy(search = search, offset = 0)
    readList(Screen.Live, pending = { it.awaitingLive(query) }) { loadLive(query) }
}

fun ApplicationController.filterLiveFavorites() {
    if (!mutable.value.liveFavoritesAvailable) { run { }; return }
    val query = mutable.value.liveQuery.copy(group_id = null, offset = 0)
    readList(Screen.Live, pending = { it.copy(liveFavoritesOnly = true).awaitingLive(query) }) { loadLive(query) }
}
fun ApplicationController.moreLive() = runOnce("Live TV page") {
    if (mutable.value.liveFavoritesOnly && mutable.value.liveFavorites.all { id -> mutable.value.livePage?.channels?.any { it.id == id } == true }) return@runOnce
    val offset = mutable.value.livePage?.next_cursor?.toLongOrNull() ?: return@runOnce
    try {
        if (offset <= mutable.value.liveQuery.offset || offset > 10_000) throw LocalFailure("Could not continue loading channels. Refresh Live TV.")
        loadLive(mutable.value.liveQuery.copy(offset = offset), append = true)
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) {
        if (e is RemoteFailure && e.sessionExpired) throw e
        updateState { it.copy(livePageError = failureMessage(e) ?: "Could not load more.") }
    }
}
fun ApplicationController.refreshLive() = readListOnce(Screen.Live) { resetLiveRecent(); loadLive(mutable.value.liveQuery.copy(offset = 0)) }
fun ApplicationController.retryLiveGuide() {
    val channel = mutable.value.liveGuideChannel ?: return
    askOnce("Guide $channel") { showLiveGuide(channel, true); liveGuideJob }
}

fun ApplicationController.showLiveGuide(channel: String, force: Boolean = false) {
    if (mutable.value.screen !in LiveGuideScreens || mutable.value.liveChannel(channel) == null) return
    liveGuideJob?.cancel()
    val request = ++liveGuideRequest
    val context = liveContext()
    val operation = generation
    updateState { next -> next.copy(liveGuideChannel = channel, liveGuideLoading = false) }
    val cached = mutable.value.liveGuides[channel]
    val fresh = liveGuideFetchedAt[channel]?.elapsedNow()?.let { it < 5.minutes } == true
    if (!force && fresh && cached?.availability != Availability.TEMPORARILYUNAVAILABLE && cached != null) return
    liveGuideJob = scope.launch {
        try {
            if (!force) delay(250)
            if (!ownsLive(context) || generation != operation || liveGuideRequest != request) return@launch
            val ready = mutable.value.liveGuides[channel]
            if (!force && ready != null && ready.availability != Availability.TEMPORARILYUNAVAILABLE &&
                liveGuideFetchedAt[channel]?.elapsedNow()?.let { it < 5.minutes } == true) return@launch
            updateState { next -> next.copy(liveGuideLoading = true) }
            val fetched = try { liveGuideOf(context.remote, context.device, context.profile, channel) }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (error is RemoteFailure && error.sessionExpired && context.device == null) {
                    if (ownsLive(context) && liveGuideRequest == request) expireSession(context.remote, null)
                    return@launch
                }
                if (error is RemoteFailure && error.channelNotFound) {
                    if (ownsLive(context) && generation == operation && liveGuideRequest == request) {
                        updateState { it.copy(error = error.message, errorCode = error.code) }
                    }
                    return@launch
                }
                val reason = if (error is RemoteFailure && error.liveChannelsWarming) error.message else "Could not load the program guide."
                LiveGuide(channel_id = channel, programs = emptyList(), availability = Availability.TEMPORARILYUNAVAILABLE, reason = reason)
            }
            val guide = if (fetched.channel_id != channel) LiveGuide(channel_id = channel, programs = emptyList(), availability = Availability.TEMPORARILYUNAVAILABLE, reason = "Could not load the program guide.")
                else if (fetched.availability == Availability.AVAILABLE && fetched.programs.isEmpty() && fetched.reason == null)
                    fetched.copy(reason = "Guide data isn’t available for this source yet. You can still watch this channel.") else fetched
            if (ownsLive(context) && generation == operation && liveGuideRequest == request && mutable.value.liveChannel(channel) != null) {
                liveGuideFetchedAt[channel] = TimeSource.Monotonic.markNow()
                updateState { next -> next.copy(liveGuides = next.liveGuides + (channel to guide)) }
            }
        } finally {
            if (ownsLive(context) && liveGuideRequest == request) updateState { next -> next.copy(liveGuideLoading = false) }
        }
    }
}

fun ApplicationController.playLive(channel: String) {
    val card = mutable.value.liveChannel(channel)?.card
    if (card == null) {
        updateState { it.copy(error = "Choose an available channel first.") }
        return
    }
    val profile = mutable.value.selectedProfile ?: return
    val enterPlayer = !castFollowsPlayback()
    cancelLiveRecovery()
    livePlaybackChannel = channel
    liveFailoverTried.clear()
    liveGatewayFallback.clear()
    liveAutoFailover = true
    startLiveSurf(channel)
    liveGuideJob?.cancel(); liveGuideBatchJob?.cancel()
    sourceMemory.rememberChannel(profile, channel)
    cancelDetailSourcePreview()
    run(pending = { next ->
        next.copy(
            screen = if (enterPlayer) Screen.Player else next.screen,
            sourceReturnScreen = Screen.Live,
            detail = null,
            sourceTitle = card,
            findingSources = true,
            liveGuideLoading = false,
            sourcesForDownload = false,
            sourcesForCast = false,
            playback = if (enterPlayer) null else next.playback,
            playingSource = if (enterPlayer) null else next.playingSource,
            openingSource = if (enterPlayer) null else next.openingSource,
            openingStage = if (enterPlayer) null else next.openingStage,
            presentation = if (enterPlayer) null else next.presentation,
            playbackFailure = if (enterPlayer) null else next.playbackFailure,
            openFailure = if (enterPlayer) null else next.openFailure,
            playbackEnded = false,
            playbackSegments = if (enterPlayer) PlaybackSegments() else next.playbackSegments,
            navForward = emptyList(),
        ).withoutSourceList()
    }) {
        val operation = generation
        try {
            val sources = liveTuneSources(profile, channel, onThisDevice = enterPlayer)
            if (generation != operation) return@run
            updateState { next -> next.withSourceList(card, rows = sources, complete = true) }
            val best = sources.firstOrNull()
            if (best == null) {
                if (enterPlayer && mutable.value.screen == Screen.Player && mutable.value.playback == null) {
                    updateState { next -> next.copy(screen = Screen.Sources, findingSources = false, pendingAction = null) }
                }
                throw LocalFailure("No playable streams found for this channel.")
            }
            playSource(best, forceGateway = false, choice = SourceChoice.None)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (enterPlayer && generation == operation && mutable.value.screen == Screen.Player && mutable.value.playback == null) {
                updateState { next -> next.copy(screen = Screen.Sources, findingSources = false, pendingAction = null) }
            }
            throw error
        } finally {
            if (generation == operation) updateState { next -> next.copy(findingSources = false) }
        }
    }
}

fun ApplicationController.chooseLiveSources(channel: String) = chooseLiveSources(channel, forCast = false)

internal fun ApplicationController.chooseLiveSources(channel: String, forCast: Boolean, fallbackCard: Card? = null) = run {
    cancelLiveRecovery()
    livePlaybackChannel = channel
    liveFailoverTried.clear()
    liveGatewayFallback.clear()
    liveAutoFailover = false
    if (!forCast) startLiveSurf(channel)
    val operation = generation
    liveGuideJob?.cancel(); liveGuideBatchJob?.cancel()
    val card = mutable.value.liveChannel(channel)?.card ?: fallbackCard ?: throw LocalFailure("Choose an available channel first.")
    val profile = requireNotNull(mutable.value.selectedProfile)
    sourceMemory.rememberChannel(profile, channel)
    cancelDetailSourcePreview()
    updateState { next ->
        next.copy(
            screen = Screen.Sources,
            sourceReturnScreen = if (forCast) next.screen.castReturn(next) else Screen.Live,
            detail = if (forCast) next.detail else null,
            sourceTitle = card,
            findingSources = true,
            liveGuideLoading = false,
            sourcesForDownload = false,
            sourcesForCast = forCast,
        ).withoutSourceList()
    }
    try {
        val sources = liveSourcesOf(connection, local, profile, channel)
        if (generation == operation) updateState { next -> next.withSourceList(card, rows = sources, complete = true) }
    } finally { if (generation == operation) updateState { next -> next.copy(findingSources = false) } }
}

internal fun ApplicationController.resetLiveRequests() {
    cancelLiveRecovery()
    liveGuideRequest++; liveDirectoryRequest++; liveFavoriteScope++
    liveGuideJob?.cancel(); liveGuideJob = null; liveGuideBatchJob?.cancel(); liveGuideBatchJob = null; liveGuideInFlight.clear(); liveGuideFetchedAt.clear(); liveGuideRetries.clear()
    liveSurfGuideJob?.cancel(); liveSurfGuideJob = null; liveSurfGuideRetries.clear(); liveSurf.reset(); liveSurfQuery = null; liveSurfNext = null
    resetLiveRecent()
}
