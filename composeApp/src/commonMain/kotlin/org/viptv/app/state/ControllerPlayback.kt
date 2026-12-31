package org.viptv.app.state

import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.SourceCandidate
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlaybackTrackRestore
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.ProviderSubtitleDiscovery
import org.viptv.app.player.TvDelivery
import org.viptv.app.player.TvPlaybackAttempt
import org.viptv.app.player.Viewing
import org.viptv.app.player.observed
import org.viptv.app.player.possibleStandIn
import org.viptv.app.player.isHlsPlaylist
import org.viptv.app.crash.CrashFacts
import org.viptv.app.crash.playbackAttempt
import org.viptv.app.features.player.PlaybackWaitingStatuses

internal class OpeningPlace(val positionMillis: Long?, val replaces: PlaybackInput?)

internal fun ApplicationController.asksToOpen(positionMillis: Long?) { opening = OpeningPlace(positionMillis, mutable.value.playback) }

fun ApplicationController.playSource(source: SourceCandidate) = playSource(source, forceGateway = false)

fun ApplicationController.playSource(source: SourceCandidate, forceGateway: Boolean) = playSource(source, forceGateway, SourceChoice.Manual)

internal fun ApplicationController.playSource(source: SourceCandidate, forceGateway: Boolean, choice: SourceChoice, pausedAfterOpen: Boolean = false) {
    val current = mutable.value.sources.firstOrNull { it.id == source.id } ?: return
    if (mutable.value.sourcesForDownload && mutable.value.screen == Screen.Sources) { pickDownloadSource(current); return }
    cancelDownloadGrace()
    if (!forceGateway && !mutable.value.sourcesForCast && playLocalCopy(current, pausedAfterOpen)) return
    if (mutable.value.screen == Screen.Player && rejectOfflinePlayerAction()) return
    if (!beginPendingSource(source)) return
    cancelSeekReopen()
    cancelLiveRecovery()
    val restart = takeRestart()
    clearBestMatchSession()
    openSource(current, forceGateway, positionMillis = if (restart) 0L else null, pausedAfterOpen = pausedAfterOpen, choice = choice)
}

internal fun ApplicationController.openSource(source: SourceCandidate, forceGateway: Boolean, positionMillis: Long? = null,
    pausedAfterOpen: Boolean = false, choice: SourceChoice = SourceChoice.None, retryFullCapacity: Boolean = false, localCopy: String? = null,
    trackRestore: PlaybackTrackRestore? = null, managedReopen: ManagedReopen? = null, viewing: Viewing = Viewing(), nativeRetry: NativeTorrentRetry? = null) {
    if (localCopy == null && castInstead(source, positionMillis)) return
    declaredFailure = null
    if (!forceGateway) gatewayFallbackCause = null
    asksToOpen(positionMillis)
    updateState { next ->
        val screen = if (next.inPlayerSettings()) Screen.Settings else Screen.Player
        next.copy(
            screen = screen, playingSource = source, openingSource = source, openingStage = null,
            playbackFailure = null, openFailure = null, playbackEnded = false, navForward = emptyList(),
        )
    }
    run {
        try {
            if (retryFullCapacity) retryingFullCapacity {
                openSourceNow(source, forceGateway, positionMillis, pausedAfterOpen, choice, trackRestore = trackRestore, managedReopen = managedReopen, viewing = viewing)
            } else openSourceNow(source, forceGateway, positionMillis, pausedAfterOpen, choice, localCopy = localCopy, trackRestore = trackRestore,
                managedReopen = managedReopen, viewing = viewing, nativeRetry = nativeRetry)
        }
        catch (error: Exception) {
            val native = nativeRetry != null || error is NativeTorrentFailure
            if (error is CancellationException && (error !is TimeoutCancellationException ||
                !native && managedReopen?.convertVideo != true && !desktopLocalPlayback(source))) throw error
            currentCoroutineContext().ensureActive()
            val remote = error as? RemoteFailure
            if (remote?.sessionExpired != true && managedReopen?.pendingEpisode != null &&
                episodeRollback === managedReopen.pendingEpisode && rollbackEpisodeSwitch(null)) return@run
            if (remote?.sessionExpired != true && !native &&
                recoverLive(PlaybackFailureOrigin.OpenFailed, null, error.failureOperation(), remote?.status, remote?.detail, forceGateway = forceGateway,
                    requestedMillis = positionMillis)) return@run
            val opened = mutable.value.playingSource ?: source
            val again = if (viewing.shown) ({
                castBypass = true
                openSource(opened, forceGateway, positionMillis, pausedAfterOpen, choice, retryFullCapacity, localCopy, trackRestore, managedReopen, viewing.anew(), nativeRetry)
            }) else null
            if (again == null && forceGateway && failBehindMissingGateway(source, error)) return@run
            if (localCopy != null && catalogOnline()) {
                declarePlaybackFailure(PlaybackFailureOrigin.OpenFailed, null, error.failureOperation(), paused = pausedAfterOpen)
                if (streamInsteadOfDownload(PlaybackFailureOrigin.OpenFailed, null, positionMillis)) return@run
            }
            if (!failOpen(opened, error, positionMillis, pausedAfterOpen, again, nativeRetry)) throw error
        }
    }
}

