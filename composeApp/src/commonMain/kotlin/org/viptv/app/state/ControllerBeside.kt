package org.viptv.app.state

import kotlinx.coroutines.*

private const val RETIRE_MILLIS = 120_000L

internal fun ApplicationController.beside(scope: CoroutineScope): ApplicationController {
    val playing = this
    val browsing = ApplicationController(scope, sessionStore, playbackDiagnostics, localFactory, remoteFactory, freshness, backend, bestMatchNoticeMillis,
        startDeadlineMillis, liveDirectStartMillis, searchStreamTimeoutMillis, startupRetryDelays, offlineStartMillis, healthProbeTimeoutMillis,
        signOutTimeoutMillis, reconnectDelays, progressRetryDelays, seekReopenSettleMillis, seekCapacityRetryDelays, launchOrigin, downloadEngine,
        passwordSaver, playbackPlatform, seed = mutable.value.withoutPlayer())
    browsing.takeSession(playing)
    browsing.clockMillis = clockMillis
    browsing.capability = capability
    browsing.leaseOpener = leaseOpener
    browsing.browserOpen = browserOpen
    browsing.nextSourcePreparer = nextSourcePreparer
    browsing.nextEpisodeDeliveryPreparer = nextEpisodeDeliveryPreparer
    browsing.playbackFailureReporter = playbackFailureReporter
    browsing.crashReportChecked = crashReportChecked
    browsing.fillerCache += fillerCache
    browsing.rememberedNavigation = rememberedNavigation
    browsing.rememberedNavigationProfile = rememberedNavigationProfile
    browsing.endPlaybackBeside = { playing.endPlayback() }
    browsedBeside = browsing
    reconnectJob?.cancel(); reconnectJob = null
    freshnessWatcher?.cancel(); freshnessWatcher = null
    if (browsing.offlineStart) browsing.reconnect()
    return browsing
}

internal fun ApplicationController.takeBack(browsing: ApplicationController) {
    browsing.endPlaybackBeside = null
    browsedBeside = null
    browsing.reconnectJob?.cancel(); browsing.reconnectJob = null
    browsing.freshnessWatcher?.cancel(); browsing.freshnessWatcher = null
    takeSession(browsing)
    serveDownloads()
    val now = browsing.mutable.value
    updateState { it.withSessionOf(now) }
    if (offlineStart) reconnect()
}

private fun ApplicationController.takeSession(from: ApplicationController) {
    local = from.local
    connection = from.connection
    updateServer = from.updateServer
    savedServer = from.savedServer
    localPersistenceWarning = from.localPersistenceWarning
    kidsLast.value = from.kidsLast.value
    startupDatabase = from.startupDatabase
    sourceMemory = from.sourceMemory
    seriesMemory = from.seriesMemory
    preferenceConfirmed = from.preferenceConfirmed
    offlineStart = from.offlineStart
    offlineLanding = from.offlineLanding
}

internal fun ApplicationController.endPlayback(): Job? {
    if (mutable.value.let { it.playback == null && it.screen != Screen.Player }) return progressJob?.takeIf { it.isActive }
    updateState { it.withoutPickerReturn() }
    subtitlePicks.end()
    speedPick.end()
    val endings = leavePlayer()
    return scope.launch(start = CoroutineStart.UNDISPATCHED) { withContext(NonCancellable) { endings.joinAll() } }
}

internal fun ApplicationController.playbackEndedBeside(live: Boolean) {
    endPlaybackBeside = null
    afterPlayback(live)
}

internal fun ApplicationController.retire(): Job {
    browsedBeside = null
    endPlaybackBeside = null
    reconnectJob?.cancel(); reconnectJob = null
    return scope.launch {
        withTimeoutOrNull(RETIRE_MILLIS) {
            while (true) {
                val writes = writesInFlight().filter { it.isActive }.ifEmpty { break }
                writes.joinAll()
            }
        }
        scope.cancel()
    }
}

private fun ApplicationController.writesInFlight(): List<Job> = mutationJobs.values + listOfNotNull(progressJob, progressRetryJob, localProgressRetryJob,
    preferenceWorker, addonOperation, job)

