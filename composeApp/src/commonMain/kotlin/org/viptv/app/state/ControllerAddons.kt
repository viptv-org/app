package org.viptv.app.state

import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import org.viptv.app.connection.*
import org.viptv.engine.wire.IntegrationConnection

internal suspend fun ApplicationController.loadAddons(operation: AddonOperationOwner? = null) {
    val owner = operation ?: addonOperationOwner()
    owner.requireCurrent(this)
    val profile = owner.profile ?: throw LocalFailure("Choose a profile first.")
    val result = try {
        val device = owner.device
        if (device != null) {
            val addons = device.addons()
            owner.requireCurrent(this)
            val enabled = device.enabledAddons(profile)
            owner.requireCurrent(this)
            val configuration = device.profileConfiguration(profile)
            RemoteAddons(addons, enabled, configuration, reorderable = device.addonsReorderable)
        } else requireNotNull(owner.remote).addons(profile)
    } catch (error: Exception) { owner.requireCurrent(this); throw error }
    owner.requireCurrent(this)
    publishAddons(result, refreshDiscovery = false)
}

private fun ApplicationController.leaveAnimeIfUnavailable() {
    if (mutable.value.screen == Screen.Anime && !mutable.value.animeAvailable) navigate(Screen.Home, record = false)
}

internal fun ApplicationController.publishAddons(result: RemoteAddons, keepBrowse: Boolean = false, refreshDiscovery: Boolean = !keepBrowse) {
    updateState { state -> state.copy(addons = result.addons, addonsLoaded = true, addonLogos = result.logos, addonTracking = result.tracking,
        enabledAddonIds = result.enabled, profileConfiguration = result.profileConfiguration,
        profileConfigurationRead = partRead(result.profileConfiguration),
        configurableAddons = result.configurable, addonsReorderable = result.reorderable,
        browseControls = state.browseControls.takeIf { keepBrowse },
        discoveryMediaTypes = state.discoveryMediaTypes.takeIf { keepBrowse }).let { if (keepBrowse) it else it.awaitingBrowse() } }
    leaveAnimeIfUnavailable()
    if (refreshDiscovery) mutable.value.selectedProfile?.let { startDiscoveryMediaTypesRefresh(it) }
}

// Phone, tablet, desktop and web open the add-on's configure page in the browser; TV asks for the link to show it as a QR code.
fun ApplicationController.configureAddon(addon: String, openInBrowser: Boolean = true) {
    val state = mutable.value
    val name = state.addons.firstOrNull { it.id == addon }?.name ?: addon
    updateState { it.copy(addonConfigure = AddonConfigureRequest(addon, name)) }
    scope.launch {
        val link = try {
            requireNotNull(connection) { "This add-on is not on a server connection." }.addonConfigureLink(addon)
        } catch (error: CancellationException) { throw error } catch (error: Exception) {
            updateState { current -> current.copy(addonConfigure = current.addonConfigure?.copy(failure = error.message ?: ADDON_CONFIGURE_FAILURE)) }
            return@launch
        }
        if (mutable.value.addonConfigure?.addon == addon) updateState { current ->
            current.copy(addonConfigure = current.addonConfigure?.copy(link = link.url, expiresInSeconds = link.expiresInSeconds))
        }
        if (openInBrowser) try { browserOpen(link.url) } catch (error: Exception) {
            val failure = "${failureMessage(error) ?: ADDON_CONFIGURE_FAILURE}\n${link.url}"
            if (mutable.value.addonConfigure?.addon == addon) updateState { current ->
                current.copy(addonConfigure = current.addonConfigure?.copy(failure = failure))
            }
        }
    }
}

fun ApplicationController.dismissAddonConfigure() { updateState { it.copy(addonConfigure = null) } }

const val ADDON_CONFIGURE_FAILURE = "Couldn’t get the configure link."

internal fun ApplicationController.startBrowsingConfiguration(profile: String) {
    val device = local
    val remote = connection
    val version = beginDiscoveryMediaTypesRefresh()
    scope.launch {
        val result = try { readOr(null) { device?.profileConfiguration(profile) ?: remote?.profileConfiguration(profile) } }
            catch (_: RemoteFailure) { return@launch expireSession(remote, device) }
        val controls = fetchDiscoveryControls(device, remote, profile)
        if (mutable.value.selectedProfile != profile || connection !== remote || local !== device) return@launch
        val freshTypes = controls?.availableTypes()
        updateState { state ->
            val superseded = synchronized(discoveryMediaTypesGate) { discoveryMediaTypesVersion != version }
            state.withProfileConfiguration(result).copy(
                discoveryMediaTypes = if (superseded || result == null && freshTypes == null) state.discoveryMediaTypes else freshTypes,
            )
        }
        leaveAnimeIfUnavailable()
    }
}

