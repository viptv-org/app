package org.viptv.app.state

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.withLock
import org.viptv.app.connection.*
import org.viptv.app.downloads.*
import org.viptv.app.features.downloads.OFFLINE_ACTION_REASON
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.features.player.TvSkipKind
import org.viptv.app.features.player.TvSkipRange
import org.viptv.app.features.player.incompleteDescription
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.durationOr
import org.viptv.app.player.missedLanding
import org.viptv.app.player.onlyStreams
import org.viptv.app.player.runtimeMillis
import org.viptv.app.player.signsOnlySubtitle
import org.viptv.app.player.unlessPassed
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.SourceCandidate

private const val DOWNLOAD_PLAYBACK_PREFIX = "download:"
private const val DOWNLOAD_GONE = "This download is no longer on this device."
internal const val EPISODE_PAGE_LIMIT = 128
internal const val EPISODE_PAGE_COUNT = 40
private const val REMOTE_CHECK_LIMIT = 3

val ApplicationController.downloads: Downloads? get() = downloadEngine

internal fun ApplicationController.serveDownloads() {
    val engine = downloadEngine ?: return
    engine.resolver = HostDownloadResolver(this)
    engine.subtitleFetcher = HostDownloadSubtitles(this)
    engine.segmentFetcher = RemoteDownloadSegments(this)
    engine.languages = { profile -> mutable.value.takeIf { it.selectedProfile == profile }?.preferences?.let { DownloadLanguages(it.preferences) } }
    engine.viewer = { mutable.value.currentProfile?.id ?: mutable.value.selectedProfile }
}

internal fun ApplicationController.startDownloads() {
    val engine = downloadEngine ?: return
    serveDownloads()
    scope.launch { mutable.map { it.currentProfile?.id ?: it.selectedProfile }.distinctUntilChanged().collect { engine.viewerChanged() } }
    scope.launch { mutable.map { downloadOwners(it.profiles, it.profileManagement, it.localMode) }.distinctUntilChanged().collect(engine::know) }
    scope.launch { watchDownloadLimits() }
    scope.launch { mutable.map { it.selectedProfile to it.preferences?.preferences }.distinctUntilChanged().collect { engine.wakeUp() } }
    scope.launch {
        mutable.collect { state ->
            val items = engine.items.value
            if (state.downloads != items || connectivityChanged(state)) updateConnectivity { it.copy(downloads = items) }
            confirmServer(engine, state)
            val downloaded = downloadedSourcesFor(engine, state)
            val downloadable = downloadableSourcesFor(state)
            if (state.downloadedSources != downloaded || state.downloadableSources != downloadable)
                updateState { it.copy(downloadedSources = downloadedSourcesFor(engine, it), downloadableSources = downloadableSourcesFor(it)) }
        }
    }
    scope.launch { watchStreamedSources() }
    scope.launch { engine.items.collect { items -> updateState { it.copy(downloads = items) } } }
    scope.launch {
        mutable.map { it.lastProfileRecord }.distinctUntilChanged().filterNotNull().collect { saveLastProfile(it) }
    }
    scope.launch {
        var applied: Pair<DownloadNetwork, Boolean>? = null
        combine(engine.network, engine.validated) { network, validated -> network to validated }.distinctUntilChanged().collect {
            while (true) {
                val network = engine.network.value
                val validated = engine.validated.value
                if (applied == network to validated) break
                applied = network to validated
                val answered = engine.answerGivenIn(network, validated)
                if (!answered) engine.serverReachable(false)
                updateConnectivity()
                if (network == DownloadNetwork.None) {
                    engine.network.first { it != DownloadNetwork.None }
                    continue
                }
                if (!answered && (!validated || mutable.value.backendUnreachableSince != null)) checkServer()
                if (offlineStart || startupRetryJob?.isActive == true) reconnectWake.trySend(Unit)
                syncOfflineProgress()
                break
            }
        }
    }
    scope.launch {
        engine.serverAnswerChanges.collect {
            updateConnectivity()
            if (engine.serverAnswered.value) syncOfflineProgress()
        }
    }
    scope.launch {
        mutable.map { it.selectedProfile }.distinctUntilChanged().collect {
            engine.wakeUp()
            syncOfflineProgress()
        }
    }
}

private fun downloadOwners(profiles: List<Profile>, management: ProfileManagement?, onDevice: Boolean): Map<String, DownloadOwner> =
    profiles.associate { profile ->
        profile.id to DownloadOwner(profile.name, if (onDevice) false else management?.profiles?.find { it.id == profile.id }?.kids)
    }

internal fun ApplicationController.openDownloads(server: ServerIdentity, value: Bootstrap) {
    downloadEngine?.open(server, downloadOwners(value.profiles, value.profileManagement, onDevice = local != null))
}

internal fun ApplicationController.downloadServer(): RemoteConnection? =
    connection?.takeIf { downloadEngine?.serves(it.server) == true }

private fun ApplicationController.confirmServer(engine: DownloadEngine, state: ApplicationState) {
    if (engine.network.value == DownloadNetwork.None || engine.validated.value || engine.serverAnswered.value) return
    if (state.backendUnreachableSince != null || serverCheck?.isActive == true) return
    checkServer()
}

internal fun ApplicationController.checkServer() {
    val remote = connection ?: return
    serverCheck?.cancel()
    serverCheck = scope.launch { remote.probeHealth(healthProbeTimeoutMillis) }
}

internal fun ApplicationController.networkMissing(): Boolean = downloadEngine?.network?.value == DownloadNetwork.None

internal suspend fun ApplicationController.offlineViewer(): Profile? {
    val engine = downloadEngine ?: return null
    return try {
        val saved = sessionStore.savedConnection() as? SavedConnection.Remote ?: return null
        savedServer = saved.session.origin
        engine.open(ServerIdentity.of(saved.session.origin))
        readLastProfile()?.takeIf { engine.holdsDownloads(it.id) }
    } catch (error: CancellationException) { throw error }
    catch (_: Exception) { null }
}