internal fun ApplicationState.withoutPlayer(): ApplicationState {
    val shown = withoutPickerReturn()
    val page = shown.playerExit()
    return shown.copy(
        screen = page, starting = false, busy = false, error = null, errorCode = null,
        mutations = PendingMutations(), notice = null, playerNotice = null, waitNotice = null, audioNotice = null, fallbackNotice = null,
        homeRowBusy = emptySet(), liveGuideLoading = false, detailLoadingOffset = null, settingsReturnsToPlayer = false,
        detail = shown.detail.takeUnless { shown.detailShell && page != Screen.Details }, detailShell = shown.detailShell && page == Screen.Details,
        playTapTitle = null, detailFailure = null,
        sourcesStartOver = false, findingSources = false, playerSources = false, playingSource = null, openingSource = null, openingStage = null,
        pendingAction = null, bestMatch = null, openFailure = null, failedOpens = emptyList(),
        startup = null, playback = null, liveReconnecting = false, playbackFailure = null, playbackSegments = PlaybackSegments(),
        nextEpisode = null, nextEpisodeStatus = null, nextEpisodeLoading = false, nextEpisodePreparation = null, playbackSeason = emptyList(),
        paused = false, playbackEnded = false, presentation = null,
    )
}

internal fun ApplicationState.withSessionOf(now: ApplicationState): ApplicationState = copy(
    updateRequired = now.updateRequired, backendUnreachableSince = now.backendUnreachableSince, backendRetrySeconds = now.backendRetrySeconds,
    savedOverrides = now.savedOverrides,
    profiles = now.profiles, profileManagement = now.profileManagement, policyRefreshNeeded = now.policyRefreshNeeded, listingRules = now.listingRules,
    accountDevices = now.accountDevices, accountIdentity = now.accountIdentity, accountOwner = now.accountOwner, accountRole = now.accountRole,
    accountAccess = now.accountAccess, accountAccessRead = now.accountAccessRead, manageAccount = now.manageAccount,
    manageIntegrations = now.manageIntegrations, manageOwnAccount = now.manageOwnAccount,
    home = now.home, summaryCardsRead = now.summaryCardsRead, homeRowErrors = now.homeRowErrors, wholeLists = now.wholeLists, homeGenres = now.homeGenres,
    continueWatchingRead = now.continueWatchingRead, continueNext = now.continueNext,
    library = now.library, favoriteKeys = now.favoriteKeys, libraryMembership = now.libraryMembership,
    discoveryMediaTypes = now.discoveryMediaTypes, recentSearches = now.recentSearches,
    liveFavorites = now.liveFavorites, liveFavoritesAvailable = now.liveFavoritesAvailable, liveRecent = now.liveRecent,
    localMode = now.localMode, sessionNotice = now.sessionNotice,
    plugins = now.plugins, profileConfiguration = now.profileConfiguration, profileConfigurationRead = now.profileConfigurationRead,
    addons = now.addons, addonsLoaded = now.addonsLoaded, addonLogos = now.addonLogos, addonTracking = now.addonTracking,
    configurableAddons = now.configurableAddons, addonsReorderable = now.addonsReorderable, enabledAddonIds = now.enabledAddonIds,
    preferences = now.preferences, preferencesError = now.preferencesError,
    sourceIntegrations = now.sourceIntegrations, sourceIntegrationsLoaded = now.sourceIntegrationsLoaded, sourceIntegrationError = now.sourceIntegrationError,
    xtreamConnections = now.xtreamConnections, xtreamConnectionsError = now.xtreamConnectionsError, xtreamDefaultLive = now.xtreamDefaultLive,
    gateways = now.gateways, gatewaysError = now.gatewaysError, gatewayChecks = now.gatewayChecks, gatewayGrants = now.gatewayGrants,
    pendingCrashReport = now.pendingCrashReport, downloads = now.downloads,
    offline = now.offline, offlineCause = now.offlineCause, offlineSession = now.offlineSession, offlineRetrying = now.offlineRetrying, lastProfile = now.lastProfile,
)