private fun ApplicationState.withProfileConfiguration(read: org.viptv.engine.wire.ProfileConfiguration?) =
    copy(profileConfiguration = read ?: profileConfiguration, profileConfigurationRead = partRead(read))

fun ApplicationController.askForProfileConfiguration() = askOnce("Profile configuration") {
    val remote = connection ?: return@askOnce null
    val profile = mutable.value.selectedProfile ?: return@askOnce null
    updateState { it.copy(profileConfigurationRead = it.profileConfigurationRead.askedAgain()) }
    scope.launch {
        val read = try { readOr(null) { remote.profileConfiguration(profile) } }
            catch (_: RemoteFailure) { return@launch expireSession(remote, null) }
        if (connection === remote && mutable.value.selectedProfile == profile) updateState { it.withProfileConfiguration(read) }
    }
}

private const val DEFAULT_DISCOVERY_PROBE_TYPE = "movie"

internal fun ApplicationController.beginDiscoveryMediaTypesRefresh(): Long =
    synchronized(discoveryMediaTypesGate) {
        discoveryMediaTypesJob?.cancel()
        discoveryMediaTypesJob = null
        ++discoveryMediaTypesVersion
    }

internal fun ApplicationController.cancelDiscoveryMediaTypesRefresh() {
    synchronized(discoveryMediaTypesGate) {
        discoveryMediaTypesJob?.cancel()
        discoveryMediaTypesJob = null
        ++discoveryMediaTypesVersion
    }
}

internal suspend fun fetchDiscoveryControls(
    device: LocalConnection?,
    remote: RemoteConnection?,
    profile: String,
): DiscoveryControls? = try {
    device?.discoveryControls(profile, DEFAULT_DISCOVERY_PROBE_TYPE)
        ?: remote?.discoveryControls(DEFAULT_DISCOVERY_PROBE_TYPE)
} catch (error: CancellationException) {
    throw error
} catch (_: Exception) {
    null
}

internal fun ApplicationController.publishDiscoveryMediaTypes(version: Long, types: List<String>) {
    if (synchronized(discoveryMediaTypesGate) { discoveryMediaTypesVersion != version }) return
    updateState { it.copy(discoveryMediaTypes = types) }
    leaveAnimeIfUnavailable()
}

internal fun ApplicationController.startDiscoveryMediaTypesRefresh(profile: String) {
    val device = local
    val remote = connection
    if (device == null && remote == null) return
    var version = 0L
    val started = synchronized(discoveryMediaTypesGate) {
        discoveryMediaTypesJob?.cancel()
        version = ++discoveryMediaTypesVersion
        scope.launch(start = CoroutineStart.LAZY) {
            val controls = fetchDiscoveryControls(device, remote, profile) ?: return@launch
            if (mutable.value.selectedProfile != profile || connection !== remote || local !== device) return@launch
            publishDiscoveryMediaTypes(version, controls.availableTypes())
        }.also { discoveryMediaTypesJob = it }
    }
    started.start()
}

internal suspend fun ApplicationController.refreshDiscoveryMediaTypes(operation: AddonOperationOwner? = null) {
    val owner = operation ?: addonOperationOwner()
    owner.requireCurrent(this)
    val profile = owner.profile ?: return
    val version = beginDiscoveryMediaTypesRefresh()
    val controls = fetchDiscoveryControls(owner.device, owner.remote, profile) ?: return
    owner.requireCurrent(this)
    publishDiscoveryMediaTypes(version, controls.availableTypes())
}

fun ApplicationController.refreshAddons() = run {
    val owner = beginAddonOperation()
    loadAddons(owner); refreshDiscoveryMediaTypes(owner); loadSourceIntegrations(owner); loadPreferences(owner)
}

fun ApplicationController.refreshAddonConfiguration() = run {
    val owner = beginAddonOperation()
    loadAddons(owner); refreshDiscoveryMediaTypes(owner); loadSourceIntegrations(owner)
}