fun ApplicationController.downloadTitle(card: Card, source: SourceCandidate? = null) {
    val profile = mutable.value.selectedProfile ?: return
    enqueueDownloads(listOf(DownloadRequest(profile, card, seriesTitleFor(card), source = source)))
}

fun ApplicationController.chooseDownloadSource(card: Card) = chooseSource(card, startPlayback = false, forDownload = true)

fun ApplicationController.changeDownloadSource(id: String) {
    val record = downloadEngine?.record(id) ?: return
    chooseDownloadSource(record.card)
}

fun ApplicationController.downloadSeason(series: Card, season: Long, source: SourceCandidate? = null) =
    downloadEpisodes(series, source) { episodes -> episodes.filter { it.identity.episode?.season == season } }

fun ApplicationController.downloadNext(series: Card, count: Int, source: SourceCandidate? = null) =
    downloadEpisodes(series, source) { episodes ->
        val regular = episodes.filter { (it.identity.episode?.season ?: 1L) != 0L }
        val lastWatched = regular.indexOfLast { it.isFinished() }
        regular.drop(lastWatched + 1).take(count)
    }

fun ApplicationController.downloadSeries(series: Card, source: SourceCandidate? = null) =
    downloadEpisodes(series, source) { episodes -> episodes.filter { (it.identity.episode?.season ?: 1L) != 0L } }

internal fun ApplicationState.downloadedSourceItems(): Map<String, DownloadItem> =
    downloadedSources.mapNotNull { (source, id) -> downloads.firstOrNull { it.id == id }?.let { source to it } }.toMap()

private fun downloadedSourcesFor(engine: DownloadEngine, state: ApplicationState): Map<String, String> {
    val title = state.sourceTitle ?: return emptyMap()
    val profile = state.selectedProfile ?: return emptyMap()
    if (state.sources.isEmpty()) return emptyMap()
    val records = listOfNotNull(engine.recordOf(profile, title), state.pickerDownload?.let(engine::record)).distinctBy { it.id }
    val local = records.filter { it.state == DownloadState.Completed }.mapNotNull { record ->
        state.sources.firstOrNull { it.id == record.localSource().id }?.let { it.id to record.id }
    }
    return downloadedSourceIds(records, state.sources) + local
}

internal fun ApplicationController.offerDownload(id: String, startOver: Boolean) {
    val record = downloadEngine?.record(id)?.takeIf { it.state == DownloadState.Completed } ?: return
    sourcesManualSelection = true
    updateState { it.copy(screen = Screen.Sources, pendingAction = null).withSourceList(record.card, rows = withPickerDownload(it.sources, id)).copy(pickerDownload = id) }
    if (downloadGraceJob?.isActive == true) return
    downloadGraceJob = scope.launch {
        delay(bestMatchGraceMillis)
        val now = mutable.value
        if (now.screen != Screen.Sources || now.pickerDownload != record.id || now.sourcesForDownload || now.openingSource != null || sourcesScrolled) return@launch
        downloadGraceJob = null
        playDownload(id, startOver)
    }
}

internal fun ApplicationController.withPickerDownload(rows: List<SourceCandidate>, id: String?): List<SourceCandidate> {
    val record = id?.let { downloadEngine?.record(it) }?.takeIf { it.state == DownloadState.Completed } ?: return rows
    val row = record.localSource()
    return if (rows.any { it.id == row.id } || downloadedSourceIds(listOf(record), rows).isNotEmpty()) rows else listOf(row) + rows
}

private fun ApplicationController.downloadBlock(source: SourceCandidate, state: ApplicationState): String? {
    val unsupported = state.selectedProfile?.let { downloadHost(it) }?.unsupported ?: DOWNLOAD_NEEDS_CONVERSION
    return downloadBlockReason(source, unsupported) ?: unsupported.takeIf { source.id in state.streamedSources }
}

private fun ApplicationController.downloadableSourcesFor(state: ApplicationState): Map<String, String?> =
    if (state.sourcesForDownload) state.sources.associate { it.id to downloadBlock(it, state) } else emptyMap()

private suspend fun ApplicationController.watchStreamedSources() {
    val checked = mutableMapOf<String, Boolean>()
    mutable.map { state -> if (state.sourcesForDownload && state.localMode) state.sources else emptyList() }.distinctUntilChanged().collectLatest { sources ->
        val device = local ?: return@collectLatest
        checked.keys.retainAll(sources.mapTo(mutableSetOf()) { it.id })
        sources.filter { it.id !in checked && it.delivery != "torrent" }.forEach { source ->
            checked[source.id] = try { device.downloadSource(source.id).onlyStreams() }
                catch (error: CancellationException) { throw error }
                catch (_: Exception) { false }
        }
        val streamed = checked.filterValues { it }.keys.toSet()
        updateState { it.copy(streamedSources = streamed) }
    }
}

internal fun ApplicationController.pickerDownloadFor(card: Card, current: String?): String? {
    val record = current?.let { downloadEngine?.record(it) } ?: return null
    return current.takeIf { sameTitle(record.card, card) }
}

internal fun ApplicationController.cancelDownloadGrace() {
    downloadGraceJob?.cancel(); downloadGraceJob = null
}

internal fun ApplicationController.completedDownloadFor(card: Card): String? {
    val engine = downloadEngine ?: return null
    val profile = mutable.value.selectedProfile ?: mutable.value.playback?.profileId ?: return null
    return engine.recordOf(profile, card)?.takeIf { it.state == DownloadState.Completed }?.id
}

internal fun ApplicationController.pickDownloadSource(source: SourceCandidate) {
    val engine = downloadEngine ?: return
    val state = mutable.value
    val card = state.sourceTitle ?: return
    val profile = state.selectedProfile ?: return
    downloadBlock(source, state)?.let { reason -> updateState { it.copy(notice = AppNotice(reason)) }; return }
    val saved = state.downloadedSources[source.id]
    if (saved != null && engine.record(saved)?.incomplete != true) return
    val existing = engine.recordOf(profile, card)
    when {
        saved != null -> engine.downloadAgain(saved)
        existing != null -> engine.replaceSource(existing.id, source)
        else -> downloadTitle(card, source)
    }
    backSources()
}

