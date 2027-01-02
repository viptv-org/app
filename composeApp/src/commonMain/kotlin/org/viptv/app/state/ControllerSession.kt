package org.viptv.app.state

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import org.viptv.app.connection.*

internal const val SAVED_SIGN_IN_SLOW = "Your saved sign-in is taking longer than usual to open."

fun ApplicationController.restore(localDatabase: String? = null, quiet: Boolean = false) {
    val storeRead = MutableStateFlow(false)
    startUp(localDatabase, quiet, storeRead)
    if (!quiet) reportSlowStore(storeRead)
}

private fun ApplicationController.reportSlowStore(storeRead: StateFlow<Boolean>) {
    val operation = generation
    val attempt = job
    scope.launch {
        if (withTimeoutOrNull(offlineStartMillis) { storeRead.first { it } } != null) return@launch
        updateState {
            if (storeRead.value || generation != operation || attempt?.isActive != true) it
            else it.copy(starting = false, busy = false, startupRetryable = true, error = SAVED_SIGN_IN_SLOW)
        }
    }
}

private fun ApplicationController.startUp(localDatabase: String?, quiet: Boolean, storeRead: MutableStateFlow<Boolean>) = run(quiet = quiet) {
    startupDatabase = localDatabase
    if (!quiet) updateState { it.copy(starting = true) }
    if (networkMissing()) offlineViewer()?.let { viewer ->
        storeRead.value = true
        startOffline(viewer)
        return@run
    }
    val operation = generation
    val origin = launchOrigin()
    if (origin != null) {
        storeRead.value = true
        val restored = launchRestore(operation, connect = { remoteFactory(origin, sessionStore) },
            restore = { remote -> remote.restoreBrowser() }, retryUnattended = true, quiet = quiet)
        if (generation != operation) return@run
        if (restored == null) {
            val registration = connection?.registrationEnabled != false
            connection?.close(); connection = null
            updateState { it.copy(registrationEnabled = registration) }
            return@run
        }
        accept(restored)
        resumeNavigation()
        return@run
    }
    val parent = CoroutineScope(currentCoroutineContext())
    var pending: PendingRestore? = null
    try {
        // Keep the session read and first boot together while the UI thread draws the splash.
        val saved = if (remoteFactory === offMainRemoteFactory && downloadEngine == null && !quiet) {
            withContext(Dispatchers.Default) {
                val saved = readStoredConnection()
                if (saved is SavedConnection.Remote) {
                    val remote = try { remoteFactory(saved.session.origin, sessionStore) }
                    catch (_: IllegalArgumentException) { return@withContext saved }
                    pending = PendingRestore(remote, parent.async(Dispatchers.Default) { restoreResult(remote) })
                }
                saved
            }
        } else readStoredConnection()
        if (saved == null && generation == operation) updateState { next ->
            next.copy(startupRetryable = false, error = "Your saved connection could not be read from secure storage. Choose a connection to continue.")
        }
        restoreDevice(saved, localDatabase, operation, quiet, storeRead, pending)
    } finally {
        pending?.let { if (connection !== it.remote) { it.result.cancel(); it.remote.close() } }
    }
}

private suspend fun ApplicationController.readStoredConnection(): SavedConnection? =
    try { sessionStore.savedConnection() }
    catch (error: CancellationException) { throw error }
    catch (_: Exception) { currentCoroutineContext().ensureActive(); null }

