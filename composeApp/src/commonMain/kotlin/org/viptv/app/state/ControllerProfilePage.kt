package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import org.viptv.app.connection.*

fun ApplicationController.refreshProfilePage() = runOnce("Profile") {
    val profile = mutable.value.selectedProfile ?: throw LocalFailure("Choose a profile first.")
    val remote = connection
    val owner = generation
    loadPreferences()
    if (remote != null) {
        val management = remote.profileManagement()
        val controls = loadParentControls(remote, management)
        val approvals = if (management.profiles.any { it.id == profile && it.kids }) remote.approvalCount(profile) else null
        if (connection === remote && generation == owner && mutable.value.selectedProfile == profile)
            updateState { next -> next.copy(profiles = management.cards(), profileManagement = management,
                parentSettings = management, parentControls = controls, profileApprovals = approvals) }
    }
}

fun ApplicationController.saveProfileName(name: String, pin: String, householdPin: String = "") =
    pageWrite(profileMutationTarget(PROFILE_RENAME)) {
    val id = mutable.value.selectedProfile ?: throw LocalFailure("Choose a profile first.")
    val trimmed = name.trim()
    if (trimmed.isEmpty()) throw LocalFailure("Enter a name for this profile.")
    val remote = connection
    unlockHousehold(remote, householdPin)
    if (local != null) requireNotNull(local).renameProfile(id, trimmed, pin) else requireNotNull(remote).renameProfile(id, trimmed)
    finishProfilePageSave()
}

fun ApplicationController.setSelectedProfileAvatar(style: String, choice: Int, pin: String, householdPin: String = "") {
    val id = mutable.value.selectedProfile ?: return
    val revert = showAvatarAt(id, style, choice)
    pageWrite(profileMutationTarget(PROFILE_AVATAR)) {
        try {
            val remote = connection
            unlockHousehold(remote, householdPin)
            if (local != null) requireNotNull(local).setProfileAvatar(id, style, choice, pin)
            else requireNotNull(remote).setProfileAvatar(id, style, choice)
            finishProfilePageSave()
        } catch (error: Exception) {
            if (error !is CancellationException) updateState(revert)
            throw error
        }
    }
}

fun ApplicationController.setSelectedProfilePin(oldPin: String, newPin: String) =
    pageWrite(profileMutationTarget(PROFILE_PIN)) {
    val id = mutable.value.selectedProfile ?: throw LocalFailure("Choose a profile first.")
    val device = local ?: throw LocalFailure("This server uses a household PIN. Open Parental controls to manage it.")
    device.setProfilePin(id, oldPin, newPin)
    finishProfilePageSave()
}

fun ApplicationController.saveProfileKids(policy: KidsPolicy, pin: String) = pageWrite(profileMutationTarget(PROFILE_LIMITS)) {
    val id = mutable.value.selectedProfile ?: throw LocalFailure("Choose a profile first.")
    val remote = connection ?: throw LocalFailure("Connect to your account to manage kids restrictions.")
    if (policy.max_age !in 0..17) throw LocalFailure("Choose an age between 0 and 17.")
    val parent = (mutable.value.profileManagement ?: remote.profileManagement()).parent
    if (policy.enabled && !parent.pin_configured) throw LocalFailure("Set a household PIN before turning on Kids profile.")
    if (parent.pin_configured && !parent.unlocked && pin.isNotEmpty()) {
        if (!validParentPin(pin)) throw LocalFailure("Enter the household PIN to change this profile’s limits.")
        remote.unlockParent(pin)
    }
    val owner = generation
    if (mutable.value.selectedProfile == id) invalidatePolicyContent()
    val written = remote.saveKidsPolicy(id, policy)
    val approvals = if (policy.enabled) remote.approvalCount(id) else null
    val snapshot = remote.bootstrapWholeHome()
    if (connection === remote && generation == owner) {
        refreshSnapshot(snapshot)
        updateState { next -> next.copy(profileApprovals = approvals,
            parentControls = next.parentControls + (id to (next.parentControls[id] ?: ParentProfileControls()).copy(policy = written)),
            profilePageSaved = next.profilePageSaved + 1) }
    }
}

fun ApplicationController.deleteSelectedProfile(pin: String, householdPin: String = "") =
    pageWrite(profileMutationTarget(PROFILE_DELETE)) {
    val id = mutable.value.selectedProfile ?: throw LocalFailure("Choose a profile first.")
    val remote = connection
    unlockHousehold(remote, householdPin)
    if (local != null) requireNotNull(local).deleteProfile(id, pin) else requireNotNull(remote).deleteProfile(id)
    forgetProfileMemory(id)
    val next = local?.bootstrap() ?: requireNotNull(connection).bootstrap()
    progressJob?.cancel(); subtitleDiscovery?.cancel(); liveGuideJob?.cancel(); liveGuideBatchJob?.cancel()
    cancelLiveFavoriteMutations()
    releaseRemotePlayback()?.join()
    accept(next, screen = Screen.Profiles)
    updateState { current -> current.copy(managingProfiles = true) }
}

private fun ApplicationController.pageWrite(target: MutationTarget, operation: suspend () -> Unit) = run {
    updateState { it.copy(mutations = it.mutations.starting(target)) }
    try { operation() } finally { updateState { it.copy(mutations = it.mutations.settled(target)) } }
}

internal suspend fun ApplicationController.unlockHousehold(remote: RemoteConnection?, pin: String) {
    if (remote == null || pin.isEmpty()) return
    if (!validParentPin(pin)) throw LocalFailure("Enter a PIN with 4 to 8 digits.")
    remote.unlockParent(pin)
}

private suspend fun ApplicationController.finishProfilePageSave() {
    val remote = connection
    val device = local
    val next = device?.bootstrap() ?: requireNotNull(remote).bootstrap()
    if (connection === remote && local === device)
        updateState { current -> current.copy(profiles = next.profiles, profileManagement = next.profileManagement,
            profilePageSaved = current.profilePageSaved + 1) }
}

private suspend fun RemoteConnection.approvalCount(profile: String): Int? =
    try { approvedTitles(profile).size } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