internal fun ApplicationController.playLocalCopy(source: SourceCandidate, pausedAfterOpen: Boolean = false): Boolean {
    val id = mutable.value.downloadedSources[source.id] ?: return false
    if (downloadEngine?.record(id)?.state != DownloadState.Completed) return false
    playDownload(id, if (takeRestart()) 0L else null, pausedAfterOpen)
    return true
}

fun ApplicationController.downloadOpened(id: String) { downloadEngine?.probeIfMissing(id) }

fun ApplicationController.playDownload(id: String) = playDownload(id, startOver = false)

internal fun ApplicationController.playDownload(id: String, startOver: Boolean) = playDownload(id, if (startOver) 0L else null)

internal fun ApplicationController.playDownload(id: String, positionMillis: Long?, pausedAfterOpen: Boolean = false) {
    val record = downloadEngine?.record(id)?.takeIf { it.state == DownloadState.Completed } ?: return
    val source = record.localSource()
    val before = mutable.value
    cancelSeekReopen()
    job?.cancel()
    clearBestMatchSession()
    if (before.playback != null) saveLeavingProgress()
    releasePlaybackSession()
    downloadWatchNoted = null
    offlineLanding = false
    val keptDetail = before.detail?.takeIf { !before.detailShell && it.ownsCard(record.card) }
    updateState { it.copy(sourceTitle = record.card, detail = keptDetail, playingSource = source, screen = Screen.Player, presentation = null,
        error = null, playbackFailure = null, playerNotice = null, pendingAction = null, navForward = emptyList(), detailReturnScreen = before.flowOrigin(),
        sourcesStartOver = false) }
    openSource(source, forceGateway = false, positionMillis = positionMillis, pausedAfterOpen = pausedAfterOpen, localCopy = id)
}

internal fun DownloadRecord.localSource(): SourceCandidate = source ?: SourceCandidate(id, "download", card.title)

internal fun ApplicationController.serverOffline(state: ApplicationState = mutable.value): Boolean {
    val engine = downloadEngine ?: return false
    if (local != null && connection == null) return !localCatalogOnline()
    return !engine.online || offlineStart || state.backendUnreachableSince != null
}

internal fun ApplicationController.downloadsOnline(): Boolean = connection != null && !serverOffline()

internal fun ApplicationController.localCatalogOnline(): Boolean {
    if (local == null || connection != null) return false
    val engine = downloadEngine ?: return true
    return engine.network.value != DownloadNetwork.None
}

internal fun ApplicationController.catalogOnline(): Boolean =
    if (local != null && connection == null) localCatalogOnline() else downloadsOnline()

internal fun ApplicationController.offlineWithoutCopy(): Boolean {
    if (!serverOffline()) return false
    showNotice(OFFLINE_ACTION_REASON)
    return true
}

internal suspend fun ApplicationController.openDownload(id: String, profile: String, positionMillis: Long?, markPlaying: Boolean = true): PlaybackInput {
    val engine = requireNotNull(downloadEngine)
    val record = engine.record(id)?.takeIf { it.state == DownloadState.Completed && it.profileId == profile } ?: throw LocalFailure(DOWNLOAD_GONE)
    engine.probeIfMissing(id)
    val resume = positionMillis ?: localResume(record, profile)
    if (markPlaying) engine.playing(id)
    val path = engine.localFile(id) ?: run { if (markPlaying) engine.playing(null); throw LocalFailure(DOWNLOAD_GONE) }
    val opened = engine.record(id) ?: record
    val input = PlaybackInput("$DOWNLOAD_PLAYBACK_PREFIX${kotlin.uuid.Uuid.random()}:$id", "file://$path", positionMillis = resume, profileId = profile,
        durationMillis = record.durationMillis, mimeType = opened.mimeType)
    input.updateProviderSubtitles(opened.subtitles.map { it.candidate() })
    return input
}

private const val ACCOUNT_PLACE_TIMEOUT_MILLIS = 5_000L

private suspend fun ApplicationController.localResume(record: DownloadRecord, profile: String): Long {
    val engine = requireNotNull(downloadEngine)
    val askedAt = clockMillis()
    val account = accountPlace(record, profile)
    val stored = engine.record(record.id) ?: record
    if (account != null && !stored.outlasts(account)) { engine.adoptPlace(record.id, account, askedAt); return account.positionMillis }
    val unsent = unsentProgress(profile, record.card)
    if (unsent != null && unsent.atMillis >= stored.positionAtMillis)
        return resumeMillis(playbackProgressState(unsent.positionMillis, unsent.durationMillis ?: stored.durationMillis.unlessPassed(unsent.positionMillis), ended = unsent.ended))
    val saved = resumeMillis(playbackProgressState(stored.positionMillis, stored.durationMillis, watched = stored.watchedAtMillis != null))
    if (unsent != null) return saved
    val shown = mutable.value.shownPlace(record.card, stored.durationMillis ?: record.card.runtimeMillis) ?: return saved
    return if (missedLanding(shown, saved, null) || missedLanding(saved, shown, null)) shown else saved
}

private fun resumeMillis(state: PlaybackProgressState): Long = (state as? PlaybackProgressState.Resume)?.positionMillis ?: 0L

private fun ApplicationController.unsentProgress(profile: String, card: Card): OfflineProgress? =
    downloadEngine?.pendingProgress()?.filter { it.profileId == profile && sameLookupIdentity(it.card.identity, card.identity) }?.maxByOrNull { it.atMillis }

private suspend fun ApplicationController.accountPlace(record: DownloadRecord, profile: String): SavedPlace? {
    val remote = connection?.takeIf { downloadsOnline() } ?: return null
    return try {
        withTimeoutOrNull(ACCOUNT_PLACE_TIMEOUT_MILLIS) {
            sendUnsentProgress(profile, record.card)
            if (unsentProgress(profile, record.card) == null) remote.savedPlace(record.card) else null
        }
    } catch (_: TimeoutCancellationException) { null }
    catch (error: CancellationException) { throw error }
    catch (_: Exception) { null }
}