private suspend fun ApplicationController.restoreDevice(savedConnection: SavedConnection?, localDatabase: String?, operation: Long,
    quiet: Boolean, storeRead: MutableStateFlow<Boolean>, pending: PendingRestore?) {
    if (savedConnection != SavedConnection.Local) readKidsLast(savedSession = savedConnection is SavedConnection.Remote)
    currentCoroutineContext().ensureActive()
    if (generation != operation) return
    storeRead.value = true
    updateState { if (it.error != SAVED_SIGN_IN_SLOW) it else it.copy(starting = true, busy = true, startupRetryable = false, error = null) }
    if (savedConnection == SavedConnection.Local) {
        if (localDatabase == null) return
        accept(openLocalConnection(localDatabase))
        syncOfflineProgress()
        resumeNavigation()
        return
    }
    val saved = (savedConnection as? SavedConnection.Remote)?.session
    if (saved == null) return
    savedServer = saved.origin
    val connect: suspend () -> RemoteConnection? = {
        try { remoteFactory(saved.origin, sessionStore) }
        catch (_: IllegalArgumentException) {
            withNativeSessionStoreLock(sessionStore) {
                if (sessionStore.savedConnection() == savedConnection) sessionStore.clear()
            }
            null
        }
    }
    offlineViewer()?.let { viewer ->
        restoreOrGoOffline(operation, connect() ?: return, viewer)
        return
    }
    val restored = launchRestore(operation, connect, { remote -> remote.restoreFromStore() },
        retryUnattended = true, quiet = quiet, pending = pending)
    if (generation != operation) return
    if (restored == null) { connection?.close(); connection = null; return }
    accept(restored)
    resumeNavigation()
}

internal class PendingRestore(val remote: RemoteConnection, val result: Deferred<Result<Bootstrap>>)

private fun ApplicationController.pendingRestore(remote: RemoteConnection): PendingRestore {
    updateServer = remote.origin
    return PendingRestore(remote, scope.async { restoreResult(remote) })
}

private suspend fun restoreResult(remote: RemoteConnection): Result<Bootstrap> {
    return try { Result.success(remote.restoreFromStore()) }
    catch (error: CancellationException) { throw error }
    catch (error: Exception) { Result.failure(error) }
}

// The device refresh can't be cancelled without tearing a token rotation, so start-up stops waiting instead.
private suspend fun ApplicationController.restoreOrGoOffline(operation: Long, remote: RemoteConnection, viewer: Profile) {
    val pending = pendingRestore(remote)
    var early = withTimeoutOrNull(offlineStartMillis) { pending.result.await() }
    if (early == null && generation == operation && serverAnswers(remote)) early = pending.result.await()
    if (generation != operation) { pending.result.cancel(); remote.close(); return }
    val failure = early?.exceptionOrNull() as? Exception
    when {
        early == null -> startOffline(viewer, pending)
        failure == null -> { connection = remote; downloadEngine?.serverReachable(true); accept(early.getOrThrow()); resumeNavigation() }
        failure.rejectsSavedSession() -> { remote.close(); rejectSavedSession(failure) }
        else -> { remote.close(); startOffline(viewer) }
    }
}

private suspend fun ApplicationController.serverAnswers(remote: RemoteConnection): Boolean =
    remote.probeHealth(healthProbeTimeoutMillis)

private fun ApplicationController.rejectSavedSession(failure: Exception) {
    val expired = failure is RemoteFailure && failure.sessionExpired
    updateState { it.copy(startupRetryable = !expired, error = if (expired) "Session expired. Sign in again." else failureMessage(failure)) }
}

private suspend fun ApplicationController.launchRestore(operation: Long, connect: suspend () -> RemoteConnection?,
    restore: suspend (RemoteConnection) -> Bootstrap?, retryDelays: List<Long> = startupRetryDelays,
    retryUnattended: Boolean = false, quiet: Boolean = false, pending: PendingRestore? = null): Bootstrap? {
    var attempt = 0
    while (true) {
        val first = pending?.takeIf { attempt == 0 }
        val remote = first?.remote ?: connect() ?: return null
        connection = remote
        val failure = try {
            val restored = first?.result?.await()?.getOrThrow() ?: restore(remote)
            currentCoroutineContext().ensureActive()
            if (generation != operation || connection !== remote) return null
            return restored
        }
        catch (error: CancellationException) { remote.close(); if (connection === remote) connection = null; throw error }
        catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (generation != operation || connection !== remote) return null
            // Release the failed connection before the next attempt or Connect so no token-bearing client survives the restore.
            remote.close(); connection = null
            error
        }
        if (!failure.retriesStartup() || attempt >= retryDelays.size) {
            if (retryUnattended && failure.retriesStartup()) scheduleStartupRetry()
            if (quiet && failure.retriesStartup()) return null
            when (failure) {
                is RemoteFailure -> updateState { next -> next.copy(startupRetryable = !failure.sessionExpired,
                    error = if (failure.sessionExpired) "Session expired. Sign in again." else failure.message) }
                else -> {
                    updateState { it.copy(startupRetryable = true) }
                    throw failure
                }
            }
            return null
        }
        delay(retryDelays[attempt++])
    }
}

