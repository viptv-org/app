package org.viptv.app.state

import kotlinx.serialization.json.JsonObject
import org.viptv.app.cast.*
import org.viptv.app.components.ServerMessages
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.ServerIdentity
import org.viptv.app.connection.deviceDisplayName
import org.viptv.app.connection.isNativeDesktop
import org.viptv.app.connection.recordProgress
import org.viptv.app.connection.openPlayback
import org.viptv.app.features.live.liveClock
import org.viptv.app.features.live.liveTimeAt
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.SourceCandidate

internal class ApplicationCastHost(private val app: ApplicationController) : CastHost {
    override val profileId: String? get() = app.mutable.value.selectedProfile

    override val server: ServerIdentity? get() = app.connection?.server

    override val senderName: String get() = deviceDisplayName()

    override suspend fun admit(target: CastTarget, source: SourceCandidate, client: JsonObject, positionMillis: Long?, defaultReceiver: Boolean): CastLease? {
        val remote = app.connection ?: throw RemoteFailure(409, "Casting needs a VIPTV server.")
        val profile = requireNotNull(profileId)
        suspend fun open(candidate: SourceCandidate) = remote.openPlayback(candidate, profile, clientFacts = client, forceGateway = true,
            positionMillis = positionMillis, torrents = null)
        val lease = try { open(source) } catch (stale: RemoteFailure) {
            if (!stale.expiredSourceGrant()) throw stale
            open(app.sourceAgain(remote, profile, target, source) ?: return null)
        }
        val input = lease.input
        val token = lease.castToken
        if (token == null && !defaultReceiver) {
            runCatching { lease.close() }
            throw RemoteFailure(409, "This server can't cast yet.")
        }
        val state = app.mutable.value
        val data = token?.let {
            castCustomData(CastLoadFacts(input.id, it, input.live || target.live, target, state.currentProfile, remote.origin,
                senderName, lease.castArtwork, state.preferences?.preferences ?: ProfilePreferences(), lease.renewSeconds, profile, remote.server, input.timelineOffsetMillis))
        } ?: JsonObject(emptyMap())
        val keepAlive = object : CastKeepAlive {
            override suspend fun renew() = lease.renew()
            override suspend fun firstFrame() = lease.firstFrame()
            override suspend fun progress(positionMillis: Long, durationMillis: Long?, ended: Boolean) =
                remote.recordProgress(input, target.card, positionMillis, durationMillis, ended = ended, eventAtMillis = app.clockMillis())
        }
        return CastLease(input, data, renewSeconds = lease.renewSeconds, art = castArtworkUrl(lease.castArtwork, remote.origin, target.live), keepAlive = keepAlive) { lease.close() }
    }

    override suspend fun channelSource(target: CastTarget): SourceCandidate? {
        val channel = target.channelId ?: return target.source
        val remote = app.connection ?: throw IllegalStateException("Casting needs a VIPTV server.")
        val profile = requireNotNull(profileId)
        val sources = app.liveSourcesOf(remote, app.local, profile, channel)
        if (sources.isEmpty()) throw IllegalStateException("This channel has no source.")
        return app.successorSource(target.card, sources)
    }

    override fun chooseSource(target: CastTarget) {
        app.cast.expand()
        val channel = target.channelId
        if (channel != null) app.chooseLiveSources(channel, forCast = true, fallbackCard = target.card)
        else app.chooseSource(target.card, startPlayback = false, forCast = true)
    }

    override fun playHere(target: CastTarget, positionMillis: Long?) {
        app.castBypass = true
        app.castFrom = null
        val source = target.source
        if (source == null) {
            app.updateState { it.copy(sourcesForCast = false) }
            target.channelId?.let(app::playLive) ?: app.playTitle(target.card)
            return
        }
        val channel = target.channelId
        if (channel != null) {
            app.cancelLiveRecovery()
            app.livePlaybackChannel = channel
            app.liveFailoverTried.clear()
            app.liveGatewayFallback.clear()
            app.liveAutoFailover = true
            app.mutable.value.selectedProfile?.let { app.sourceMemory.rememberChannel(it, channel) }
            app.startLiveSurf(channel)
        }
        app.updateState { it.copy(sourceTitle = target.card, sourcesForCast = false, sourceReturnScreen = it.screen.castReturn(it))
            .withSourceList(target.card, rows = listOf(source), complete = false) }
        app.openSource(source, forceGateway = false, positionMillis = positionMillis)
    }

    override fun started(target: CastTarget) {
        val local = app.castFrom ?: return
        app.castFrom = null
        if (app.mutable.value.playback !== local) return
        app.closePlayer()
        app.updateState { it.copy(screen = it.screen.castReturn(it)) }
    }

    override fun connected() = app.castFromPlayer()

    override fun ended() {
        app.castFrom = null
        if (app.mutable.value.sourcesForCast && app.mutable.value.screen == Screen.Sources) app.backSources()
    }

    override fun refusal(error: Exception): String? {
        val failure = error as? RemoteFailure ?: return null
        if (failure.status !in 400..499 || failure.sessionExpired) return null
        return ServerMessages.human(failure.message, "This can't play right now.")
    }
}

internal fun Screen.castReturn(state: ApplicationState): Screen =
    if (this == Screen.Sources || this == Screen.Player) state.sourceReturnScreen.takeUnless { it == Screen.Player || it == Screen.Sources } ?: Screen.Home else this

internal fun ApplicationController.allowCast(allowed: Boolean) {
    castAllowed = allowed
    refreshCastSender()
}

