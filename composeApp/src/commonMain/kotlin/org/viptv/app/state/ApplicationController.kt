package org.viptv.app.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.viptv.app.components.useArtworkMemory
import org.viptv.app.connection.*
import org.viptv.app.player.LastLivePicture
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.SubtitlePicks
import org.viptv.app.player.TvPlaybackDiagnostics
import org.viptv.app.player.subtitleRule
import org.viptv.app.crash.CrashFacts
import org.viptv.app.crash.CrashReportStore
import kotlinx.coroutines.sync.Mutex
import kotlin.concurrent.Volatile

class ApplicationController(internal val scope: CoroutineScope, internal val sessionStore: RemoteSessionStore = remoteSessionStore(),
    internal val playbackDiagnostics: ((String) -> Unit)? = null,
    internal val localFactory: suspend (String) -> LocalConnection = { path -> openLocalConnectionOffMain(path) },
    internal val remoteFactory: (String, RemoteSessionStore) -> RemoteConnection = { origin, store -> RemoteConnection(origin, sessionStore = store) },
    internal val freshness: Freshness = Freshness(),
    internal val backend: BackendHealth = BackendHealth(freshness.time),
    internal val bestMatchNoticeMillis: Long = 2_000L,
    internal val startDeadlineMillis: Long = 20_000L,
    internal val liveDirectStartMillis: Long = 10_000L,
    internal val searchStreamTimeoutMillis: Long = 60_000L,
    internal val startupRetryDelays: List<Long> = listOf(1_000L, 2_000L, 4_000L),
    internal val offlineStartMillis: Long = 4_000L,
    internal val healthProbeTimeoutMillis: Long = 4_000L,
    internal val signOutTimeoutMillis: Long = 5_000L,
    internal val reconnectDelays: List<Long> = listOf(2_000L, 4_000L, 8_000L, 15_000L, 30_000L),
    internal val progressRetryDelays: List<Long> = listOf(2_000L, 4_000L, 8_000L, 15_000L, 30_000L, 60_000L),
    internal val seekReopenSettleMillis: Long = 700L,
    internal val seekCapacityRetryDelays: List<Long> = listOf(500L, 1_000L, 1_500L, 2_000L),
    internal val launchOrigin: () -> String? = ::browserOrigin,
    downloads: org.viptv.app.downloads.Downloads? = org.viptv.app.downloads.platformDownloads(),
    internal val passwordSaver: PasswordSaver = platformPasswordSaver(),
    internal val playbackPlatform: ClientPlatform = defaultClientPlatform(),
    seed: ApplicationState = ApplicationState(starting = true)) {
    internal var tvPlaybackDiagnostics: TvPlaybackDiagnostics? = null
    internal val downloadEngine = downloads as? org.viptv.app.downloads.DownloadEngine
    internal val mutable = MutableStateFlow(seed)
    val state = mutable.asStateFlow()
    internal val deviceLink = MutableStateFlow<DeviceCodeLink?>(null)
    internal val systemSearchRequest = MutableStateFlow<SystemSearchRequest?>(null)
    internal var systemSearchSerial = 0L
    internal var playFromSearchJob: Job? = null
    internal var resumeFromSearchJob: Job? = null
    internal var connection: RemoteConnection? = null
        set(value) {
            if (field !== value && mutable.value.liveOrganize.review != null) updateState { it.withoutLineupReview() }
            field = value
            useArtworkMemory(value?.backgrounds)
            value?.let { updateServer = it.origin }
            value?.onClientUpdateRequired = { updateState { it.copy(updateRequired = true) } }
            value?.onBackendReachability = ::backendOutcome
        }
    // Outlives the connection: a server that can't be reached or refuses this app is still the one it updates from.
    internal var updateServer: String? by mutableStateOf(null)
    internal var browserOpen: (String) -> Unit = ::openAccountAuthorization
    internal var local: LocalConnection? = null
    internal var localPersistenceWarning: String? = null
    internal val heldSession = MutableStateFlow<HeldSession?>(null)
    internal var savedServer: String? = null
    internal val kidsLast = MutableStateFlow<Boolean?>(null)
    @Volatile internal var job: Job? = null
    internal var parentSearchJob: Job? = null
    internal val shownLists = ShownLists()
    @Volatile internal var generation = 0L
    internal var lastSearchedTerm: String? = null
    internal val pageReads = mutableMapOf<String, PageRead>()
    internal val stillWatching = org.viptv.app.features.player.StillWatching()
    internal val playerIdle = org.viptv.app.features.player.PlayerIdle { clockMillis() }
    private val runGate = SynchronizedObject()
    internal var navigationGeneration = 0L
    internal var pageRequestJob: Job? = null
    internal val progressGate = Mutex()
    internal var progressJob: Job? = null
    internal var progressSequence = 0L
    internal var pendingProgress: ProgressWrite? = null
    internal var progressRetryJob: Job? = null
    internal var localProgressRetryJob: Job? = null
    internal var liveGuideJob: Job? = null
    internal var liveGuideBatchJob: Job? = null
    internal val liveGuideInFlight = mutableSetOf<String>()
    internal val liveGuideRetries = LiveGuideRetries()
    internal val liveSurfGuideRetries = LiveGuideRetries()
    internal var liveGuideRouteMissing = false
    internal var liveGuideBatch: (LiveContext) -> LiveGuideBatch = { guideBatch(it) }
    internal var liveGuideRequest = 0L
    internal var liveDirectoryRequest = 0L
    internal val liveGuideFetchedAt = mutableMapOf<String, kotlin.time.TimeMark>()
    internal var liveFavoriteVersion = 0L
    internal var liveFavoriteReadRequest = 0L
    internal var liveFavoriteAppliedRead = 0L
    internal val liveFavoriteAttempts = mutableMapOf<String, LiveFavoriteAttempt>()
    internal var liveFavoriteScope = 0L
    internal var detailPagingJob: Job? = null
    internal var libraryHydration: Job? = null
    internal var homeRowsBelow: Job? = null
    internal var navigationSaveJob: Job? = null
    internal var navigationRestoreJob: Job? = null
    internal var rememberedNavigation: SavedNavigation? = null
    internal var rememberedNavigationProfile: String? = null
    internal var pendingReopen: ReopenRoute? = null
    internal var pendingHomeScreenTitle: HomeScreenTitle? = null
    var pendingWebLocation: WebLocation? = null
        internal set
    internal var continueJob: Job? = null
    internal var continueAnswerMillis = CONTINUE_ANSWER_MILLIS
    // A newer notice restarts the toast's timer, so each one carries its own serial.
    internal var noticeSerial = 0L
    internal var libraryImportRefresh: Job? = null
    internal var calendarReread: Job? = null
    internal var remotePlayback: RemotePlaybackLease? = null
    internal var livePlaybackChannel: String? = null
    internal val liveSurf = org.viptv.app.features.live.LiveSurf(scope, openSources = { openLiveSources(it) }, more = { liveSurfPage() }) { tuneLive(it) }
    internal var liveSurfQuery: org.viptv.engine.wire.LiveQuery? = null
    internal var liveSurfNext: Long? = null
    internal var liveRecentJob: Job? = null
    internal var liveRecentSearched: Pair<String?, Set<String>>? = null
    internal var liveRecentWanted: Pair<String?, Set<String>>? = null
    internal var liveSurfGuideJob: Job? = null
    internal val cast = org.viptv.app.cast.CastController(scope, ApplicationCastHost(this))
    internal var castAllowed = false
    internal var castFrom: org.viptv.app.player.PlaybackInput? = null
    internal var castBypass = false
    internal var opening: OpeningPlace? = null
    internal var tracking: PlaybackTracking? = null
    internal var playbackRenewal: Job? = null
    internal var seekReopenSettle: Job? = null
    internal var seekReopenOpen: Job? = null
    internal var leaseOpener: PlaybackLeaseOpener = ServerPlaybackLeases { capability() }
    internal var resumeAfterRenewal: org.viptv.app.player.PlaybackInput? = null
    internal val inFront = MutableStateFlow(true)
    internal var viewerPresent by androidx.compose.runtime.mutableStateOf(true)
    internal val viewerReturned = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    internal val leaseWake = MutableStateFlow(0L)
    internal var subtitleDiscovery: Job? = null
    internal var playbackSegmentsJob: Job? = null
    internal var nextEpisodeJob: Job? = null
    internal val episodeSwitch = MutableStateFlow<EpisodeSwitch?>(null)
    internal val episodeMetadata = MutableStateFlow(org.viptv.app.features.player.EpisodeMetadataState.Ready)
    internal var episodeSwitchJob: Job? = null
    internal var episodeRollback: EpisodeSwitchRollback? = null
    internal var episodeLeaseRenewal: Job? = null
    internal var restoringEpisodeLease: RemotePlaybackLease? = null
    internal var nextEpisodeKey: NextEpisodeKey? = null
    internal var nextEpisodeGeneration = 0L
    internal var nextEpisodePreparationJob: Job? = null
    internal var nextEpisodePreparationKey: NextEpisodePreparationKey? = null
    internal var nextEpisodePreparationGeneration = 0L
    internal var nextEpisodePreparationRenewal: Job? = null
    internal var nextEpisodePreparedLease: org.viptv.app.connection.PreparedPlaybackLease? = null
    internal var nextSourcePreparer: NextSourcePreparer = NextSourcePreparer.Device
    internal var bestMatchGraceMillis = BEST_MATCH_GRACE_MILLIS
    internal var bestMatchCapMillis = BEST_MATCH_CAP_MILLIS
    internal var nextEpisodeDeliveryPreparer: NextEpisodeDeliveryPreparer = NextEpisodeDeliveryPreparer.SourceOnly
    internal var clockMillis: () -> Long = ::epochMillis
    internal var capability: suspend () -> DeviceCapability = { deviceCapability() }
    internal var playbackSeasonJob: Job? = null
    internal var playbackSeasonKey: PlaybackSeasonKey? = null
    internal var playbackSeasonGeneration = 0L
    internal var sourceDetailJob: Job? = null
    internal var sourcePreviewSession: DetailSourcePreviewSession? = null
    internal var sourcesScrolled = false
    internal var sourcesStartPlayback = false
    internal var sourcesManualSelection = false
    @Volatile internal var playerSourcesJob: Job? = null
    internal var pairingJob: Job? = null
    internal var vodMatchesJob: Job? = null
    internal var vodMatchesRequest = 0L
    internal var accountIdentityRequest = 0L
    internal var signInChallenge: PendingSignInChallenge? = null
    internal var adminSettingsRequest = 0L
    internal var adminSettingsJob: Job? = null
    internal var pairingGeneration = 0L
    internal var pairingCode: PairingCode? = null
    internal var stremioImport: StremioImportSession? = null
    internal var firstFrameSeen = false
    internal var startupBuffered: Float? = null
    internal var presentedPlayback: PlaybackKey? = null
    internal var fallbackJob: Job? = null
    internal val playingDetailGate = SynchronizedObject()
    internal var playingDetailJob: Job? = null
    internal var playingDetailCard: org.viptv.engine.wire.Card? = null
    @Volatile internal var offeredPlayback: OfferedPlayback? = null
    internal var downloadGraceJob: Job? = null
    internal var startDeadlineJob: Job? = null
    internal var declaredFailure: DeclaredPlaybackFailure? = null
    internal var refusedStandIn: RefusedStandIn? = null
    internal var playbackFailureReporter: ((PlaybackFailureRecord) -> Unit)? = null
    internal var audioNoticeDismissed: Any? = null
    internal var playbackStall: Job? = null
    internal var playbackStallPosition = 0L
    internal var playbackWait: org.viptv.app.player.PlaybackWait? = null
    internal var liveRecovery: LiveRecovery? = null
    internal var liveRecoveryJob: Job? = null
    internal var liveStream: LiveStream? = null
    internal var lastLivePicture = LastLivePicture()
    internal var liveSteady: SteadyPlay? = null
    internal val suspended = MutableStateFlow(false)
    internal val liveFailoverTried = mutableSetOf<String>()
    internal val liveGatewayFallback = mutableSetOf<String>()
    internal var gatewayFallbackCause: GatewayFallbackCause? = null
    internal var liveAutoFailover = false
    internal var playbackWaiting = false
    internal var sourceChoice = SourceChoice.None
    internal var sourceMemory = SourceMemory.book()
    internal var frameAcknowledgment: Job? = null
    internal var lastProgress: PlayerFact.Progress? = null
    internal var progressObservedAtMillis = 0L
    internal var progressWritten: SentProgress? = null
    internal var finishReport: FinishReport? = null
    internal val mediaLengths = org.viptv.app.player.MediaLengths()
    internal var backgroundPlayback: org.viptv.app.player.PlaybackInput? = null
    internal var completionSeen = false
    internal var creditsSaved: org.viptv.app.player.PlaybackInput? = null
    internal var playerVisitTracks: ServerTracks? = null
    internal val subtitlePicks = SubtitlePicks { mutable.value.preferences?.preferences?.subtitleRule }
    internal val speedPick = org.viptv.app.player.SpeedPick()
    internal var playerVisitPaused: Boolean? = null
    internal var settingsPause: org.viptv.app.player.PlaybackInput? = null
    internal var progressSavedAt = freshness.time.markNow()
    internal var quietJob: Job? = null
    internal val downloadLimits = DownloadLimitRounds(freshness.time)
    internal var quietOwner: QuietOwner? = null
    internal var quietPending: QuietWork? = null
    internal var quietDetail = false
    internal var freshnessWatcher: Job? = null
    internal var addonOperation: Job? = null
    internal var addonOrderWanted: List<String>? = null
    internal val discoveryMediaTypesGate = SynchronizedObject()
    internal var discoveryMediaTypesJob: Job? = null
    internal var discoveryMediaTypesVersion = 0L
    internal val mutationJobs = mutableMapOf<MutationTarget, Job>()
    internal val mutationRetries = mutableMapOf<MutationTarget, MutationRetry>()
    internal val listChanges = mutableMapOf<MutationTarget, ListChange>()
    internal var historyClear: HistoryClear? = null
    internal val openTitleMenus = mutableSetOf<MutationTarget>()
    internal var preferenceConfirmed: PreferencesSnapshot? = null
    internal val preferencePending = mutableListOf<PreferenceWrite>()
    internal val preferenceRetries = mutableMapOf<MutationTarget, PreferenceRetry>()
    internal var preferenceWorker: Job? = null
    internal val signedOutDevices = mutableSetOf<String>()
    internal var householdPinAction: (suspend () -> Unit)? = null
    internal var crashReportChecked = false
    internal var startupDatabase: String? = null
    internal var seriesMemory = SourceMemory.series()
    internal val fillerCache = mutableMapOf<String, Map<Long, org.viptv.app.connection.FillerKind>>()
    internal var episodeFillerJob: Job? = null
    internal var downloadWatchNoted: Any? = null
    internal val offlineProgressGate = Mutex()
    @Volatile internal var offlineStart = false
    internal var offlineLanding = false
    internal var reconnectJob: Job? = null
    internal var passkeyAutofill: Job? = null
    internal var startupRetryJob: Job? = null
    internal var startupFailures = 0
    internal val reconnectWake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    internal var healthProbe: Job? = null
    internal var serverCheck: Job? = null
    internal var browsedBeside: ApplicationController? = null
    internal var endPlaybackBeside: (() -> Job?)? = null

    init { startDownloads() }

    // The quiet lane and Back wait on the controller's operation job, so a write that must not be reloaded under
    // hands claims it instead of leaving it pointing at nothing; the write then owns the busy its claim replaced.
    internal fun claimOperation(task: Job) {
        val current = synchronized(runGate) { job = task; ++generation }
        task.invokeOnCompletion { settle(current) }
    }

    // The operation starts on a later dispatch, so whatever the next frame must draw goes in `pending`.
    internal fun run(pending: (ApplicationState) -> ApplicationState = { it }, quiet: Boolean = false, operation: suspend () -> Unit) {
        detailPagingJob?.cancel(); detailPagingJob = null
        val claimed = synchronized(runGate) {
            val prior = job
            val current = ++generation
            rememberShownList()
            if (!quiet) updateState { pending(it.copy(passkeySignIn = false)).copy(busy = true, error = null, errorCode = null, startupRetryable = false, detailLoadingOffset = null, detailPageError = null, detailPageRetryOffset = null, detailRetryable = true, devicesRetryable = true) }
            val started = scope.launch(start = CoroutineStart.LAZY) {
                try { prior?.join(); operation() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (generation == current && e is RemoteFailure && e.sessionExpired && local == null) {
                        releasePlaybackSession()
                        resetLiveRequests()
                        discardStremioImport()
                        endPlaybackBeside?.invoke()
                        connection?.close(); connection = null
                        mutable.value = ApplicationState(error = "Session expired. Sign in again.")
                    } else if (generation == current) {
                        sourceChoice = SourceChoice.None
                        updateState { it.copy(error = failureMessage(e), errorCode = (e as? RemoteFailure)?.code ?: (e as? LocalFailure)?.code,
                            detailRetryable = e !is RemoteFailure || !e.metadataNotFound,
                            devicesRetryable = e !is RemoteFailure || !e.deviceListUnavailable, openingSource = null, pendingAction = null) }
                    }
                }
            }
            job = started
            RunClaim(prior, current, started)
        }
        claimed.prior?.cancel()
        // A job cancelled before it is dispatched never enters its body, so completion, not a finally, clears busy.
        claimed.job.invokeOnCompletion { settle(claimed.generation) }
        claimed.job.start()
    }

    private fun settle(current: Long) {
        synchronized(runGate) {
            if (generation != current) return
            updateState { it.copy(starting = false, busy = false, findingSources = pickerSearching(it),
                sessionNotice = connection?.persistenceWarning ?: localPersistenceWarning) }
            checkPendingCrashReport()
        }
    }
}