private suspend fun ApplicationController.sendUnsentProgress(profile: String, card: Card) {
    val engine = downloadEngine ?: return
    val remote = downloadServer() ?: return
    progressGate.withLock {
        engine.pendingProgress().filter { it.profileId == profile && sameLookupIdentity(it.card.identity, card.identity) }
            .sortedBy { it.atMillis }.forEach { sendQueuedProgress(remote, engine, it) }
    }
}

internal fun ApplicationState.shownPlace(card: Card, durationMillis: Long?): Long? {
    val length = durationMillis?.takeIf { it > 0 } ?: return null
    val continuing = continueWatching?.takeIf { it.profile == selectedProfile }?.cards.orEmpty() +
        home?.rows.orEmpty().filter { it.id == org.viptv.app.features.home.CONTINUE_ROW }.flatMap { it.cards }
    val opened = detail?.takeIf { it.ownsCard(card) }?.let { it.episodes + it.item }.orEmpty()
    val fraction = (continuing + opened).filter { sameContinuingCard(it, card) }.firstNotNullOfOrNull { it.resumableFraction() } ?: return null
    return (fraction * length).toLong()
}

internal fun ApplicationController.storedSkipTimes(downloadId: String): List<TvSkipRange> =
    downloadEngine?.record(downloadId)?.segments.orEmpty().mapNotNull { it.skipRange() }

internal suspend fun ApplicationController.downloadSkipTimes(downloadId: String, card: Card): List<TvSkipRange> {
    val fetched = requireNotNull(connection).titleSegments(card)
    downloadEngine?.storeSegments(downloadId, fetched.map { it.downloadSegment() })
    return fetched
}

internal fun ApplicationController.downloadSubtitleHost(profile: String?): DownloadHost? {
    val state = mutable.value
    if (profile == null || (state.selectedProfile ?: state.playback?.profileId) != profile) return null
    connection?.let { remote -> return ServerDownloads(remote, profile).takeIf { downloadsOnline() } }
    local?.let { device -> return DeviceDownloads(device, profile).takeIf { localCatalogOnline() } }
    return offeredPlayback?.takeIf { it.profile == profile && downloadEngine?.online == true }?.let { ServerDownloads(it.remote, profile) }
}

internal suspend fun ApplicationController.downloadSubtitleContent(input: PlaybackInput, card: Card, subtitleId: String): ByteArray {
    val id = requireNotNull(input.downloadId())
    downloadEngine?.subtitleBytes(id, subtitleId)?.let { return it }
    val host = downloadSubtitleHost(input.profileId) ?: return ByteArray(0)
    val content = host.subtitleFile(subtitleId)
    if (host != downloadSubtitleHost(input.profileId)) return ByteArray(0)
    storeDownloadSubtitle(input, card, subtitleId, content)
    return content
}

internal fun ApplicationController.downloadedNextEpisode(profile: String, card: Card, follows: (Card, Card) -> Boolean = ::validNextEpisode): Card? =
    downloadEngine?.records().orEmpty()
        .filter { it.state == DownloadState.Completed && it.profileId == profile && follows(card, it.card) }
        .map { it.card }
        .minWithOrNull(compareBy<Card>({ it.identity.episode?.seasonNumber() ?: 1L }, { it.identity.episode?.episode ?: 0L }))

internal fun ApplicationState.downloadedEpisodes(card: Card?): List<Card> {
    val parent = card?.parent_identity ?: return emptyList()
    val profile = selectedProfile ?: playback?.profileId ?: return emptyList()
    return downloads.filter { it.state == DownloadState.Completed && it.profileId == profile && it.card.parent_identity == parent }.map { it.card }
}

internal fun ApplicationController.streamInsteadOfDownload(origin: PlaybackFailureOrigin, input: PlaybackInput?, requestedMillis: Long? = null): Boolean {
    if (!catalogOnline()) return false
    val state = mutable.value
    val card = state.sourceTitle ?: return false
    val profile = state.selectedProfile ?: return false
    val position = requestedMillis ?: input?.let { placeToReopen() ?: it.positionMillis }
    if (input != null && !completionSeen) saveProgress(false)
    val cause = origin.downloadFailure
    val looking = BestMatchFallback(cause.reason, null, FALLBACK_STEP_STREAM).takeIf { origin == PlaybackFailureOrigin.DownloadIncomplete }
    updateState { it.copy(playbackFailure = cause, paused = it.paused || input != null, fallbackNotice = looking ?: it.fallbackNotice) }
    val remote = connection
    val device = local
    fallbackJob?.cancel()
    fallbackJob = scope.launch {
        val shown = looking?.let { launch { delay(bestMatchNoticeMillis) } }
        val context = rankingContext(profile, card)
        val prepared = try { withTimeoutOrNull(NEXT_EPISODE_PREPARE_TIMEOUT_MILLIS) { nextSourcePreparer.prepare(remote, device, profile, card, null, context) } }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { null }
        if (prepared == null) { updateState { if (it.fallbackNotice === looking) it.copy(fallbackNotice = null) else it }; return@launch }
        if (mutable.value.viewerMovedOn(profile, card)) return@launch
        val ranked = prepared.ranked
        val automatic = ranked.automaticIds?.toSet()
        val notice = looking?.copy(next = prepared.source) ?: BestMatchFallback(cause.reason, prepared.source)
        updateState { it.withSourceList(card, ranked.rows, ranked.groups).copy(fallbackNotice = notice,
            bestMatch = BestMatchSession(ranked.rows.filter { row -> automatic == null || row.id in automatic }, tried = listOf(prepared.source.id),
                playingId = prepared.source.id, fromDownload = true)) }
        shown?.join() ?: delay(bestMatchNoticeMillis)
        if (mutable.value.fallbackNotice != notice) return@launch
        updateState { it.copy(fallbackNotice = null) }
        openSource(prepared.source, forceGateway = false, positionMillis = position, pausedAfterOpen = pausedByViewer())
    }
    return true
}