private fun Exception.retriesStartup(): Boolean = when (this) {
    is RemoteFailure -> !sessionExpired && status >= 500
    is LocalFailure -> false
    is kotlinx.serialization.SerializationException -> true
    is IllegalArgumentException -> false
    else -> true
}

private fun Exception.rejectsSavedSession(): Boolean =
    (this is RemoteFailure && sessionExpired) || this is LocalFailure || this is IllegalArgumentException

internal fun ApplicationController.reconnectDelay(failures: Int): Long =
    reconnectDelays[(failures - 1).coerceIn(0, reconnectDelays.lastIndex)]

internal fun ApplicationController.scheduleStartupRetry() {
    startupRetryJob?.cancel()
    val failures = ++startupFailures
    val attempt = job
    startupRetryJob = scope.launch {
        attempt?.join()
        withTimeoutOrNull(reconnectDelay(failures)) { reconnectWake.receive() }
        retryStartupQuietly()
    }
}

internal fun ApplicationController.retryStartupQuietly() {
    if (!freshness.active()) return
    if (offlineStart) { reconnectWake.trySend(Unit); return }
    if (!mutable.value.startupRetryable || mutable.value.busy || job?.isActive == true) return
    restore(startupDatabase, quiet = true)
}

// A saved session the server or the network failed to reach is retried from here: no sign-in and no new process.
fun ApplicationController.retryStartup() {
    if (offlineStart) { reconnectWake.trySend(Unit); return }
    if (!mutable.value.startupRetryable || mutable.value.busy) return
    updateState { it.copy(starting = true) }
    restore(startupDatabase)
}

internal fun ApplicationController.startOffline(viewer: Profile, pending: PendingRestore? = null) {
    offlineStart = true
    offlineLanding = true
    updateState { it.copy(lastProfile = viewer) }
    downloadEngine?.viewerChanged()
    if (updateServer == null) updateServer = savedServer
    updateConnectivity { it.copy(starting = false, screen = Screen.Downloads, offlineSession = true, error = null, startupRetryable = false,
        downloads = downloadEngine?.items?.value ?: it.downloads) }
    scope.launch { readKidsLast(savedSession = true) }
    reconnect(pending)
}

internal fun ApplicationController.reconnect(pending: PendingRestore? = null) {
    reconnectJob?.cancel()
    reconnectJob = scope.launch {
        var failures = 0
        var inFlight = pending
        while (offlineStart) {
            val woken = failures > 0 && withTimeoutOrNull(reconnectDelay(failures)) { reconnectWake.receive() } != null
            if (inFlight == null && !woken) awaitNetworkOrWake()
            if (!offlineStart || connection != null || local != null) { inFlight?.let { it.result.cancel(); it.remote.close() }; return@launch }
            if (reconnectOnce(inFlight)) return@launch
            inFlight = null
            failures++
        }
    }
}

private suspend fun ApplicationController.awaitNetworkOrWake() {
    val network = downloadEngine?.network ?: return
    if (network.value != org.viptv.app.downloads.DownloadNetwork.None) return
    coroutineScope {
        val returned = async { network.first { it != org.viptv.app.downloads.DownloadNetwork.None } }
        kotlinx.coroutines.selects.select { returned.onAwait { }; reconnectWake.onReceive { } }
        returned.cancel()
    }
}