internal suspend fun ApplicationController.openSourceNow(requested: SourceCandidate, forceGateway: Boolean, positionMillis: Long?, pausedAfterOpen: Boolean,
    choice: SourceChoice = SourceChoice.None, keepFinding: Boolean = false, localCopy: String? = null, resolveAgain: Boolean = false, openedEpisode: OpenedEpisodePlayback? = null,
    trackRestore: PlaybackTrackRestore? = null, managedReopen: ManagedReopen? = null, viewing: Viewing = Viewing(),
    nativeRetry: NativeTorrentRetry? = null) {
    var source = requested
    val pendingEpisode = managedReopen?.pendingEpisode
    fun admissionCurrent(): Boolean = when {
        pendingEpisode != null -> episodeRollback === pendingEpisode && mutable.value.screen == Screen.Player &&
            !mutable.value.viewerMovedOn(pendingEpisode.previous.selectedProfile, pendingEpisode.replacement)
        openedEpisode != null -> generation == openedEpisode.generation && mutable.value.screen == Screen.Player &&
            !mutable.value.viewerMovedOn(openedEpisode.profile, openedEpisode.episode) && episodeSwitch.value === openedEpisode.selection
        else -> true
    }
    if (!admissionCurrent()) return
    progressJob?.join()
    currentCoroutineContext().ensureActive()
    if (!admissionCurrent()) return
    val episodeHandoff = openedEpisode != null && !openedEpisode.reuseInput
    val reused = openedEpisode?.takeIf { it.reuseInput }
    val parked = if (episodeHandoff) episodeRollback?.previousLease else reused?.lease
    if (pendingEpisode != null) mutable.value.playback?.revokeTiming()
    val stopping = releaseRemotePlayback(parked, carryEpisodeSwitch = openedEpisode != null || pendingEpisode != null, retainTimingFor = reused?.input)
    this.sourceChoice = choice
    asksToOpen(positionMillis)
    firstFrameSeen = false
    updateState { next ->
        next.copy(
            screen = if (next.inPlayerSettings()) Screen.Settings else Screen.Player,
            playingSource = source, openingSource = source, openingStage = null,
            playback = null, playbackSegments = PlaybackSegments(), presentation = null, paused = pausedAfterOpen,
            findingSources = if (keepFinding) next.findingSources else pickerSearching(next),
        )
    }
    stopping?.join()
    val store = local
    val remote = connection
    val owner = mutable.value.selectedProfile
    val profile = requireNotNull(owner ?: localCopy?.let { downloadEngine?.record(it)?.profileId })
    val title = mutable.value.sourceTitle
    val liveChannel = livePlaybackChannel
    if (!admissionCurrent()) return
    if (mutable.value.preferences == null && owner != null && (localCopy == null || catalogOnline())) loadPreferences()
    val profilePreferences = mutable.value.preferences?.preferences ?: ProfilePreferences()
    val reuseAudio = mutable.value.bestMatch?.reuseAudioLanguages?.get(source.id) ?: remote?.reuseAudioLanguages?.get(source.id)
    val preferences = if (choice == SourceChoice.None && reuseAudio != null) profilePreferences.copy(preferred_audio_language = reuseAudio) else profilePreferences
    if (choice == SourceChoice.Manual) remote?.reuseAudioLanguages?.remove(source.id)
    val stage: (String) -> Unit = { text -> updateState { it.copy(openingStage = text) } }
    suspend fun lease(candidate: SourceCandidate) =
        if (nativeRetry != null) leaseOpener.reopenNative(requireNotNull(remote), candidate, profile, positionMillis, stage)
        else leaseOpener.open(requireNotNull(remote), candidate, profile, forceGateway, positionMillis, stage)
    var keepManagedSubtitle = false
    fun releaseFor(input: PlaybackInput, card: Card): org.viptv.app.player.PlaybackTimingRelease =
        playbackTimingRelease(profile, card, source, input.authorizedTimingRelease)
    suspend fun firstAdmission(): RemotePlaybackLease {
        val operation = managedReopen ?: return lease(source)
        val origin = operation.origin ?: return lease(source)
        if (operation.convertVideo) {
            val converted = origin.reopenWithVideoConversion(requireNotNull(remote), requested, source, profile,
                requireNotNull(positionMillis), trackRestore, stage)
            keepManagedSubtitle = trackRestore?.subtitle?.fromProvider == false &&
                converted.input.gatewayEmbeddedSubtitleIdentity != null &&
                converted.input.gatewayEmbeddedSubtitleIdentity == origin.input.gatewayEmbeddedSubtitleIdentity
            return converted
        }
        val embedded = trackRestore?.embedded ?: return lease(source)
        if (!forceGateway || positionMillis == null || title == null || releaseFor(origin.input, title) != embedded.release)
            return lease(source)
        val pinned = try { origin.reopenManagedSeek(requireNotNull(remote), source, profile, positionMillis, embedded, stage) }
        catch (rejected: RemoteFailure) {
            if (rejected.status != 406 || rejected.code != "delivery_unsupported" || rejected.sessionExpired) throw rejected
            operation.origin = null
            return lease(source)
        } ?: return lease(source)
        pinned.input.timingRelease = releaseFor(pinned.input, title)
        if (pinned.input.matchesManagedSeek(embedded)) {
            keepManagedSubtitle = true
            return pinned
        }
        operation.origin = null
        withContext(NonCancellable) {
            if (withTimeoutOrNull(5_000) { pinned.close(); true } != true)
                throw RemoteFailure(504, "The playback session could not be released.")
        }
        currentCoroutineContext().ensureActive()
        return lease(source)
    }
    suspend fun rediscover(missing: RemoteFailure?): SourceCandidate {
        val found = rediscoveredSource(source, sameFile = nativeRetry != null || managedReopen?.convertVideo == true)
            ?: throw (missing ?: RemoteFailure(404, "This source is no longer available.", "source_not_found"))
        source = found
        updateState { next -> next.copy(playingSource = found, openingSource = found) }
        return found
    }
    val download = localCopy?.let { id ->
        if (openedEpisode?.download == id) {
            downloadEngine?.playing(id)
            openedEpisode.input
        } else openDownload(id, profile, positionMillis)
    }
    val diagnostic = tvPlaybackDiagnostics?.attempt()
    val liveAdmission = diagnostic.takeIf { title?.isLiveCard() == true }
    val lease = if (openedEpisode != null) openedEpisode.lease else if (store == null && download == null) liveAdmission.diagnoseAdmission {
        try {
            if (resolveAgain) rediscover(null)
            try { firstAdmission() }
            catch (stale: RemoteFailure) {
                if (resolveAgain || !stale.expiredSourceGrant() || stale is NativeTorrentFailure && stale.admitted) throw stale
                if (managedReopen?.convertVideo == true && managedReopen.origin?.convertsVideo != true) throw stale
                val renewed = rediscover(stale)
                if (managedReopen?.convertVideo == true) firstAdmission() else lease(renewed)
            }
        } finally { updateState { next -> next.copy(openingStage = null) } }
    } else null
    if (!admissionCurrent()) {
        if (pendingEpisode != null) closePlaybackQuietly(lease)
        endDownloadPlayback(download)
        return
    }
    val localStoreOpen = download == null && store != null
    val opened = liveAdmission.diagnoseAdmission {
        openedEpisode?.input ?: download ?: store?.openSource(source.id) ?: requireNotNull(lease).input
    }
    val startPosition = if (localStoreOpen) positionMillis ?: opened.positionMillis else opened.positionMillis
    // An open outlives the picker that started it: another profile or title meanwhile owns the player.
    if (mutable.value.viewerMovedOn(owner, title)) {
        sourceChoice = SourceChoice.None
        endDownloadPlayback(download)
        if (openedEpisode == null) withContext(NonCancellable) { runCatching { lease?.close() } }
        if (mutable.value.screen == Screen.Player && mutable.value.playback == null) updateState { it.copy(screen = Screen.Sources, openingSource = null) }
        return
    }
    val card = requireNotNull(title)
    opened.timingRelease = playbackTimingRelease(profile, card, source, opened.authorizedTimingRelease,
        allowProviderFingerprint = lease != null)
    val inputPreferences = if (keepManagedSubtitle) preferences.copy(subtitle_mode = "always", subtitles_enabled = true,
        preferred_subtitle_language = opened.gatewayEmbeddedSubtitleIdentity?.language) else preferences
    val input = opened.takeIf { openedEpisode?.reuseInput == true }?.also { it.reopenAt(positionMillis, preferences) }
        ?: PlaybackInput(opened.id, opened.uri, opened.headers, startPosition, opened.profileId,
        opened.revision, timelineOffsetMillis = opened.timelineOffsetMillis, durationMillis = opened.durationMillis, preferences = inputPreferences, live = opened.live,
        diagnostics = playbackDiagnostics, mimeType = opened.mimeType ?: org.viptv.app.player.playbackMimeType(source.presentation?.delivery_format),
        requiredAudioIndex = opened.requiredAudioIndex, localTorrent = opened.localTorrent, title = card.title, startChosen = positionMillis != null,
        stats = opened.stats, owner = playbackKey(card, source), liveChannelId = liveChannel.takeIf { opened.live },
        remoteSeek = if (lease?.reopensForSeek == true) seekByReopening(source, profile, viewing) else null,
        subtitleContent = { id ->
            // A device-local store owns its subtitles: a missing track is empty, never a remote call it cannot make.
            if (download != null) downloadSubtitleContent(download, card, id)
            else if (store != null) store.subtitleContent(id, opened) ?: ByteArray(0)
            else requireNotNull(remote).subtitleContent(id).encodeToByteArray().also { content -> mutable.value.playback?.let { storeDownloadSubtitle(it, card, id, content) } }
        })
    if (openedEpisode?.reuseInput != true) {
        input.tvPlaybackAttempt = diagnostic?.apply { admitted(input.tvDelivery(lease, downloaded = download != null, localStore = localStoreOpen)) }
        carryViewing(input, viewing)
    }
    input.stableFileTracks = lease?.gateway != true && !input.live && !input.isHlsPlaylist()
    input.selectedAudioLanguage = opened.selectedAudioLanguage
    input.gatewaySubtitleLease = opened.gatewaySubtitleLease
    input.gatewayAudioIdentity = opened.gatewayAudioIdentity
    input.gatewayEmbeddedSubtitleIdentity = opened.gatewayEmbeddedSubtitleIdentity
    input.authorizedTimingRelease = opened.authorizedTimingRelease
    input.timingRelease = opened.timingRelease
    if (trackRestore != null && openedEpisode?.reuseInput != true)
        input.restoreTrackChoices(if (lease?.gateway == true) trackRestore.copy(audio = null) else trackRestore, keepManagedSubtitle)
    if (openedEpisode?.reuseInput != true) carrySubtitlePick(input, profile, card)
    carrySpeedPick(input)
    input.finishReport = finishReportFor(profile, card, positionMillis)
    input.length = mediaLengths.of(input)
    if (download != null) input.updateProviderSubtitles(download.providerSubtitles.value)
    rememberPlaybackOffsets(input, profile, card)
    pendingEpisode?.replacementId = input.id
    remotePlayback = lease
    CrashFacts.playbackAttempt = playbackAttempt(source, when {
        download != null -> "local"
        store != null -> "direct"
        lease?.gateway == true -> "gateway"
        else -> "direct"
    })
    tracking = if ((lease != null || (download != null && catalogOnline())) && remote != null) {
        val events = RemotePlaybackEvents(remote, input, card)
        PlaybackTracking(scope, events::emit)
    } else null
    firstFrameSeen = false
    declaredFailure = null
    if (lease != null) keepPlaybackLease(lease, source, forceGateway && !desktopLocalPlayback(source), input)
    lastProgress=null
    completionSeen=false
    progressSavedAt=freshness.time.markNow()
    sourcePreviewSession?.adopted = false
    if (opened.live && liveSurf.playing == null) {
        livePlaybackChannel?.let { channelId ->
            startLiveSurf(channelId)
        }
    }
    val screen = if (mutable.value.inPlayerSettings()) Screen.Settings else Screen.Player
    updateState { next -> next.copy(playback = input, playingSource = source, paused = pausedAfterOpen, playbackEnded = false, presentation = null, screen = screen, error = null, playbackFailure = null, navForward = emptyList(), audioNotice = null, playerNotice = null, pendingAction = null) }
    loadPlayingDetail(card)
    armStartDeadline(input, source)
    loadNextEpisode()
    loadSkipTimes(input, card, lease)
    if (openedEpisode?.reuseInput == true && input.providerDiscovery.value == ProviderSubtitleDiscovery.Finding)
        input.reportProviderDiscovery(ProviderSubtitleDiscovery.Failed)
    if (openedEpisode?.reuseInput != true || input.providerSubtitles.value.isEmpty()) {
        discoverPlaybackSubtitles(input, profile) {
            val host = if (download != null) downloadSubtitleHost(profile) else null
            val snapshot = if (download != null) requireNotNull(host).subtitles(card) else store?.subtitles(profile, card) ?: requireNotNull(remote).subtitles(card)
            if (download != null) check(snapshot.scope.profile_id == profile && host == downloadSubtitleHost(profile))
            val stored = download?.providerSubtitles?.value.orEmpty()
            snapshot.copy(candidates = (stored + snapshot.candidates).distinctBy { it.id })
        }
    }
}