internal fun ApplicationController.downloadCutShort(endMillis: Long) {
    val input = mutable.value.playback ?: return
    val place = input.place.cutAt(endMillis)
    sourceChoice = SourceChoice.None
    input.downloadId()?.let { downloadEngine?.cutAt(it, endMillis) }
    if (place == endMillis) lastProgress = PlayerFact.Progress(endMillis, lastProgress?.durationMillis)
    val origin = PlaybackFailureOrigin.DownloadIncomplete
    if (!declarePlaybackFailure(origin, input, operation = "download_incomplete") || streamInsteadOfDownload(origin, input, place)) return
    if (!completionSeen) saveProgress(false)
    updateState { it.copy(playbackFailure = origin.failure, paused = true) }
}

internal fun ApplicationController.incompleteDescription(state: ApplicationState): String? {
    if (state.playbackFailure != PlaybackFailure.DownloadIncomplete) return null
    val end = state.playback?.downloadId()?.let { downloadEngine?.record(it) }?.endsAtMillis ?: return null
    return incompleteDescription(end, offline = !catalogOnline())
}

private fun TvSkipRange.downloadSegment() = DownloadSegment(kind.name.lowercase(), startMillis, endMillis, mixed, openEnded)

private fun DownloadSegment.skipRange(): TvSkipRange? {
    val kind = TvSkipKind.entries.firstOrNull { it.name.lowercase() == kind } ?: return null
    return TvSkipRange(startMillis, endMillis, kind, mixed, openEnded).takeIf { endMillis > startMillis }
}

internal fun PlaybackInput.downloadId(): String? =
    id.takeIf { it.startsWith(DOWNLOAD_PLAYBACK_PREFIX) }?.removePrefix(DOWNLOAD_PLAYBACK_PREFIX)?.substringAfter(':')

internal fun ApplicationController.endDownloadPlayback(input: PlaybackInput?) {
    val engine = downloadEngine ?: return
    val id = input?.downloadId() ?: return
    scope.launch { if (engine.playingId == id) engine.playing(null) }
}

internal fun ApplicationController.storeDownloadSubtitle(input: PlaybackInput, card: Card, subtitleId: String, content: ByteArray) {
    val engine = downloadEngine ?: return
    val profile = input.profileId ?: return
    val record = engine.recordOf(profile, card) ?: return
    val subtitle = input.providerSubtitles.value.firstOrNull { it.id == subtitleId } ?: return
    if (content.isNotEmpty()) engine.storeSubtitle(record.id, subtitle, content)
}

internal fun ApplicationController.saveDownloadProgress(input: PlaybackInput, completed: Boolean): Job? {
    val id = input.downloadId() ?: return null
    val engine = downloadEngine ?: return null
    val record = engine.record(id) ?: return null
    val snapshot = savableProgress() ?: return null
    val duration = snapshot.durationOr(record.durationMillis, input)
    val position = if (completed && duration != null) duration else snapshot.positionMillis
    if (position <= 0) return null
    val watched = playbackProgressState(position, duration, ended = completed) is PlaybackProgressState.Finished
    if (!watched && input.length.finishedTooEarly) showUnfinished(record.profileId, record.card, position)
    engine.played(id, position, duration, watched, progressEventAtMillis())
    if (watched || engine.record(id)?.watchedAtMillis == null) {
        val queuedWhen = if (local != null) epochMillis() else 0L
        engine.queueProgress(OfflineProgress(record.profileId, record.card, position, duration, ended = watched, atMillis = progressEventAtMillis(),
            report = input.finishReport, queuedAtMillis = queuedWhen))
    }
    progressSavedAt = freshness.time.markNow()
    if (watched) noteWatched(input, record.profileId, record.card)
    return scope.launch { syncOfflineProgress() }.also { progressJob = it }
}

internal fun ApplicationController.noteStreamedProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?, completed: Boolean) {
    val engine = downloadEngine ?: return
    val profile = input.profileId ?: return
    val record = engine.recordOf(profile, card)
    val duration = durationMillis ?: record?.durationMillis.unlessPassed(positionMillis, input.length)
    val watched = playbackProgressState(positionMillis, duration, ended = completed) is PlaybackProgressState.Finished
    record?.let {
        val whole = it.state == DownloadState.Completed
        engine.played(it.id, if (watched && !whole) 0 else positionMillis, duration, watched && whole, progressEventAtMillis())
    }
    if (watched) noteWatched(input, profile, card)
}

private fun ApplicationController.noteWatched(input: PlaybackInput, profile: String, card: Card) {
    if (downloadWatchNoted === input) return
    downloadWatchNoted = input
    val engine = downloadEngine ?: return
    val keep = engine.settings.value.keepNextEpisodes
    if (keep <= 0 || card.identity.episode == null || card.parent_identity == null) return
    val series = seriesCardFor(card)
    scope.launch {
        val episodes = try { seriesEpisodes(series) } catch (error: CancellationException) { throw error } catch (_: Exception) { return@launch }
        if (mutable.value.selectedProfile != profile) return@launch
        val index = anchorIndex(episodes, card)
        if (index < 0) return@launch
        val currentKeep = engine.settings.value.keepNextEpisodes
        if (currentKeep <= 0) { engine.forgetPendingNext(profile, series); return@launch }
        val now = clockMillis()
        val anchor = lastFinishedIndex(episodes, index)
        val anchorCard = if (anchor == index) card else episodes[anchor]
        val candidates = airedWindowCandidates(episodes, anchor, now)
        val window = candidates.take(currentKeep)
        val downloaded = downloadedEpisodeKeys(profile)
        val toQueue = window.filter { cardLookupKey(it) !in downloaded }
        if (toQueue.isNotEmpty()) engine.enqueue(toQueue.map { DownloadRequest(profile, it, series.title, smart = true) })
        val upcoming = upcomingAirTime(episodes, anchor, now)
        if (candidates.size < currentKeep && upcoming != null) {
            engine.rememberPendingNext(PendingNext(profile, series, series.title, anchorCard, upcoming.second, storedAtMillis = now))
        } else engine.forgetPendingNext(profile, series)
    }
}