private suspend fun ApplicationController.reconnectOnce(pending: PendingRestore?): Boolean {
    val attempt = pending ?: savedRemote()?.let(::pendingRestore)
    if (attempt == null) {
        offlineStart = false
        restore(startupDatabase)
        return true
    }
    val remote = attempt.remote
    val outcome = try { attempt.result.await() }
        catch (error: CancellationException) { attempt.result.cancel(); remote.close(); throw error }
    val failure = outcome.exceptionOrNull() as? Exception
    if (failure != null) {
        remote.close()
        if (!failure.rejectsSavedSession()) return false
        offlineStart = false
        mutable.value = ApplicationState(error = if (failure is RemoteFailure && failure.sessionExpired) "Session expired. Sign in again." else failureMessage(failure))
        return true
    }
    val restored = outcome.getOrThrow()
    val playedProfile = mutable.value.selectedProfile ?: mutable.value.playback?.profileId
    offerPlaybackConnection(remote, restored.selected)
    try { mutable.first { it.screen != Screen.Player } }
    catch (error: CancellationException) { clearPlaybackConnectionOffer(remote); remote.close(); throw error }
    clearPlaybackConnectionOffer(remote)
    if (!offlineStart || connection != null || local != null) { remote.close(); return true }
    val before = mutable.value
    offlineStart = false
    connection = remote
    downloadEngine?.serverReachable(true)
    val landing = offlineLanding
    val screen = before.screen.takeIf { restored.selected != null && !landing }
    val keep = before.takeIf { screen == Screen.Details && restored.selected == playedProfile }
    val landingScreen = if (screen == Screen.Details && keep == null) before.detailReturnScreen else screen
    accept(restored, landingScreen, keep = keep)
    if (landing) resumeNavigation()
    else if (!resumeReopen() && landingScreen != null && landingScreen in serverPages) navigate(landingScreen, record = false)
    return true
}

private suspend fun ApplicationController.savedSession(): SavedRemoteSession? =
    try { (sessionStore.savedConnection() as? SavedConnection.Remote)?.session }
    catch (error: CancellationException) { throw error }
    catch (_: Exception) { null }

internal suspend fun ApplicationController.savedRemote(): RemoteConnection? =
    savedSession()?.let { session -> try { remoteFactory(session.origin, sessionStore) } catch (_: IllegalArgumentException) { null } }

internal val serverPages = setOf(Screen.Discover, Screen.Movies, Screen.Series, Screen.Anime, Screen.Search, Screen.Calendar,
    Screen.Live, Screen.Library, Screen.ContinueWatching, Screen.History, Screen.Settings)

internal fun ApplicationController.stopReconnecting() {
    offlineStart = false
    offlineLanding = false
    reconnectJob?.cancel(); reconnectJob = null
    startupRetryJob?.cancel(); startupRetryJob = null
    startupFailures = 0
    healthProbe?.cancel(); healthProbe = null
    serverCheck?.cancel(); serverCheck = null
}

fun ApplicationController.connect(origin: String, username: String, password: String) =
    establish(origin, typed = TypedPassword(username.trim(), password)) { remote -> if (username.isBlank()) remote.bootstrap() else remote.login(username, password) }

fun ApplicationController.connectWithPasskey(origin: String, authenticator: PasskeyAuthenticator) {
    passkeyAutofill?.cancel(); passkeyAutofill = null
    authenticator.cancelPending()
    establish(origin, quietWhen = { it is PasskeyCancelled }, passkey = true) { remote -> remote.loginWithPasskey(authenticator) }
}

// The browser holds a conditional request open until a saved passkey is picked, so it runs outside the busy operation.
fun ApplicationController.offerPasskeyAutofill(origin: String, authenticator: PasskeyAuthenticator) {
    if (passkeyAutofill?.isActive == true || connection != null) return
    passkeyAutofill = scope.launch {
        if (!authenticator.conditionalAvailable()) return@launch
        val remote = remoteFactory(origin, sessionStore)
        try { remote.signInWithPasskey(authenticator, conditional = true) }
        catch (error: CancellationException) { remote.close(); throw error }
        catch (error: Exception) {
            remote.close()
            if (error !is PasskeyCancelled && error !is PasskeyFailed && (error as? RemoteFailure)?.passkeyUnsupported != true)
                updateState { it.copy(error = failureMessage(error), errorCode = (error as? RemoteFailure)?.code) }
            return@launch
        }
        remote.close()
        establish(origin) { fresh -> fresh.bootstrap() }
    }
}