internal suspend fun ApplicationController.updateAddonHome(operation: AddonOperationOwner? = null) {
    val owner = operation ?: addonOperationOwner()
    owner.requireCurrent(this)
    val profile = owner.profile ?: throw LocalFailure("Choose a profile first.")
    val (read, whole, continuation) = try {
        owner.device?.let { Triple(it.refreshHome(profile), true, continuationShown(it, profile)) }
            ?: requireNotNull(owner.remote).bootstrapWholeHome().let { Triple(it.home, it.homeWhole, it.continuation) }
    } catch (error: Exception) { owner.requireCurrent(this); throw error }
    owner.requireCurrent(this)
    val home = homeReadAgain(read, whole, stay = false)
    updateState { next -> next.copy(home = home) }
    adoptContinuation(continuation)
}

fun ApplicationController.installAddon(url: String) = installAddon(url, null) {}

internal const val ADDON_INSTALL_TARGET = "Install add-on"
internal const val ADDON_TRACKING_FAILURE = "Couldn't change watch activity sharing."
internal const val ADDON_TRACKING_KIDS_BLOCKED = "Watch activity isn't shared from kids profiles."
internal const val ADDON_TRACKING_CHANGED = "This add-on's watch activity scope changed. Check it, then try again."
internal const val ADDON_TRACKING_SCOPE_CHANGED = "This add-on's watch activity scope changed. Check it again before installing."

internal fun addonTrackingTarget(addonId: String) = MutationTarget(MutationKind.Addon, "tracking:$addonId")

internal fun addonInstallFailureMessage(error: Exception): String = when {
    error is RemoteFailure && error.code == "tracking_kids_blocked" -> ADDON_TRACKING_KIDS_BLOCKED
    error is RemoteFailure && error.code == "tracking_scope_changed" -> ADDON_TRACKING_SCOPE_CHANGED
    else -> couldNot("Could not install this add-on.", error)
}

suspend fun ApplicationController.previewAddon(url: String): AddonInstallPreview? {
    val remote = connection.takeIf { local == null } ?: return null
    val owner = addonOperationOwner()
    val preview = try {
        remote.previewAddon(url.trim())
    } catch (error: RemoteFailure) {
        if (error.status == 404) return null
        throw error
    }
    owner.requireCurrent(this)
    return preview
}

fun ApplicationController.installAddon(url: String, completion: (Boolean) -> Unit) =
    installAddon(url, null, completion)

fun ApplicationController.installAddon(url: String, consent: AddonInstallConsent?, completion: (Boolean) -> Unit) {
    val target = MutationTarget(MutationKind.Addon, ADDON_INSTALL_TARGET)
    // Another operation owns the controller job; a submission must not cancel or replace it.
    if (mutable.value.busy || mutable.value.mutations.isPending(target)) { completion(false); return }
    val device = local
    val remote = connection
    val profile = mutable.value.selectedProfile
    var reported = false
    fun report(success: Boolean) { if (!reported) { reported = true; completion(success) } else Unit }
    mutate(target,
        revert = { report(false); it },
        message = { error -> report(false); addonInstallFailureMessage(error) },
        ownsControllerJob = true) {
        markAddonOperation()
        val owner = AddonOperationOwner(generation, device, remote, profile, currentCoroutineContext()[Job])
        try {
            val selected = profile ?: throw LocalFailure("Choose a profile first.")
            if (device != null) device.commitAddonInstallation(selected, url)
            else requireNotNull(remote).installAddon(selected, url, consent)
            owner.requireCurrent(this)
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            // A replaced or cancelled operation must not publish a late failure: requireCurrent throws
            // CancellationException instead, which mutate settles silently.
            owner.requireCurrent(this)
            throw error
        }
        report(true)
        showSavedAddons(owner)
    }
}

/** The add-ons are saved: what cannot be read again after that is the page's own failure, with its Retry. */
private suspend fun ApplicationController.showSavedAddons(owner: AddonOperationOwner, listRead: Boolean = false) {
    try {
        if (!listRead) loadAddons(owner)
        updateAddonHome(owner)
        refreshDiscoveryMediaTypes(owner)
        loadSourceIntegrations(owner)
        reloadLiveIfVisible()
    } catch (error: CancellationException) { throw error }
    catch (error: Exception) {
        owner.requireCurrent(this)
        if (error is RemoteFailure && error.sessionExpired) throw error
        updateState { it.copy(error = failureMessage(error)) }
    }
}