internal suspend fun ApplicationController.queueDueNextEpisodes(owner: QuietOwner) {
    val engine = downloadEngine ?: return
    val keep = engine.settings.value.keepNextEpisodes
    if (keep <= 0) { engine.forgetAllPendingNext(); return }
    val now = clockMillis()
    val due = engine.pendingNext().filter { it.profileId == owner.profile && it.airAtMillis <= now }.sortedBy { it.airAtMillis }
    for (entry in due) {
        if (!current(owner) || mutable.value.selectedProfile != entry.profileId) return
        if (!catalogOnline()) return
        val episodes = try { seriesEpisodes(entry.series) }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { continue }
        if (!current(owner) || mutable.value.selectedProfile != entry.profileId) return
        refreshDueNext(entry, episodes, keep)
    }
}

private fun ApplicationController.refreshDueNext(entry: PendingNext, episodes: List<Card>, keep: Int) {
    val engine = downloadEngine ?: return
    val storedAnchor = anchorIndex(episodes, entry.anchor)
    if (storedAnchor < 0) { engine.forgetPendingNext(entry.profileId, entry.series); return }
    val now = clockMillis()
    val anchor = lastFinishedIndex(episodes, storedAnchor)
    val anchorCard = if (anchor == storedAnchor) entry.anchor else episodes[anchor]
    val candidates = airedWindowCandidates(episodes, anchor, now)
    val window = candidates.take(keep)
    val downloaded = downloadedEpisodeKeys(entry.profileId)
    val toQueue = window.filter { card ->
        cardLookupKey(card) !in downloaded && card.airAtMillis()?.let { at -> at > entry.storedAtMillis } == true
    }
    if (toQueue.isNotEmpty()) engine.enqueue(toQueue.map { DownloadRequest(entry.profileId, it, entry.seriesTitle, smart = true) })
    val upcoming = upcomingAirTime(episodes, anchor, now)
    if (candidates.size < keep && upcoming != null) {
        engine.rememberPendingNext(entry.copy(anchor = anchorCard, airAtMillis = upcoming.second, storedAtMillis = now))
    } else engine.forgetPendingNext(entry.profileId, entry.series)
}

private fun regularEpisode(card: Card): Boolean = (card.identity.episode?.season ?: 1L) != 0L

private fun anchorIndex(episodes: List<Card>, anchor: Card): Int =
    episodes.indexOfFirst { cardLookupKey(it) == cardLookupKey(anchor) }
        .takeIf { it >= 0 } ?: episodes.indexOfFirst { sameEpisodeCoordinates(it, anchor) }

private fun lastFinishedIndex(episodes: List<Card>, start: Int): Int =
    episodes.indices.lastOrNull { it > start && episodes[it].isFinished() } ?: start

private fun airedWindowCandidates(episodes: List<Card>, anchorIndex: Int, now: Long): List<Card> {
    val aired = airedEpisodes(episodes, now).mapTo(mutableSetOf(), ::cardLookupKey)
    return episodes.drop(anchorIndex + 1)
        .filter { regularEpisode(it) && cardLookupKey(it) in aired && !it.isFinished() }
}

private fun upcomingAirTime(episodes: List<Card>, anchorIndex: Int, now: Long): Pair<Card, Long>? {
    val upcoming = episodes.drop(anchorIndex + 1)
        .firstOrNull { regularEpisode(it) && it.airAtMillis()?.let { at -> at > now } == true } ?: return null
    val at = upcoming.airAtMillis() ?: return null
    return upcoming to at
}

private fun ApplicationController.downloadedEpisodeKeys(profile: String): Set<String> =
    downloadEngine?.records().orEmpty().filter { it.profileId == profile }.mapTo(mutableSetOf()) { cardLookupKey(it.card) }

internal fun ApplicationController.deleteSeriesDownloads(items: List<DownloadItem>) {
    val engine = downloadEngine ?: return
    items.forEach { item ->
        engine.delete(item.id)
        engine.forgetPendingNext(item.profileId, item.card)
    }
}

internal fun ApplicationController.unsentFinishes(profile: String?): List<OfflineProgress> =
    downloadEngine?.pendingProgress().orEmpty().filter { it.profileId == profile }
        .groupBy { it.card.identity }.values.map { it.last() }.filter { it.finishes }.sortedBy { it.atMillis }

internal fun ApplicationController.withUnsentFinishes(state: ApplicationState): ApplicationState =
    unsentFinishes(state.selectedProfile).fold(state) { shown, finish -> shown.withReflectedProgress(finish.card, null, finished = true) }

internal suspend fun ApplicationController.syncOfflineProgress() {
    val engine = downloadEngine ?: return
    local?.let { return migrateLocalProgress(it, engine) }
    if (serverOffline()) return
    offlineProgressGate.withLock {
        val remote = downloadServer() ?: return
        val profile = mutable.value.selectedProfile ?: return
        for (pending in engine.pendingProgress().filter { it.profileId == profile }.sortedBy { it.atMillis }) {
            try { progressGate.withLock { if (pending in engine.pendingProgress()) sendQueuedProgress(remote, engine, pending) } }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { return }
        }
    }
}