fun ApplicationController.stopPasskeyAutofill(authenticator: PasskeyAuthenticator) {
    val pending = passkeyAutofill ?: return
    passkeyAutofill = null
    pending.cancel()
    authenticator.cancelPending()
}

private fun ApplicationController.establish(origin: String, quietWhen: (Exception) -> Boolean = { false }, typed: TypedPassword? = null,
    passkey: Boolean = false, signIn: suspend (RemoteConnection) -> Bootstrap) {
    passkeyAutofill?.cancel(); passkeyAutofill = null
    signInChallenge = null
    updateState { it.copy(signInCode = null) }
    stopReconnecting()
    discardStremioImport()
    cancelDevicePairing()
    libraryImportRefresh?.cancel()
    calendarReread?.cancel(); calendarReread = null
    val besides = endPlaybackBeside?.invoke()
    val finishing = saveLeavingProgress()
    val stopping = releaseRemotePlayback()
    val priorRemote = connection
    val priorLocal = local
    connection = null; local = null
    run({ it.copy(passkeySignIn = passkey) }) {
        besides?.join(); finishing?.join(); stopping?.join(); priorRemote?.retire(); priorLocal?.close()
        val remote = remoteFactory(origin, signInStore())
        connection = remote
        val bootstrap = try {
            signIn(remote)
        } catch (error: Exception) {
            if (connection === remote) connection = null
            remote.close()
            if (error is SignInCodeRequired) {
                signInChallenge = PendingSignInChallenge(origin, error.challengeToken, typed)
                updateState { it.copy(signInCode = SignInCodeState(typed?.username.orEmpty())) }
                return@run
            }
            if (quietWhen(error)) return@run
            throw error
        }
        typed?.takeIf { it.username.isNotEmpty() }?.let { passwordSaver.accepted(it, formOpen = true) }
        acceptSignIn(bootstrap)
    }
}

fun ApplicationController.verifySignInCode(code: String) {
    val pending = signInChallenge ?: return
    if (mutable.value.busy) return
    run {
        updateState { it.copy(signInCode = it.signInCode?.copy(error = null)) }
        val remote = remoteFactory(pending.origin, signInStore())
        connection = remote
        val bootstrap = try { remote.completeSignIn(pending.token, code) }
        catch (error: CancellationException) {
            if (connection === remote) connection = null
            remote.close()
            throw error
        } catch (error: Exception) {
            if (connection === remote) connection = null
            remote.close()
            val failure = signInCodeFailure(error)
            if (failure.ended) signInChallenge = null
            updateState { state ->
                if (failure.ended) state.copy(signInCode = null, error = failure.message)
                else state.copy(signInCode = state.signInCode?.let { it.copy(error = failure.message, attempt = it.attempt + 1) })
            }
            return@run
        }
        signInChallenge = null
        pending.typed?.let { passwordSaver.accepted(it, formOpen = false) }
        updateState { it.copy(signInCode = null) }
        acceptSignIn(bootstrap)
    }
}

fun ApplicationController.cancelSignInCode() {
    if (signInChallenge == null && mutable.value.signInCode == null) return
    signInChallenge = null
    updateState { it.copy(signInCode = null, error = null) }
}

private suspend fun ApplicationController.acceptSignIn(bootstrap: Bootstrap) {
    val remote = connection
    if (heldSession.value != null) releaseHeldSession()
    else if (remote == null || (!remote.persistedSession && remote.persistenceWarning == null)) {
        try { withNativeSessionStoreLock(sessionStore) {
            if (sessionStore.savedConnection() == SavedConnection.Local) sessionStore.clear()
        } }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { }
    }
    saveKidsLast(false)
    accept(bootstrap)
}

internal class PendingSignInChallenge(val origin: String, val token: String, val typed: TypedPassword? = null)

data class SignInCodeState(val username: String, val error: String? = null, val attempt: Int = 0)

fun ApplicationController.useLocal(path: String) = startLocal(path)

