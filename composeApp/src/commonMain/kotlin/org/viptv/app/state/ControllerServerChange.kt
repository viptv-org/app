package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.viptv.app.connection.*

data class KeptServer(val origin: String?, val device: Boolean, val restricted: Boolean) {
    val name: String? get() = origin?.substringAfter("://")?.trimEnd('/')
}

internal class HeldSession(val server: KeptServer, state: ApplicationState, val remote: RemoteConnection?, val device: LocalConnection?,
    val updateServer: String?, val offlineStart: Boolean, val offlineLanding: Boolean, val persistenceWarning: String?, val unsentProgress: ProgressWrite?,
    val readingLibrary: Boolean) {
    var state = state
        private set
    var signIn: SignInStore? = null
    var releasing = false

    fun holds(session: SessionOwner) = session == SessionOwner(remote, device, state.selectedProfile)

    fun update(session: SessionOwner, change: (ApplicationState) -> ApplicationState) { if (holds(session)) state = change(state) }
}

internal const val LOCAL_NOT_SAVED = "This connection could not be remembered. Choose local mode again after restarting."
internal const val LOCAL_NOT_OPENED = "Could not open VIPTV's data on this device. Check for free space and try again."

private val ApplicationState.selectedKids: Boolean?
    get() = profileManagement?.profiles?.find { it.id == selectedProfile }?.kids

internal val ApplicationState.lastProfileRecord: Profile?
    get() = profiles.find { it.id == selectedProfile }?.copy(kids = selectedKids)

fun ApplicationController.changeServer() {
    val before = mutable.value
    if (heldSession.value != null || connection == null && local == null && !before.starting && !before.startupRetryable && !offlineStart) return
    val restricted = local == null && (before.selectedKids ?: (kidsLast.value != false))
    val held = HeldSession(KeptServer(connection?.origin ?: savedServer, local != null, restricted), before, connection, local,
        updateServer, offlineStart, offlineLanding, localPersistenceWarning, pendingProgress, libraryHydration?.isActive == true)
    stopSessionWork()
    progressRetryJob?.cancel(); progressRetryJob = null; pendingProgress = null
    localProgressRetryJob?.cancel(); localProgressRetryJob = null
    generation++; job?.cancel(); job = null
    connection = null; local = null; localPersistenceWarning = null
    cancelDetailSourcePreview()
    backend.answered()
    heldSession.value = held
    mutable.value = ApplicationState()
}

fun ApplicationController.returnToServer() {
    val held = heldSession.value?.takeUnless { it.releasing } ?: return
    cancelDevicePairing()
    signInChallenge = null
    val abandoned = connection
    val opened = local
    generation++; job?.cancel(); job = null
    heldSession.value = null
    updateServer = held.updateServer
    connection = held.remote.takeUnless { held.state.starting }; local = held.device
    localPersistenceWarning = held.persistenceWarning
    abandoned?.close(); opened?.close()
    if (held.state.starting) {
        mutable.value = ApplicationState(starting = true)
        restore(startupDatabase)
        return
    }
    offlineStart = held.offlineStart
    offlineLanding = held.offlineLanding
    pendingProgress = held.unsentProgress
    val lost = held.state.backendUnreachableSince != null
    backend.answered()
    if (lost) backend.unreachable()
    if (held.remote != null) downloadEngine?.serverReachable(!lost)
    mutable.value = withConnectivity(held.state.settled { mutationJobs[it]?.isActive == true })
    refreshCastSender()
    if (pendingProgress != null) retryProgress()
    when {
        offlineStart -> reconnect()
        held.state.startupRetryable -> scheduleStartupRetry()
        else -> resumeHeld(held, lost)
    }
}

private fun ApplicationController.resumeHeld(held: HeldSession, lost: Boolean) {
    if (lost) probeBackend() else checkServer()
    if (held.readingLibrary) readLibrary()
    val screen = held.state.screen
    if (screen in serverPages && (held.state.busy || held.state.listAwaiting(screen))) navigate(screen, record = false)
    else if (!lost) requestQuiet(QuietWork.Refresh)
}

private fun ApplicationState.settled(running: (MutationTarget) -> Boolean): ApplicationState = copy(busy = false,
    mutations = mutations.keeping(running), savedOverrides = savedOverrides.filterKeys { running(MutationTarget(MutationKind.MyList, it)) }, pendingAction = null,
    parentTitles = parentTitles.takeUnless { busy }, openingSource = null, findingSources = false, playback = null, playbackFailure = null, settingsReturnsToPlayer = false,
    liveReconnecting = false, liveGuideLoading = false, nextEpisodeLoading = false, homeRowBusy = emptySet(),
    detailLoadingOffset = null, offlineRetrying = false, householdPinTitle = null)

internal fun ApplicationController.signInStore(): RemoteSessionStore =
    heldSession.value?.let { held -> SignInStore(sessionStore).also { held.signIn = it } } ?: sessionStore

internal suspend fun ApplicationController.releaseHeldSession(localVault: Boolean = false) {
    currentCoroutineContext().ensureActive()
    val held = heldSession.value ?: return
    held.releasing = true
    withContext(NonCancellable) {
        finishWrites(signOutTimeoutMillis)
        held.remote?.retire()
        held.device?.close()
        val kept = held.remote?.server ?: held.server.origin?.let { ServerIdentity.of(it) }
        val sameServer = !localVault && kept != null && connection?.server?.sameServer(kept) == true
        if (!sameServer) forgetAllDeviceMemory()
        try {
            withNativeSessionStoreLock(sessionStore) {
                if (localVault) { sessionStore.clear(); sessionStore.rememberLocalConnection() }
                else held.signIn?.commit()
            }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) {
            localPersistenceWarning = if (localVault) LOCAL_NOT_SAVED else SESSION_NOT_SAVED
            if (!localVault) try { withNativeSessionStoreLock(sessionStore) { sessionStore.clear() } }
                catch (error: CancellationException) { throw error }
                catch (_: Exception) { }
        }
        if (heldSession.value === held) heldSession.value = null
    }
}

internal fun ApplicationController.dropHeldSession() {
    val held = heldSession.value ?: return
    heldSession.value = null
    held.remote?.close()
    held.device?.close()
}

internal suspend fun ApplicationController.saveLastProfile(profile: Profile) {
    saveKidsLast(local == null && launchOrigin() == null && profile.kids != false)
    try { sessionStore.saveLastProfile(profile) } catch (error: CancellationException) { throw error } catch (_: Exception) { }
}

internal suspend fun ApplicationController.readLastProfile(): Profile? =
    try { sessionStore.lastProfile() } catch (error: CancellationException) { throw error } catch (_: Exception) { null }