private suspend fun ApplicationController.migrateLocalProgress(device: LocalConnection, engine: DownloadEngine) {
    var retry = false
    offlineProgressGate.withLock {
        if (!engine.onDevice()) return
        val pending = engine.pendingProgress().sortedBy { it.atMillis }
        if (pending.isEmpty()) return
        val histories = mutableMapOf<String, List<HistoryDisplay>?>()
        for (entry in pending) {
            if (entry !in engine.pendingProgress()) continue
            val profile = entry.profileId
            val history = histories.getOrPut(profile) {
                try { device.history(profile) } catch (error: CancellationException) { throw error } catch (_: Exception) { null }
            }
            if (history == null) { retry = true; continue }
            val latest = history.filter { sameLookupIdentity(it.entry.card.identity, entry.card.identity) }.maxByOrNull { it.entry.updated_at_millis }
            val observed = maxOf(entry.atMillis, entry.queuedAtMillis)
            if (latest != null && latest.entry.updated_at_millis > observed) {
                engine.settleProgress(entry)
                continue
            }
            val duration = entry.durationMillis?.takeIf { it > 0 } ?: entry.positionMillis.takeIf { entry.finishes }
            val position = if (entry.finishes && duration != null) duration else entry.positionMillis
            if (position <= 0) {
                engine.settleProgress(entry)
                continue
            }
            try {
                val revision = try { device.profileConfiguration(profile)?.scope?.revision } catch (error: CancellationException) { throw error } catch (_: Exception) { null } ?: 0L
                device.recordProgress(PlaybackInput("offline", "", profileId = profile, revision = revision), entry.card, position, duration)
                engine.settleProgress(entry)
                if (profile == mutable.value.selectedProfile) reflectSavedProgress(entry.card, position, duration, entry.finishes)
            } catch (error: CancellationException) { throw error } catch (_: Exception) { retry = true }
        }
    }
    if (retry) scheduleLocalProgressRetry()
}

private fun ApplicationController.scheduleLocalProgressRetry() {
    if (localProgressRetryJob?.isActive == true) return
    localProgressRetryJob = scope.launch {
        for (pause in progressRetryDelays) {
            delay(pause)
            val device = local ?: return@launch
            val engine = downloadEngine ?: return@launch
            if (!freshness.active() || !engine.onDevice() || engine.pendingProgress().isEmpty()) return@launch
            migrateLocalProgress(device, engine)
            if (engine.pendingProgress().isEmpty()) return@launch
        }
    }
}

internal suspend fun ApplicationController.sendProgressQueuedBefore(write: ProgressWrite, remote: RemoteConnection) {
    val engine = downloadEngine ?: return
    val profile = write.input.profileId ?: return
    engine.pendingProgress(profile, write.card.identity).filter { it.atMillis < write.atMillis }.forEach { sendQueuedProgress(remote, engine, it) }
}

private suspend fun ApplicationController.sendQueuedProgress(remote: RemoteConnection, engine: DownloadEngine, pending: OfflineProgress) {
    try {
        (pending.report ?: FinishReport()).send(pending.ended) {
            remote.recordProgress(PlaybackInput("offline", "", profileId = pending.profileId), pending.card,
                pending.positionMillis, pending.durationMillis, ended = pending.ended, eventAtMillis = pending.atMillis)
        }
        if (pending.report != null) progressWritten = SentProgress(pending.profileId, cardLookupKey(pending.card), pending.positionMillis)
    } catch (error: RemoteFailure) {
        if (error.transientFailure() || error.updateRequired || error.status in setOf(401, 408, 429)) throw error
    }
    engine.settleProgress(pending)
}

private fun ApplicationController.enqueueDownloads(requests: List<DownloadRequest>) {
    val engine = downloadEngine ?: return
    if (requests.isEmpty()) return
    val ids = engine.enqueue(requests)
    updateState { it.copy(downloads = engine.items.value) }
    val started = requests.zip(ids).filter { (request, _) -> requests.size == 1 || request.card.isResuming() }
    scope.launch { started.forEach { (request, id) -> rememberAccountPlace(id, request.profileId) } }
}

private suspend fun ApplicationController.rememberAccountPlace(id: String, profile: String) {
    val engine = downloadEngine ?: return
    val record = engine.record(id)?.takeIf { it.positionAtMillis == 0L } ?: return
    val askedAt = clockMillis()
    accountPlace(record, profile)?.let { engine.adoptPlace(id, it, askedAt) }
}

private fun ApplicationController.downloadEpisodes(series: Card, release: SourceCandidate?, choose: (List<Card>) -> List<Card>) {
    val engine = downloadEngine ?: return
    val profile = mutable.value.selectedProfile ?: return
    val detail = mutable.value.detail?.takeIf { cardLookupKey(it.item) == cardLookupKey(series) }
    val known = detail?.let { choose(airedEpisodes(it.episodes, clockMillis())) }.orEmpty()
    if (known.isNotEmpty()) enqueueDownloads(known.map { DownloadRequest(profile, it, series.title, release = release) })
    scope.launch {
        val episodes = try { seriesEpisodes(series) }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            if (known.isEmpty()) updateState { it.copy(notice = AppNotice(failureMessage(error) ?: "Could not load the episodes to download.")) }
            return@launch
        }
        if (mutable.value.selectedProfile != profile) return@launch
        enqueueDownloads(choose(airedEpisodes(episodes, clockMillis())).map { DownloadRequest(profile, it, series.title, release = release) })
    }
}

internal suspend fun ApplicationController.seriesEpisodes(series: Card): List<Card> {
    val remote = connection
    val device = local
    val profile = requireNotNull(mutable.value.selectedProfile)
    val episodes = mutableListOf<Card>()
    var offset = 0
    repeat(EPISODE_PAGE_COUNT) {
        val page = device?.detailPage(profile, series, offset, EPISODE_PAGE_LIMIT)
            ?: requireNotNull(remote).detail(series, offset, EPISODE_PAGE_LIMIT)
        val total = page.seasons.sumOf { it.episode_count }
        episodes += page.episodes
        offset += page.episodes.size
        if (page.episodes.isEmpty() || offset >= total) return episodes.distinctBy(::cardLookupKey)
    }
    return episodes.distinctBy(::cardLookupKey)
}

private fun ApplicationController.seriesTitleFor(card: Card): String? {
    if (card.identity.episode == null) return null
    return mutable.value.detail?.item?.takeIf { item -> card.parent_identity?.let { sameLookupIdentity(item.identity, it) } == true }?.title
}