internal fun ApplicationController.startLocal(path: String) {
    val held = heldSession.value
    if (held != null) {
        if (held.device != null) returnToServer()
        else if (!held.server.restricted) replaceWithLocal(path)
        return
    }
    if (signInOnly) return
    val priorRemote = connection
    disconnect()
    run {
        priorRemote?.retire()
        try { withNativeSessionStoreLock(sessionStore) { sessionStore.clear() } }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { }
        val bootstrap = openLocalConnection(path)
        // Finish the connection choice before publishing Profiles, or a quick profile selection cancels its pending vault write.
        try { withNativeSessionStoreLock(sessionStore) { sessionStore.rememberLocalConnection() } }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { localPersistenceWarning = LOCAL_NOT_SAVED }
        accept(bootstrap)
        syncOfflineProgress()
    }
}

private fun ApplicationController.replaceWithLocal(path: String) {
    cancelDevicePairing()
    val unfinished = connection
    val opened = local
    connection = null; local = null
    run {
        unfinished?.close(); opened?.close()
        val bootstrap = openLocalConnection(path)
        releaseHeldSession(localVault = true)
        updateServer = null
        accept(bootstrap)
    }
}

// A caller that left while the engine opened still gets the engine it opened closed.
internal suspend fun openLocalConnectionOffMain(path: String, open: (String) -> LocalConnection = ::localConnection): LocalConnection {
    var created: LocalConnection? = null
    try {
        val opened = withContext(Dispatchers.Default) { open(path).also { created = it } }
        created = null
        return opened
    } finally { created?.close() }
}

private suspend fun ApplicationController.openLocalConnection(path: String): Bootstrap {
    val owner = generation
    val result = try { localFactory(path).also { local = it }.bootstrap() }
    catch (error: CancellationException) { throw error }
    catch (error: Exception) {
        if (generation == owner) { local?.close(); local = null }
        throw LocalFailure((error as? LocalFailure)?.message ?: LOCAL_NOT_OPENED, LOCAL_START_FAILED)
    }
    currentCoroutineContext().ensureActive()
    if (generation != owner) throw CancellationException("Local startup replaced")
    return result
}

internal fun ApplicationController.stopSessionWork(): List<Job> {
    stopReconnecting()
    discardStremioImport()
    cancelDevicePairing()
    libraryImportRefresh?.cancel()
    calendarReread?.cancel(); calendarReread = null
    libraryHydration?.cancel(); resetLiveRequests()
    cancelDiscoveryMediaTypesRefresh()
    quietJob?.cancel(); quietJob = null
    cancelDetailPaging()
    cancelSystemSearch()
    localProgressRetryJob?.cancel(); localProgressRetryJob = null
    val leaving = listOfNotNull(endPlaybackBeside?.invoke(), saveLeavingProgress(), releasePlaybackSession())
    cast.stop(); cast.attach(org.viptv.app.cast.NoCastSender)
    return leaving
}

fun ApplicationController.disconnect() {
    dropHeldSession()
    val leaving = stopSessionWork()
    freshness.reset()
    val priorRemote = connection
    val prior=local
    val priorJob = job
    generation++; priorJob?.cancel(); connection = null; local = null
    updateServer = null
    localPersistenceWarning = null
    signInChallenge = null
    priorRemote?.close()
    scope.launch(start = CoroutineStart.UNDISPATCHED) { withContext(NonCancellable) {
        withTimeoutOrNull(6_000) { priorJob?.join(); leaving.joinAll() }
        priorRemote?.close()
    } }
    if (leaving.isNotEmpty() && prior != null) scope.launch(start = CoroutineStart.UNDISPATCHED) { withContext(NonCancellable) { leaving.joinAll(); prior.close() } } else prior?.close()
    cancelDetailSourcePreview()
    mutable.value = ApplicationState()
}