private fun AddonTrackingStatus.optimisticConsent(consented: Boolean?, nativeOverlapOptIn: Boolean?): AddonTrackingStatus {
    if (!tracking || kids) return this
    val nextConsented = consented ?: if (nativeOverlapOptIn == true) true else this.consented
    val nextOptIn = when {
        consented == false -> false
        nativeOverlapOptIn != null -> nativeOverlapOptIn
        else -> this.nativeOverlapOptIn
    }
    val nextState = when {
        kids -> AddonTrackingState.KidsBlocked
        !profileEnabled -> AddonTrackingState.ProfileDisabled
        overlap.linked && !nextOptIn -> AddonTrackingState.NativeOverlapPaused
        !nextConsented -> AddonTrackingState.NotSharing
        else -> AddonTrackingState.Active
    }
    return copy(
        state = nextState,
        dispatch = nextState == AddonTrackingState.Active,
        consented = nextConsented,
        nativeOverlapOptIn = nextOptIn,
        consent = consent.copy(
            granted = nextConsented,
            stored = nextConsented,
            needsReconsent = false,
            coversCurrentScope = nextConsented,
            scopeFingerprint = if (nextConsented) scopeFingerprint ?: consent.scopeFingerprint else consent.scopeFingerprint,
            nativeOverlapOptIn = nextOptIn,
        ),
        overlap = overlap.copy(optIn = nextOptIn, dispatchAllowed = !overlap.linked || nextOptIn),
    )
}

private fun AddonTrackingStatus.optimisticProfileEnabled(enabled: Boolean): AddonTrackingStatus {
    if (!tracking) return this
    val nextState = when {
        kids -> AddonTrackingState.KidsBlocked
        !enabled -> AddonTrackingState.ProfileDisabled
        consent.needsReconsent -> AddonTrackingState.NeedsReconsent
        overlap.linked && !nativeOverlapOptIn -> AddonTrackingState.NativeOverlapPaused
        !consented -> AddonTrackingState.NotSharing
        else -> AddonTrackingState.Active
    }
    return copy(profileEnabled = enabled, state = nextState, dispatch = nextState == AddonTrackingState.Active)
}

fun ApplicationController.setAddonTrackingConsent(addonId: String, consented: Boolean? = null, nativeOverlapOptIn: Boolean? = null) {
    if (mutable.value.addonTracking[addonId]?.kids == true || local != null) return
    var shown: AddonTrackingStatus? = null
    mutate(addonTrackingTarget(addonId),
        optimistic = { state ->
            shown = state.addonTracking[addonId]
            state.withAddonTracking(addonId, shown?.optimisticConsent(consented, nativeOverlapOptIn))
        },
        revert = { state -> state.withAddonTracking(addonId, shown) },
        message = { error -> if (error is RemoteFailure && error.code == "tracking_kids_blocked") ADDON_TRACKING_KIDS_BLOCKED
            else couldNot(ADDON_TRACKING_FAILURE, error) },
        changed = ChangedElsewhere(ADDON_TRACKING_CHANGED) {
            loadAddons()
            mutable.value.addonTracking[addonId]?.let { current ->
                (consented == null || current.consented == consented) &&
                    (nativeOverlapOptIn == null || current.nativeOverlapOptIn == nativeOverlapOptIn) &&
                    !current.consent.needsReconsent
            } == true
        }) {
        val owner = addonOperationOwner()
        val profile = requireNotNull(owner.profile)
        val remote = requireNotNull(owner.remote)
        val updated = try {
            remote.setAddonTrackingConsent(profile, addonId, consented = consented, nativeOverlapOptIn = nativeOverlapOptIn,
                scopeFingerprint = shown?.scopeFingerprint)
        } catch (error: Exception) {
            owner.requireCurrent(this)
            throw error
        }
        owner.requireCurrent(this)
        updateState { state -> state.copy(addonTracking = state.addonTracking + (addonId to updated.tracking)) }
    }
}

private fun ApplicationState.withAddonTracking(addonId: String, status: AddonTrackingStatus?) =
    copy(addonTracking = if (status != null) addonTracking + (addonId to status) else addonTracking - addonId)

/** Puts the switch of one add-on back as [before] had it and keeps what has changed around it since. */
private fun ApplicationState.withAddonSwitchOf(before: ApplicationState, id: String) =
    copy(enabledAddonIds = if (id in before.enabledAddonIds) enabledAddonIds + id else enabledAddonIds - id)
        .withAddonTracking(id, before.addonTracking[id])