internal suspend fun ApplicationController.adoptPromotedPlayback(lease: RemotePlaybackLease, source: SourceCandidate, card: Card, profile: String) {
    if (mutable.value.preferences == null) loadPreferences()
    val remote = requireNotNull(connection)
    val opened = lease.input
    val profilePreferences = mutable.value.preferences?.preferences ?: ProfilePreferences()
    val reuseAudio = mutable.value.bestMatch?.reuseAudioLanguages?.get(source.id) ?: remote.reuseAudioLanguages[source.id]
    val preferences = if (reuseAudio != null) profilePreferences.copy(preferred_audio_language = reuseAudio) else profilePreferences
    val viewing = Viewing()
    val input = PlaybackInput(opened.id, opened.uri, opened.headers, opened.positionMillis, opened.profileId, opened.revision,
        timelineOffsetMillis = opened.timelineOffsetMillis, durationMillis = opened.durationMillis, preferences = preferences, live = opened.live,
        diagnostics = playbackDiagnostics, mimeType = opened.mimeType ?: org.viptv.app.player.playbackMimeType(source.presentation?.delivery_format),
        requiredAudioIndex = opened.requiredAudioIndex, localTorrent = opened.localTorrent, title = card.title,
        stats = opened.stats, owner = playbackKey(card, source),
        remoteSeek = if (lease.reopensForSeek) seekByReopening(source, profile, viewing) else null,
        subtitleContent = { id -> remote.subtitleContent(id).encodeToByteArray().also { content -> mutable.value.playback?.let { storeDownloadSubtitle(it, card, id, content) } } })
    input.tvPlaybackAttempt = tvPlaybackDiagnostics?.attempt()?.apply { admitted(input.tvDelivery(lease)) }
    carryViewing(input, viewing)
    input.gatewaySubtitleLease = opened.gatewaySubtitleLease
    input.gatewayAudioIdentity = opened.gatewayAudioIdentity
    input.gatewayEmbeddedSubtitleIdentity = opened.gatewayEmbeddedSubtitleIdentity
    input.authorizedTimingRelease = opened.authorizedTimingRelease
    input.timingRelease = playbackTimingRelease(profile, card, source, input.authorizedTimingRelease)
    input.finishReport = finishReportFor(profile, card, reopenedAtMillis = null)
    carrySubtitlePick(input, profile, card)
    carrySpeedPick(input)
    input.length = mediaLengths.of(input)
    rememberPlaybackOffsets(input, profile, card)
    remotePlayback = lease
    CrashFacts.playbackAttempt = playbackAttempt(source, if (lease.gateway) "gateway" else "direct")
    val events = RemotePlaybackEvents(remote, input, card)
    tracking = PlaybackTracking(scope, events::emit)
    firstFrameSeen = false
    declaredFailure = null
    keepPlaybackLease(lease, source, forceGateway = false, input)
    lastProgress = null
    completionSeen = false
    progressSavedAt = freshness.time.markNow()
    val screen = if (mutable.value.inPlayerSettings()) Screen.Settings else Screen.Player
    updateState { next -> next.copy(playback = input, playingSource = source, paused = false, playbackEnded = false, presentation = null, screen = screen, error = null, playbackFailure = null, navForward = emptyList(), audioNotice = null, playerNotice = null, pendingAction = null) }
    loadPlayingDetail(card)
    armStartDeadline(input, source)
    loadNextEpisode()
    loadSkipTimes(input, card, lease)
    discoverPlaybackSubtitles(input, profile) { remote.subtitles(card) }
}