private class RunClaim(val prior: Job?, val generation: Long, val job: Job)

// A write built from a snapshot drops whatever another coroutine published in between, so every state change publishes atomically.
internal fun ApplicationController.updateState(change: (ApplicationState) -> ApplicationState) {
    mutable.update { before ->
        val raw = change(before).keepingPlaybackReturns(before).keepingTitleVisit(before).keepingOwnSources().keepingOwnReview(before)
        val titleChanged = !sameTitle(before.sourceTitle, raw.sourceTitle)
        val changed = if (titleChanged && raw.failedOpens == before.failedOpens && raw.failedOpens.isNotEmpty())
            raw.copy(failedOpens = emptyList()) else raw
        if (titleChanged) startupBuffered = null
        val startup = startupProgress(if (titleChanged) null else changed.startup, changed.startupSignals(startupBuffered, presentedPlayback))
        val after = if (startup == changed.startup) changed else changed.copy(startup = startup)
        if (startup == null) startupBuffered = null
        CrashFacts.lastScreen = after.screen.name
        if (before.playback == null && after.playback != null) {
            // A native crash between playback start and a clean stop has no stack: this marker attributes it to the source opening.
            CrashFacts.playbackAttempt?.let { CrashReportStore.writePlaybackMarker(it) }
        } else if (before.playback != null && after.playback == null) {
            CrashReportStore.clearPlaybackMarker()
        }
        after
    }
}

