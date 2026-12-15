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
    updateState { state -> state.copy(addons = result.addons, addonsLoaded = true, addonLogos = result.logos, enabledAddonIds = result.enabled, profileConfiguration = result.profileConfiguration,
        configurableAddons = result.configurable, addonsReorderable = result.reorderable,
        browseControls = state.browseControls.takeIf { keepBrowse },
        discoveryMediaTypes = state.discoveryMediaTypes.takeIf { keepBrowse },
        browseCards = if (keepBrowse) state.browseCards else emptyList(),
        browseNext = state.browseNext.takeIf { keepBrowse }) }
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
        if (openInBrowser) browserOpen(link.url)
    }
}

fun ApplicationController.dismissAddonConfigure() { updateState { it.copy(addonConfigure = null) } }

const val ADDON_CONFIGURE_FAILURE = "Couldn’t get the configure link."

internal fun ApplicationController.startBrowsingConfiguration(profile: String) {
    val device = local
    val remote = connection
    val version = beginDiscoveryMediaTypesRefresh()
    scope.launch {
        val result = try {
            device?.profileConfiguration(profile) ?: remote?.profileConfiguration(profile)
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { null }
        val controls = fetchDiscoveryControls(device, remote, profile)
        if (mutable.value.selectedProfile != profile || connection !== remote || local !== device) return@launch
        val freshTypes = controls?.availableTypes()
        updateState { state ->
            val superseded = synchronized(discoveryMediaTypesGate) { discoveryMediaTypesVersion != version }
            state.copy(
                profileConfiguration = result,
                discoveryMediaTypes = if (superseded) state.discoveryMediaTypes else freshTypes,
            )
        }
        leaveAnimeIfUnavailable()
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
    val home = try {
        owner.device?.refreshHome(profile) ?: requireNotNull(owner.remote).bootstrap().home
    } catch (error: Exception) { owner.requireCurrent(this); throw error }
    owner.requireCurrent(this)
    updateState { next -> next.copy(home = home) }
}

fun ApplicationController.installAddon(url: String) = installAddon(url) {}

internal const val ADDON_INSTALL_TARGET = "Install add-on"

fun ApplicationController.installAddon(url: String, completion: (Boolean) -> Unit) {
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
        message = { error -> report(false); failureMessage(error) ?: COULD_NOT_SAVE },
        ownsControllerJob = true) {
        markAddonOperation()
        val owner = AddonOperationOwner(generation, device, remote, profile, currentCoroutineContext()[Job])
        try {
            val selected = profile ?: throw LocalFailure("Choose a profile first.")
            if (device != null) device.commitAddonInstallation(selected, url)
            else requireNotNull(remote).installAddon(selected, url)
            owner.requireCurrent(this)
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            // A replaced or cancelled operation must not publish a late failure: requireCurrent throws
            // CancellationException instead, which mutate settles silently.
            owner.requireCurrent(this)
            throw error
        }
        report(true)
        loadAddons(owner)
        updateAddonHome(owner)
        refreshDiscoveryMediaTypes(owner)
        loadSourceIntegrations(owner)
        reloadLiveIfVisible()
    }
}

fun ApplicationController.toggleAddon(id: String, enabled: Boolean) {
    val before = mutable.value
    mutate(MutationTarget(MutationKind.Addon, id),
        optimistic = { state -> state.copy(enabledAddonIds = if (enabled) state.enabledAddonIds + id else state.enabledAddonIds - id) },
        revert = { it.copy(enabledAddonIds = before.enabledAddonIds) },
        ownsControllerJob = true) {
        val owner = beginAddonOperation()
        val profile = requireNotNull(owner.profile)
        if (owner.device != null) owner.device.setAddonEnabled(profile, id, enabled)
        else requireNotNull(owner.remote).setAddonEnabled(profile, id, enabled)
        owner.requireCurrent(this)
        loadAddons(owner)
        updateAddonHome(owner)
        refreshDiscoveryMediaTypes(owner)
        loadSourceIntegrations(owner)
        reloadLiveIfVisible()
    }
}

fun ApplicationController.removeAddon(id: String) {
    val before = mutable.value
    mutate(MutationTarget(MutationKind.Addon, id),
        optimistic = { state -> state.copy(addons = state.addons.filterNot { it.id == id },
            enabledAddonIds = state.enabledAddonIds - id) },
        revert = { it.copy(addons = before.addons, enabledAddonIds = before.enabledAddonIds) },
        ownsControllerJob = true) {
        val owner = beginAddonOperation()
        if (owner.device != null) owner.device.removeAddon(id) else requireNotNull(owner.remote).removeAddon(id)
        owner.requireCurrent(this)
        loadAddons(owner)
        updateAddonHome(owner)
        refreshDiscoveryMediaTypes(owner)
        loadSourceIntegrations(owner)
        reloadLiveIfVisible()
    }
}

internal val ADDON_ORDER_TARGET = MutationTarget(MutationKind.Addon, "Add-on order")
internal const val ADDON_ORDER_FAILURE = "Couldn’t save the add-on order. Try again."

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
        message = { ADDON_ORDER_FAILURE },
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
        updateAddonHome(owner)
        refreshDiscoveryMediaTypes(owner)
        loadSourceIntegrations(owner)
        reloadLiveIfVisible()
    }
}