private suspend inline fun <T> TvPlaybackAttempt?.diagnoseAdmission(open: () -> T): T = try {
    open()
} catch (error: Exception) {
    if (error !is CancellationException || error is TimeoutCancellationException && currentCoroutineContext().isActive)
        this?.admissionFailed()
    throw error
}

private fun PlaybackInput.tvDelivery(lease: RemotePlaybackLease?, downloaded: Boolean = false, localStore: Boolean = false): TvDelivery = when {
    downloaded || uri.startsWith("file:") -> TvDelivery.LOCAL_FILE
    localTorrent -> TvDelivery.NATIVE_TORRENT
    lease?.gateway == true -> TvDelivery.GATEWAY
    lease != null || localStore -> TvDelivery.DIRECT
    else -> TvDelivery.UNKNOWN
}

private fun ApplicationController.carrySubtitlePick(input: PlaybackInput, profile: String, card: Card) {
    subtitlePicks.play(sourceMemoryKey(profile, card))
    input.subtitlePicks = subtitlePicks
    input.carrySubtitlePick()
}

private fun ApplicationController.carryViewing(input: PlaybackInput, viewing: Viewing) {
    input.viewing = viewing
    if (input.remoteSeek != null) input.remoteRestart = { paused -> restartInNewSession(input, paused) }
}