fun ApplicationController.signOut() = run {
    val offline = offlineStart
    stopReconnecting()
    discardStremioImport()
    libraryImportRefresh?.cancel()
    calendarReread?.cancel(); calendarReread = null
    cancelSystemSearch()
    endPlaybackBeside?.invoke()?.join()
    saveLeavingProgress()?.join()
    releasePlaybackSession()?.join()
    val remote = connection
    val device = local
    if (remote != null) remote.signOut(signOutTimeoutMillis)
    else if (offline && device == null) {
        try { withNativeSessionStoreLock(sessionStore) {
            if (sessionStore.savedConnection() is SavedConnection.Remote) sessionStore.clear()
        } }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { }
    }
    remote?.close()
    if (connection === remote && local === device) {
        stopReconnecting()
        backend.answered()
        progressRetryJob?.cancel(); progressRetryJob = null; pendingProgress = null
        localProgressRetryJob?.cancel(); localProgressRetryJob = null
        cancelDetailSourcePreview()
        cancelDiscoveryMediaTypesRefresh()
        resetLiveRequests()
        connection = null; updateServer = null
        device?.close(); local = null
        forgetAllDeviceMemory()
        mutable.value = ApplicationState()
    }
}

internal fun ApplicationController.expireSession(remote: RemoteConnection?, device: LocalConnection?) {
    if (remote == null || connection !== remote || local !== device) return
    localProgressRetryJob?.cancel(); localProgressRetryJob = null
    cancelDetailSourcePreview()
    cancelDiscoveryMediaTypesRefresh()
    cancelSystemSearch()
    stopReconnecting()
    endPlaybackBeside?.invoke()
    releasePlaybackSession()
    resetLiveRequests()
    connection = null
    remote.close()
    mutable.value = ApplicationState(error = "Session expired. Sign in again.")
}

internal fun ApplicationController.accept(value: Bootstrap, screen: Screen? = null, busy: Boolean = false, keep: ApplicationState? = null) {
    cancelDetailSourcePreview()
    startupRetryJob?.cancel(); startupRetryJob = null
    startupFailures = 0
    openServer(value)
    startSnapshot(value)
    val switchesProfile = value.selected != null && value.selected != mutable.value.selectedProfile
    if (switchesProfile) { subtitlePicks.end(); speedPick.end() }
    val summary = if (local == null) connection?.v4DiscoverySummary else null
    val summaryTypes = summary?.mediaTypes?.takeIf { it.isNotEmpty() }
    val summaryGenres = if (summary != null && value.selected != null && value.home != null && summary.homeGenres.isNotEmpty()) {
        HomeGenres(
            profile = value.selected,
            home = value.home.scope,
            homeRevision = value.home.revision,
            choices = summary.homeGenres.map { g -> GenreChoice(label = g, query = BrowseQuery(type = "movie", genre = g)) },
        )
    } else null
    val accepted = ApplicationState(screen = screen ?: if (value.selected == null) Screen.Profiles else Screen.Home, busy = busy,
        profiles = value.profiles, profileManagement = value.profileManagement, selectedProfile = value.selected, home = value.home,
        localMode = local != null, sessionNotice = connection?.persistenceWarning ?: localPersistenceWarning,
        manageAccount = connection?.accountManagementEnabled == true, accountOwner = connection?.accountOwner == true,
        manageIntegrations = connection?.integrationManagementEnabled, manageOwnAccount = connection?.ownAccountManagementReported,
        accountRole = connection?.accountRole ?: "member", accountAccess = connection?.accountAccess,
        plugins = value.plugins, addons = value.addons, enabledAddonIds = value.enabledAddonIds, preferences = value.preferences,
        discoveryMediaTypes = summaryTypes, homeGenres = summaryGenres,
        profileSetup = value.profileSetup?.takeIf { value.selected == null }?.firstProfileSetup())
    val read = withUnsentFinishes(if (keep?.detail != null) accepted.copy(detail = keep.detail, detailShell = false,
        titleVisit = keep.titleVisit, pickedDetailSeason = keep.pickedDetailSeason,
        detailReturnScreen = keep.detailReturnScreen, sourceTitle = keep.sourceTitle, playerReturn = keep.playerReturn) else accepted)
    val start = readStart()
    mutable.value = withNewerChanges(start, mutable.value, read)
    if (switchesProfile && summaryTypes == null) value.selected?.let { startBrowsingConfiguration(it) }
    else if (value.selected == null) cancelDiscoveryMediaTypesRefresh()
    adoptSnapshot(start, value)
    loadRowsBelow(value)
    refreshCastSender()
}