internal fun ApplicationController.seriesCardFor(card: Card): Card {
    val parent = requireNotNull(card.parent_identity)
    mutable.value.detail?.item?.takeIf { sameLookupIdentity(it.identity, parent) }?.let { return it }
    val title = downloadEngine?.recordOf(mutable.value.selectedProfile.orEmpty(), card)?.seriesTitle ?: card.title
    return Card(parent, provider_id = card.provider_id, title = title, badges = emptyList(), metadata_origin = card.metadata_origin)
}

internal class HostDownloadResolver(private val controller: ApplicationController) : DownloadResolver {
    override fun accepts(profileId: String): Boolean =
        controller.downloadHost(profileId) != null && controller.mutable.value.selectedProfile == profileId

    override suspend fun resolve(record: DownloadRecord, settings: DownloadSettings): DownloadResolution {
        val profile = record.profileId
        val host = controller.downloadHost(profile) ?: throw IllegalStateException("offline")
        val context = controller.rankingContext(profile, record.card)
        val sources = try { host.discoverSources(record.card, context) }
            catch (error: RemoteFailure) {
                if (error.refusesTitle) controller.downloadRefused(record)
                throw error
            }
        val ranked = host.rank(sources, context)
        val pinned = record.source?.takeIf { record.pinned }
        if (pinned != null) {
            val candidate = sameRelease(pinned, ranked.rows) ?: pinned
            downloadBlockReason(candidate, host.unsupported)?.let { throw DownloadUnavailable(it) }
            val delivery = try { host.admit(candidate) }
                catch (_: DownloadSourceUnsupported) { throw DownloadUnavailable(host.unsupported) }
            return DownloadResolution(candidate, delivery.url, delivery.headers, delivery.mimeType
                ?: org.viptv.app.player.playbackMimeType(candidate.presentation?.delivery_format), delivery.sizeBytes)
        }
        val languages = DownloadLanguages(controller.mutable.value.preferences?.preferences)
        val avoided = unfitInSeries(controller.downloadEngine?.records().orEmpty(), record)
        val failing = mutableListOf<DownloadResolution>()
        var listed: List<DownloadTrack>? = null
        for (candidate in downloadChoices(ranked, record, settings.maxQualityHeight, languages, avoided)) {
            if (failing.isNotEmpty() && record.unfit(candidate)) break
            val delivery = try { host.admit(candidate) } catch (_: DownloadSourceUnsupported) { continue }
            val found = DownloadResolution(candidate, delivery.url, delivery.headers, delivery.mimeType
                ?: org.viptv.app.player.playbackMimeType(candidate.presentation?.delivery_format), delivery.sizeBytes, failing.map { it.source })
            val settled = record.unfit(candidate) || record.copy(source = candidate).picked() || record.source?.let { sameRelease(it, listOf(candidate)) } != null
            if (settled || failing.size >= REMOTE_CHECK_LIMIT) return found
            val tracks = controller.downloadEngine?.remoteTracks(found) ?: return found
            if (languages.missing(tracks, subtitlesListed = true, candidate.subtitle_languages) == null) return found
            val addOn = listed ?: addOnSubtitles(host, record, candidate, settings).also { listed = it } ?: return found
            if (languages.missing(tracks + addOn, subtitlesListed = true, candidate.subtitle_languages) == null) return found
            controller.forgetStartedSource(profile, record.card, candidate)
            failing += found
        }
        val best = failing.firstOrNull()?.takeIf { record.replaces == null }
            ?: throw DownloadUnavailable("No source for this title can be downloaded to this device.")
        return DownloadResolution(best.source, best.url, best.headers, best.mimeType, best.sizeBytes, failing.drop(1).map { it.source })
    }

    private suspend fun addOnSubtitles(host: DownloadHost, record: DownloadRecord, source: SourceCandidate, settings: DownloadSettings): List<DownloadTrack>? {
        if (!settings.downloadSubtitles) return emptyList()
        val found = try { host.subtitles(record.card) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { return null }
        if (!found.answered && controller.downloadEngine?.waitedForSubtitles(record) != true) return null
        return downloadSubtitleChoice(found.candidates, controller.mutable.value.preferences?.preferences ?: ProfilePreferences(), source)
            .map { DownloadTrack("subtitle", it.language, it.label, embedded = false) }
    }

    override fun rejected(record: DownloadRecord) {
        record.source?.let { controller.forgetStartedSource(record.profileId, record.card, it) }
    }
}

internal class HostDownloadSubtitles(private val controller: ApplicationController) : DownloadSubtitleFetcher {
    override fun accepts(profileId: String): Boolean =
        controller.downloadHost(profileId) != null && controller.mutable.value.let { it.selectedProfile == profileId && it.preferences != null }

    override suspend fun fetch(record: DownloadRecord): FetchedSubtitles {
        val host = controller.downloadHost(record.profileId) ?: throw IllegalStateException("offline")
        val preferences = controller.mutable.value.preferences?.preferences ?: ProfilePreferences()
        val found = host.subtitles(record.card)
        var answered = found.answered
        val files = downloadSubtitleChoice(found.candidates, preferences, record.source)
            .filter { chosen -> record.subtitles.none { it.providerId == chosen.provider_id && it.language == chosen.language && it.label == chosen.label } }
            .mapNotNull { chosen ->
                try { chosen to host.subtitleFile(chosen.id) }
                catch (error: RemoteFailure) {
                    if (error.status == 401) throw error
                    answered = false
                    null
                }
                catch (_: LocalFailure) { answered = false; null }
            }
        return FetchedSubtitles(files, complete = answered || files.any { (chosen, _) -> !signsOnlySubtitle(chosen.label, forced = false) })
    }
}

internal class RemoteDownloadSegments(private val controller: ApplicationController) : DownloadSegmentFetcher {
    override fun accepts(profileId: String): Boolean =
        controller.downloadServer() != null && controller.mutable.value.selectedProfile == profileId

    override suspend fun fetch(record: DownloadRecord): List<DownloadSegment> {
        val remote = controller.connection ?: throw IllegalStateException("offline")
        return remote.titleSegments(record.card).map { it.downloadSegment() }
    }
}