private fun ApplicationController.carrySpeedPick(input: PlaybackInput) { input.speedPick = speedPick }

internal fun ApplicationController.resumeDownloadedSubtitles() {
    val input = mutable.value.playback ?: return
    if (input.downloadId() == null) return
    if (subtitleDiscovery == null || input.providerDiscovery.value == ProviderSubtitleDiscovery.Failed)
        input.retryProviderDiscovery()
}

private fun ApplicationController.discoverPlaybackSubtitles(input: PlaybackInput, profile: String,
    discover: suspend () -> org.viptv.engine.wire.SubtitleSnapshot) {
    val downloaded = input.downloadId() != null
    fun current(): Boolean {
        val state = mutable.value
        val owner = state.selectedProfile ?: input.profileId.takeIf { downloaded }
        return state.playback === input && owner == profile
    }
    fun discoverForCurrentPlayback() {
        if (!current() || (downloaded && downloadSubtitleHost(profile) == null) ||
            input.providerDiscovery.value == ProviderSubtitleDiscovery.Finding) return
        input.reportProviderDiscovery(ProviderSubtitleDiscovery.Finding)
        subtitleDiscovery?.cancel()
        subtitleDiscovery = scope.launch {
            try {
                val snapshot = discover()
                if (!current()) return@launch
                input.providerChoicesComplete = snapshot.complete
                input.updateProviderSubtitles(snapshot.candidates)
                val failed = snapshot.candidates.isEmpty() && snapshot.providers.any { it.state == org.viptv.engine.wire.RowState.FAILED }
                input.reportProviderDiscovery(if (failed) ProviderSubtitleDiscovery.Failed else ProviderSubtitleDiscovery.Ready)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (current()) input.reportProviderDiscovery(ProviderSubtitleDiscovery.Failed)
            }
        }
    }
    input.retryProviderDiscovery = ::discoverForCurrentPlayback
    discoverForCurrentPlayback()
}

