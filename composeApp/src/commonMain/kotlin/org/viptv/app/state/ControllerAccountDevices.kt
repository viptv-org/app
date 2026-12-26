package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import org.viptv.app.connection.*
import org.viptv.app.features.settings.DEVICES_RESTRICTED_NOTE
import org.viptv.app.features.settings.displayName

fun ApplicationController.refreshAccountDevices() = runOnce("Devices") { loadAccountDevices() }

private suspend fun ApplicationController.loadAccountDevices() {
    val remote = requireNotNull(connection)
    val owner = generation
    val snapshot = accountDeviceRequest { it.accountDevices() }
    if (connection === remote && generation == owner)
        updateState { next -> next.copy(accountDevices = snapshot.withoutSignedOut(signedOutDevices)) }
}

fun ApplicationController.renameDevice(id: String, name: String) =
    mutate(MutationTarget(MutationKind.Account, renameDeviceTarget(id)), message = ::renameFailureMessage) {
        val remote = requireNotNull(connection)
        val renamed = try { accountDeviceWrite { it.renameDevice(id, name) } }
        catch (failure: RemoteFailure) {
            if (failure.status == 404 && connection === remote) {
                updateState { next -> next.copy(accountDevices = next.accountDevices?.without { it.id == id }) }
                reloadDevicesQuietly()
            }
            throw failure
        }
        if (connection === remote) updateState { next -> next.copy(accountDevices = next.accountDevices?.let { devices ->
            devices.copy(devices = devices.devices.map { if (it.id == id) renamed.copy(current = it.current) else it }) }) }
    }

fun ApplicationController.signOutDevice(id: String) {
    val device = mutable.value.accountDevices?.devices?.singleOrNull { it.id == id }
    val label = device?.displayName() ?: "this device"
    mutate(MutationTarget(MutationKind.Account, signOutDeviceTarget(id)),
        message = { failure -> deviceWriteMessage(failure) ?: couldNot("Could not sign out $label.", failure) },
        ownsControllerJob = true) {
        if (device == null) throw LocalFailure("Refresh the device list and try again.")
        if (device.current || !device.can_sign_out) throw LocalFailure("Use Sign out to leave this browser.")
        val remote = requireNotNull(connection)
        try { accountDeviceWrite { it.signOutDevice(id) } }
        catch (failure: RemoteFailure) { if (failure.status != 404) throw failure }
        if (connection !== remote) return@mutate
        signedOutDevices += id
        updateState { next -> next.copy(accountDevices = next.accountDevices?.without { it.id == id }) }
        reloadDevicesQuietly()
    }
}

fun ApplicationController.signOutOtherDevices() = mutate(MutationTarget(MutationKind.Account, SIGN_OUT_OTHERS_TARGET),
    message = { failure -> deviceWriteMessage(failure) ?: couldNot("Could not sign out the other devices.", failure) },
    ownsControllerJob = true) {
    val devices = mutable.value.accountDevices
    if (devices?.can_sign_out_others != true) throw LocalFailure("Refresh the device list and try again.")
    val remote = requireNotNull(connection)
    accountDeviceWrite { it.signOutOtherDevices() }
    if (connection !== remote) return@mutate
    signedOutDevices += devices.devices.filterNot { it.current }.map { it.id }
    updateState { next -> next.copy(accountDevices = next.accountDevices?.without { !it.current }) }
    reloadDevicesQuietly()
}

fun ApplicationController.signOutAllDevices() = mutate(MutationTarget(MutationKind.Account, SIGN_OUT_ALL_TARGET),
    message = { failure -> (failure as? LocalFailure)?.message ?: failureMessage(failure) },
    ownsControllerJob = true) {
    if (mutable.value.accountDevices?.can_sign_out_all != true) throw LocalFailure("Refresh the device list and try again.")
    val remote = requireNotNull(connection)
    val owner = generation
    accountDeviceWrite { it.signOutAllDevices() }
    if (connection === remote && generation == owner) {
        forgetAllDeviceMemory()
        disconnect()
    }
}

internal fun signOutDeviceTarget(id: String) = "Sign out device $id"
internal fun renameDeviceTarget(id: String) = "Rename device $id"
internal const val SIGN_OUT_ALL_TARGET = "Sign out of all devices"
internal const val SIGN_OUT_OTHERS_TARGET = "Sign out all other devices"

private fun AccountDevices.without(drop: (AccountDevice) -> Boolean) = copy(devices = devices.filterNot(drop))

private fun AccountDevices.withoutSignedOut(gone: Set<String>) =
    if (gone.isEmpty()) this else without { !it.current && it.id in gone }

private fun deviceWriteMessage(failure: Exception): String? = when {
    failure is LocalFailure -> failure.message
    failure is RemoteFailure && failure.status == 403 && failure.code == "parent_required" -> DEVICES_RESTRICTED_NOTE
    failure is RemoteFailure && failure.status == 403 -> failure.message
    else -> null
}

private fun renameFailureMessage(failure: Exception): String = deviceWriteMessage(failure) ?: when ((failure as? RemoteFailure)?.status) {
    400 -> "Use 1 to 80 characters."
    404 -> "This device is no longer signed in."
    else -> couldNot("Could not rename the device.", failure)
}

private suspend fun ApplicationController.reloadDevicesQuietly() {
    val remote = connection ?: return
    val fresh = try { remote.accountDevices() }
    catch (error: CancellationException) { throw error }
    catch (_: Exception) { return }
    if (connection === remote) updateState { next -> next.copy(accountDevices = fresh.withoutSignedOut(signedOutDevices)) }
}

private suspend fun <T> ApplicationController.accountDeviceWrite(operation: suspend (RemoteConnection) -> T): T {
    val remote = requireNotNull(connection)
    try { return operation(remote) }
    catch (failure: RemoteFailure) {
        if (failure.status == 403 && connection === remote) reloadDevicesQuietly()
        throw failure
    }
}

private suspend fun <T> ApplicationController.accountDeviceRequest(operation: suspend (RemoteConnection) -> T): T {
    val remote = requireNotNull(connection)
    try { return operation(remote) }
    catch (failure: RemoteFailure) {
        if (failure.status == 403 && connection === remote)
            updateState { next -> next.copy(accountDevices = null) }
        throw failure
    }
}