private fun ApplicationController.loadRowsBelow(value: Bootstrap) {
    val remote = connection ?: return
    val profile = value.selected ?: return
    val first = value.rowsBelow ?: return
    fun current() = connection === remote && mutable.value.selectedProfile == profile
    homeRowsBelow = scope.launch {
        var offset: Int? = first
        try {
            while (offset != null) {
                val start = readStart()
                val below = remote.homeRowsV4(profile, offset)
                if (!current()) break
                publishRead(start) { state -> state.copy(home = state.home?.withRows(below)) }
                offset = below.nextOffset
            }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { }
        freshness.homeRead(whole = offset == null)
    }
}

// A write that re-reads the profile already open republishes the content only: the Back stack, the settings page,
// the account reads and the write in flight belong to the session, not to the snapshot.
internal fun ApplicationController.refreshSnapshot(start: ReadStart, value: Bootstrap, busy: Boolean = false, refreshDiscovery: Boolean = false) {
    openServer(value)
    val stay = loadedTitlesStay(value.revisions)
    startSnapshot(value)
    val access = connection?.accountAccess
    publishHomeRead(start, value.home, value.homeWhole, stay) { next, home -> next.copy(busy = busy, profiles = value.profiles,
        profileManagement = value.profileManagement ?: next.profileManagement,
        selectedProfile = value.selected ?: next.selectedProfile, home = home,
        preferences = value.preferences ?: next.preferences, policyRefreshNeeded = false,
        manageIntegrations = if (access != null) access.manageIntegrations else next.manageIntegrations,
        manageOwnAccount = if (access != null) access.manageOwnAccount else next.manageOwnAccount,
        accountAccess = access ?: next.accountAccess) }
    adoptSnapshot(start, value)
    val profile = mutable.value.selectedProfile
    if (refreshDiscovery && profile != null && mutable.value.discoveryMediaTypes == null) startDiscoveryMediaTypesRefresh(profile)
    refreshCastSender()
}

private fun ApplicationController.openServer(value: Bootstrap) {
    val server = if (local != null) ServerIdentity.Device else connection?.server ?: return
    if (!sourceMemory.belongsTo(server)) {
        profileMemories().forEach { it.clear() }
        pendingReopen = null
    }
    sourceMemory.open(server)
    openDownloads(server, value)
}

private fun ApplicationController.startSnapshot(value: Bootstrap) {
    libraryHydration?.cancel()
    homeRowsBelow?.cancel(); homeRowsBelow = null
    calendarReread?.cancel(); calendarReread = null
    resetLiveRequests()
    freshness.reset()
    if (local != null) freshness.unsupported()
    if (value.home != null) freshness.homeBuilt(value.revisions)
}

private fun ApplicationController.adoptSnapshot(start: ReadStart, value: Bootstrap) {
    followDownloadLimits()
    value.selected?.let { loadRecentSearches(it) }
    adoptContinuation(start, value.continuation)
    discardReplacedStremioImport()
    value.library?.let { updateLibrary(start, it, membership = value.libraryMembership) }
    startLibraryImportRefresh(value.libraryImport)
    if (downloadEngine == null) mutable.value.lastProfileRecord?.let { profile -> scope.launch { saveLastProfile(profile) } }
    if (value.library == null) readLibrary()
}

internal fun ApplicationController.readLibrary() {
    val profile = mutable.value.selectedProfile ?: return
    val remote = connection
    val device = local
    libraryHydration = scope.launch {
        val start = readStart()
        try {
            val cards = device?.library(profile) ?: remote?.library(profile) ?: return@launch
            val membership = device?.libraryMembership(profile) ?: remote?.libraryMembership(profile)
            if (mutable.value.selectedProfile == profile && connection === remote && local === device)
                updateLibrary(start, cards, membership = membership)
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            if (error is RemoteFailure && error.sessionExpired) expireSession(remote, device)
        }
    }
}