fun ApplicationController.retrySource(source: SourceCandidate) {
    val state = mutable.value
    if (state.playbackFailure != null && state.playingSource?.id == source.id && (failedNativeTorrent != null || desktopLocalPlayback(source))) {
        val current = state.sources.matchingSourceKey(source) ?: source
        val torrent = failedNativeTorrent
        val input = state.playback
        val download = input?.downloadId()
        if (download == null && rejectOfflinePlayerAction()) return
        if (!beginPendingSource(current)) return
        if (!completionSeen) saveProgress(false)
        val failedOpen = state.openFailure
        val position = when {
            input?.live == true || state.sourceTitle?.isLiveCard() == true -> null
            input != null -> placeToReopen() ?: input.titlePositionMillis
            else -> failedOpen?.positionMillis
        }
        val paused = pausedByViewer()
        cancelSeekReopen()
        cancelLiveRecovery()
        clearBestMatchSession()
        if (torrent != null) return openNativeAgain(current, torrent, paused)
        openSource(current, forceGateway = false, positionMillis = position, pausedAfterOpen = paused,
            localCopy = download, trackRestore = input?.providerTrackToReopen())
        return
    }
    if (!completionSeen) saveProgress(false)
    playSource(source, forceGateway = false, SourceChoice.Manual, pausedAfterOpen = pausedByViewer())
}

internal fun ApplicationController.desktopLocalPlayback(source: SourceCandidate?): Boolean {
    if (local != null || !playbackPlatform.isNativeDesktop) return false
    return source?.id?.let { connection?.playbackRoute(it) }?.let { it == PlaybackRoute.DesktopLocal }
        ?: (remotePlayback == null && connection?.browserSession != true)
}

internal fun PlaybackInput.providerTrackToReopen(): PlaybackTrackRestore? =
    trackChoicesForReopen().takeIf { it.provider != null }?.copy(audio = null)

fun ApplicationController.pausePlayback() = setPlaybackPaused(!mutable.value.paused)

fun ApplicationController.setPlaybackPaused(paused: Boolean) {
    backgroundPlayback = null
    resumeAfterRenewal = null
    settingsPause = null
    if (mutable.value.paused == paused) return
    if (!paused) completionSeen = false
    updateState { next -> next.copy(paused = paused, playbackEnded = if (paused) next.playbackEnded else false) }
    if(paused && !completionSeen) saveProgress(false)
}