internal fun addonTarget(id: String) = MutationTarget(MutationKind.Addon, id)

fun ApplicationController.toggleAddon(id: String, enabled: Boolean) {
    var before = mutable.value
    mutate(addonTarget(id),
        optimistic = { state ->
            before = state
            val updatedTracking = state.addonTracking[id]?.optimisticProfileEnabled(enabled)
            state.copy(
                enabledAddonIds = if (enabled) state.enabledAddonIds + id else state.enabledAddonIds - id,
                addonTracking = if (updatedTracking != null) state.addonTracking + (id to updatedTracking) else state.addonTracking,
            )
        },
        revert = { it.withAddonSwitchOf(before, id) },
        message = { error -> couldNot("Could not change this add-on.", error) },
        changed = ChangedElsewhere("Your add-ons were changed on another device. Retry to turn this one ${if (enabled) "on" else "off"}.") {
            val owner = addonOperationOwner()
            loadAddons(owner)
            ((id in mutable.value.enabledAddonIds) == enabled).also { same -> if (same) showSavedAddons(owner, listRead = true) }
        },
        ownsControllerJob = true) {
        val owner = beginAddonOperation()
        val profile = requireNotNull(owner.profile)
        if (owner.device != null) owner.device.setAddonEnabled(profile, id, enabled)
        else requireNotNull(owner.remote).setAddonEnabled(profile, id, enabled)
        owner.requireCurrent(this)
        showSavedAddons(owner)
    }
}

fun ApplicationController.removeAddon(id: String) {
    var before = mutable.value
    mutate(addonTarget(id),
        optimistic = { state -> before = state; state.copy(addons = state.addons.filterNot { it.id == id },
            enabledAddonIds = state.enabledAddonIds - id,
            addonTracking = state.addonTracking - id) },
        revert = { state -> state.copy(addons = state.addons.withBack(before.addons) { it.id == id }).withAddonSwitchOf(before, id) },
        message = { error -> couldNot("Could not remove this add-on.", error) },
        ownsControllerJob = true) {
        val owner = beginAddonOperation()
        if (owner.device != null) owner.device.removeAddon(id)
        else removeUnlessGone("addon_not_found") { requireNotNull(owner.remote).removeAddon(id) }
        owner.requireCurrent(this)
        showSavedAddons(owner)
    }
}

internal val ADDON_ORDER_TARGET = MutationTarget(MutationKind.Addon, "Add-on order")
internal const val ADDON_ORDER_FAILURE = "Couldn’t save the add-on order."

private fun List<IntegrationConnection>.orderedBy(ids: List<String>): List<IntegrationConnection> {
    val position = ids.withIndex().associate { (index, id) -> id to index }
    return sortedBy { position[it.id] ?: Int.MAX_VALUE }
}

fun ApplicationController.reorderAddons(orderedIds: List<String>) {
    if (!mutable.value.addonsReorderable) return
    if (mutable.value.mutations.isPending(ADDON_ORDER_TARGET)) {
        addonOrderWanted = orderedIds
        updateState { it.copy(addons = it.addons.orderedBy(orderedIds)) }
        return
    }
    var confirmed = mutable.value.addons.map { it.id }
    mutate(ADDON_ORDER_TARGET,
        optimistic = { state -> addonOrderWanted = orderedIds; state.copy(addons = state.addons.orderedBy(orderedIds)) },
        revert = { state -> addonOrderWanted = null; state.copy(addons = state.addons.orderedBy(confirmed)) },
        message = { error -> couldNot(ADDON_ORDER_FAILURE, error) },
        ownsControllerJob = true) {
        val owner = beginAddonOperation()
        var saved = confirmed
        while (true) {
            val wanted = addonOrderWanted ?: break
            if (wanted == saved) {
                loadAddons(owner)
                if (addonOrderWanted == saved) break
                addonOrderWanted?.let { latest -> updateState { it.copy(addons = it.addons.orderedBy(latest)) } }
                continue
            }
            if (owner.device != null) owner.device.reorderAddons(wanted) else requireNotNull(owner.remote).reorderAddons(wanted)
            owner.requireCurrent(this)
            saved = wanted
            confirmed = wanted
        }
        addonOrderWanted = null
        showSavedAddons(owner, listRead = true)
    }
}