internal fun ApplicationController.refreshCastSender() {
    val appId = connection?.castAppId?.takeIf { castAllowed && local == null }
    cast.attach(appId?.let(::platformCastSender) ?: NoCastSender, defaultReceiver = appId == DEFAULT_MEDIA_RECEIVER)
}

private val switchingEpisode = setOf(EpisodeSwitchPhase.Finding, EpisodeSwitchPhase.Choosing, EpisodeSwitchPhase.Opening)

internal fun ApplicationController.castFromPlayer() {
    castBypass = false
    val state = mutable.value
    if (state.screen != Screen.Player) return
    val next = episodeSwitch.value?.takeIf { it.phase in switchingEpisode }
    if (next != null) {
        if (next.source != null) castInsteadOfOpening(next.episode, next.source, null)
        else { closePlayer(); playTitle(next.episode) }
        return
    }
    val card = state.sourceTitle ?: return
    val source = state.playingSource ?: return
    val input = state.playback?.takeIf { it !== opening?.replaces }
    if (input == null) { castInsteadOfOpening(card, source, opening?.positionMillis); return }
    if (input.localTorrent) return
    if (!state.paused) pausePlayback()
    castFrom = input
    cancelSeekReopen()
    cast.cast(castTarget(card, source), (placeToReopen() ?: input.titlePositionMillis).takeUnless { input.live }, liveCastChannels())
}

private fun ApplicationController.castInsteadOfOpening(card: Card, source: SourceCandidate, positionMillis: Long?) {
    val target = castTarget(card, source)
    val channels = if (target.live) liveCastChannels() else emptyList()
    closePlayer()
    startCast(target, source, positionMillis.takeUnless { target.live }, channels)
}

private fun ApplicationController.startCast(target: CastTarget, source: SourceCandidate, positionMillis: Long?, channels: List<CastTarget>): Boolean {
    if (!cast.cast(target, positionMillis, channels)) return false
    clearBestMatchSession()
    updateState { it.copy(screen = it.screen.castReturn(it), playingSource = source, openingSource = null, findingSources = false, pendingAction = null, sourcesForCast = false) }
    return true
}

internal fun ApplicationController.castInstead(source: SourceCandidate, positionMillis: Long?): Boolean {
    val state = mutable.value
    if (castBypass) { castBypass = false; return false }
    val connected = cast.state.value.connected
    if (state.sourcesForCast && !connected) {
        backSources()
        return true
    }
    if (!state.sourcesForCast && !castFollowsPlayback()) return false
    val castSwitching = state.sourcesForCast || (castFrom != null && state.playback === castFrom)
    if (!connected || (state.playback != null && !castSwitching)) return false
    val card = state.sourceTitle ?: return false
    val target = castTarget(card, source)
    val previous = cast.state.value.session
    val resumeAt = positionMillis ?: cast.placeToReopen.takeIf { !target.live && previous?.target?.sameMedia(target) == true }
    val channels = if (target.live) liveCastChannels() else emptyList()
    val staleLocal = state.playback != null
    castFrom = null
    if (staleLocal) closePlayer()
    return startCast(target, source, resumeAt, channels)
}

internal fun ApplicationController.castFollowsPlayback(): Boolean =
    !playbackPlatform.isNativeDesktop && cast.state.value.connected && !castBypass

private fun ApplicationController.castTarget(card: Card, source: SourceCandidate): CastTarget {
    val existing = cast.state.value.session?.target?.takeIf { it.channelId != null && it.card.identity.id == card.identity.id }
    val channel = livePlaybackChannel?.takeIf { id ->
        existing?.channelId == id || mutable.value.livePage?.channels?.any { it.id == id && it.card.identity.id == card.identity.id } == true
    } ?: mutable.value.livePage?.channels?.firstOrNull { it.card.identity.id == card.identity.id && it.card.provider_id == card.provider_id }?.id
        ?: existing?.channelId
    return if (channel != null) liveCastTarget(channel, card, source, number = existing?.number, fallbackProgramme = existing?.programme)
    else CastTarget(card, source.takeUnless { downloadEngine?.record(it.id) != null })
}

private fun ApplicationController.liveCastTarget(
    channel: String,
    card: Card,
    source: SourceCandidate? = null,
    number: String? = null,
    fallbackProgramme: CastProgramme? = null,
): CastTarget {
    val clock = liveClock()
    val programme = mutable.value.liveGuides[channel]?.programs?.firstOrNull { clock.nowMillis in it.start_millis until it.end_millis }?.let {
        CastProgramme(it.title, "${liveTimeAt(it.start_millis, true)}–${liveTimeAt(it.end_millis, true)}",
            ((clock.nowMillis - it.start_millis).toFloat() / (it.end_millis - it.start_millis).coerceAtLeast(1)).coerceIn(0f, 1f))
    } ?: fallbackProgramme
    return CastTarget(card, source, channelId = channel, number = number, programme = programme)
}

internal fun ApplicationController.liveCastChannels(): List<CastTarget> =
    mutable.value.livePage?.channels.orEmpty().map { liveCastTarget(it.id, it.card) }

internal fun ApplicationController.castChannel(channel: String) {
    val card = mutable.value.liveChannel(channel)?.card ?: return
    cast.pickChannel(liveCastTarget(channel, card))
}

internal fun castArtworkUrl(artwork: JsonObject?, origin: String, live: Boolean): String? {
    val slots = if (live) listOf("logo", "landscape", "poster") else listOf("landscape", "poster", "logo")
    val path = slots.firstNotNullOfOrNull { (artwork?.get(it) as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { value -> value.startsWith("/") && !value.startsWith("//") } }
    return path?.let { origin.trimEnd('/') + it }
}