fun ApplicationController.savePosition() { if (!completionSeen) saveProgress(false, final = true) }

fun ApplicationController.replayPlayback() {
    backgroundPlayback = null
    resumeAfterRenewal = null
    completionSeen = false
    playerIdle.moving()
    updateState { next -> next.copy(paused = false, playbackEnded = false) }
}

fun ApplicationController.suspendPlayback() {
    val state = mutable.value
    if (state.playback == null || backgroundPlayback != null) return
    playerIdle.leftAt()
    if (!state.paused) {
        backgroundPlayback = state.playback
        updateState { next -> next.copy(paused = true) }
    }
    if (!completionSeen) saveProgress(false, final = true)
}

fun ApplicationController.resumePlayback() {
    if (closeIdlePlayerOnReturn()) return
    val input = backgroundPlayback ?: return
    backgroundPlayback = null
    if (mutable.value.playback !== input || completionSeen) return
    playerIdle.moving()
    if (remotePlayback != null) resumeAfterLease(input)
    else updateState { next -> next.copy(paused = false) }
}

fun ApplicationController.observePlaybackFor(input: PlaybackInput?, fact: PlayerFact) {
    if (input != null && mutable.value.playback === input) observePlayback(input.observed(fact))
}

internal fun ApplicationController.observePlayback(fact: PlayerFact) {
    if (refuseStandIn(fact)) return
    if (fact is PlayerFact.Startup) {
        if (fact.fraction != startupBuffered) { startupBuffered = fact.fraction; updateState { it } }
        return
    }
    if (fact is PlayerFact.Working) return watchPlaybackStall(fact)
    if (fact is PlayerFact.Presentation && !firstFrameSeen) {
        confirmEpisodeSwitch(mutable.value.playback)
        presentedPlayback = mutable.value.presentedPlayback()
        updateState { next -> next.copy(presentation = fact, openingSource = null) }
        firstFrameSeen = true
        mutable.value.playback?.takeIf { !it.live }?.viewing?.shown = true
        liveFailoverTried.clear()
        mutable.value.selectedProfile?.let { profile ->
            rememberStartedSource(profile, mutable.value.sourceTitle, mutable.value.playingSource)
            rememberProviderAffinity(profile)
        }
        startDeadlineJob?.cancel(); startDeadlineJob = null
        rememberSourceChoice()
        if (!mutable.value.paused) tracking?.transition(PlaybackEvent.Start, trackedProgress())
        val capturedInput = mutable.value.playback
        remotePlayback?.let { lease -> frameAcknowledgment = scope.launch {
            fun active() = remotePlayback === lease && mutable.value.playback === capturedInput
            try { acknowledgePlaybackFrame(::active, lease::firstFrame) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { }
        } }
    }
    if (fact is PlayerFact.Progress && !firstFrameSeen && episodeRollback?.replacementId == mutable.value.playback?.id && episodeRollback != null) return
    if (fact is PlayerFact.Progress) {
        val finalBackgroundSample = backgroundPlayback === mutable.value.playback && backgroundPlayback != null && fact != lastProgress
        if (fact.positionMillis != lastProgress?.positionMillis) progressObservedAtMillis = clockMillis()
        lastProgress=fact
        mutable.value.playback?.place?.observe(fact)
        noticeMissedStart(fact)
        tracking?.progressed(fact)
        // ON_STOP pauses the renderer after the controller suspends: flush this last sample even if the 15s timer just ran.
        val creditsReached = leavingInEndCredits() && !possibleStandIn(fact.durationMillis)
        val enteredCredits = creditsReached && creditsSaved !== mutable.value.playback
        creditsSaved = mutable.value.playback.takeIf { creditsReached }
        if ((finalBackgroundSample || enteredCredits) && !completionSeen) saveProgress(false, final = true)
        else if (fact.positionMillis>0 && progressSavedAt.elapsedNow()>=PROGRESS_SAVE_INTERVAL) saveProgress(false)
        maintainNextEpisodePreparation(fact.positionMillis, fact.durationMillis)
    }
    if (fact is PlayerFact.Status) {
        playerIdle.buffering = fact.name in PlaybackWaitingStatuses
        if (fact.name == "Playing") { playerIdle.moving(); settingsPause = null }
    }
    if (fact is PlayerFact.Status && fact.name in listOf("Playing", "Paused") && mutable.value.playback != null) {
        updateState { next -> next.copy(paused = fact.name == "Paused", playbackEnded = if (fact.name == "Playing") false else next.playbackEnded) }
        if (firstFrameSeen) tracking?.transition(if (fact.name == "Paused") PlaybackEvent.Pause else PlaybackEvent.Start, trackedProgress())
    }
    if (fact is PlayerFact.Status && fact.name=="Ended" && !completionSeen) {
        completionSeen=true
        val watched = !missedPlace()
        if (firstFrameSeen) tracking?.transition(PlaybackEvent.Stop, trackedProgress(), ended = watched)
        updateState { next -> next.copy(paused = true, playbackEnded = true) }
        if (mutable.value.nextEpisode == null) loadNextEpisode(force = true)
        saveProgress(watched)
    }
    if (fact is PlayerFact.Tracks) {
        fact.options.audio.firstOrNull { it.selected }?.language?.let { mutable.value.playback?.selectedAudioLanguage = it }
        noticeMissingAudio(fact.options)
    }
    if (fact is PlayerFact.Undecodable) { sourceChoice = SourceChoice.None; startFailed(PlaybackFailureOrigin.Undecodable, mutable.value.playback, dolbyVision = mutable.value.playingSource?.riskyDolbyVision() == true) }
    if (fact is PlayerFact.Failed) { sourceChoice = SourceChoice.None; startFailed(PlaybackFailureOrigin.Renderer, mutable.value.playback) }
    if (fact is PlayerFact.Stuck) { sourceChoice = SourceChoice.None; startFailed(PlaybackFailureOrigin.DeviceStall, mutable.value.playback,
        operation = PLAYER_GAVE_UP, detail = mutable.value.playback?.failureDetail?.let { listOfNotNull(it.code, it.detail).joinToString(";") }) }
    if (fact is PlayerFact.CutShort) downloadCutShort(fact.endMillis)
    clearDisprovedFailure(fact)
    noteLiveRecoveryHealth(fact)
    watchPlaybackStall(fact)
}

fun ApplicationController.closePlayer() {
    subtitlePicks.end()
    speedPick.end()
    leavePlayer()
}

internal fun ApplicationController.leavePlayer() {
    val returnTo = mutable.value.playerExit()
    val live = mutable.value.playback?.live == true
    cancelDownloadGrace()
    cancelSourceDetail()
    cancelPlayingDetail()
    sourcePreviewSession?.adopted = false
    cancelSeekReopen()
    cancelLiveRecovery()
    stopPlayerSources()
    generation++
    job?.cancel()
    playbackSegmentsJob?.cancel()
    startDeadlineJob?.cancel(); startDeadlineJob = null
    clearBestMatchSession()
    playerIdle.closed()
    liveSurf.stop()
    saveLeavingProgress()
    releasePlaybackSession()
    declaredFailure = null
    refusedStandIn = null
    updateState { next ->
        next.copy(
            playback = null, playbackSegments = PlaybackSegments(), screen = returnTo, playerSources = false,
            error = null, playbackFailure = null, openFailure = null, playbackEnded = false, busy = false, playerNotice = null,
            findingSources = false, openingSource = null, openingStage = null, playTapTitle = null,
            detailFailure = null, detail = if (next.detailShell && returnTo != Screen.Details) null else next.detail,
            detailShell = if (returnTo != Screen.Details) false else next.detailShell,
            sourcesStartOver = false, pendingAction = null,
        )
    }
    lastProgress = null
    afterPlayback(live)
    if (returnTo == Screen.Sources && mutable.value.let { it.sourceListOwner != null && !it.sourceListComplete() && it.selectedProfile != null } &&
        catalogOnline() && (connection != null || local != null)) {
        sourcesManualSelection = true
        sourcesStartPlayback = false
        retrySources()
    }
    resumeAwaitingList()
}

fun ApplicationController.openDetailsFromPlayer(focusRelated: Boolean = false) {
    val state = mutable.value
    val card = state.sourceTitle
    val existing = state.detail
    val matchesExisting = existing != null && card != null && detailMatchesPlayback(existing, card)
    val focus = if (focusRelated) DetailFocus(related = true) else null
    closePlayer()
    when {
        matchesExisting -> updateState { it.copy(screen = Screen.Details, detailFocus = focus) }
        card != null -> {
            val target = card.parent_identity?.let { parent ->
                Card(parent, provider_id = card.provider_id, title = card.title, poster = card.poster,
                    landscape = card.landscape, metadata_origin = card.metadata_origin, badges = emptyList())
            } ?: card
            open(target, focus)
        }
        else -> updateState { it.copy(screen = Screen.Details, detailFocus = focus) }
    }
}

internal fun detailMatchesPlayback(detail: org.viptv.engine.wire.DetailSnapshot, card: Card): Boolean =
    sameLookupIdentity(detail.item.identity, card.parent_identity ?: card.identity)