internal const val SERVER_TIMEOUT_MESSAGE = "Your server took too long to answer. Try again."

internal fun ApplicationController.failureMessage(error: Exception): String? = when (error) {
    is RemoteFailure -> error.message
    is LocalFailure -> error.message
    is PasskeyFailed -> error.shown(passkeySignInFailedMessage)
    is kotlinx.serialization.SerializationException -> "The server returned an incompatible response."
    is IllegalArgumentException -> if (offlineStart) offlineMessage(offlineCause()) else SERVER_ADDRESS_ERROR
    else -> if (error.isResponseTimeout()) SERVER_TIMEOUT_MESSAGE else if (local != null) "Could not complete this action on this device." else "Could not reach your server. Check the connection and try again."
}

// Local mode has no signed-in account: keep the report on disk until one exists.
fun ApplicationController.checkPendingCrashReport() {
    if (crashReportChecked || connection == null) return
    crashReportChecked = true
    val report = CrashReportStore.pendingReport() ?: return
    updateState { it.copy(pendingCrashReport = report) }
}

fun ApplicationController.submitCrashReport() {
    val report = mutable.value.pendingCrashReport ?: return
    val remote = connection ?: return
    scope.launch {
        val sent = try { remote.submitCrashReport(report) }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { false }
        if (sent) CrashReportStore.deletePending()
        // A missing endpoint leaves the report on disk for the next launch; this one hides the notice either way.
        if (mutable.value.pendingCrashReport === report) updateState { it.copy(pendingCrashReport = null) }
    }
}

fun ApplicationController.discardCrashReport() {
    CrashReportStore.deletePending()
    updateState { it.copy(pendingCrashReport = null) }
}
