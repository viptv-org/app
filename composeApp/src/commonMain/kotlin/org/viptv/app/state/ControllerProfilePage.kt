package org.viptv.app.state

import org.viptv.app.connection.*

fun ApplicationController.refreshProfilePage() = runOnce("Profile") {
    val profile = mutable.value.selectedProfile ?: throw LocalFailure("Choose a profile first.")
    val remote = connection
    val session = sessionOwner()
    loadPreferences()
    if (remote != null) {
        val (management, controls) = readBesideWrites(MutationKind.Preference) {
            readBesideWrites(MutationKind.Profile) { remote.profileManagement().let { it to loadParentControls(remote, it) } }
        }
        val approvals = if (management.profiles.any { it.id == profile && it.kids }) remote.approvalCount(profile) else null
        if (owns(session))
            updateState { next -> withRunning(MutationKind.Preference, null, withRunning(MutationKind.Profile, null, next.copy(profiles = management.cards(),
                profileManagement = management, parentSettings = management, parentControls = controls.orKnown(next.parentControls), profileApprovals = approvals))) }
    }
}

fun ApplicationController.saveProfileName(name: String, pin: String, householdPin: String = "") = profileMutation(PROFILE_RENAME) {
    val id = mutable.value.selectedProfile ?: throw LocalFailure("Choose a profile first.")
    val trimmed = name.trim()
    if (trimmed.isEmpty()) throw LocalFailure("Enter a name for this profile.")
    val session = sessionOwner()
    unlockHousehold(session.remote, householdPin)
    if (session.local != null) session.local.renameProfile(id, trimmed, pin) else requireNotNull(session.remote).renameProfile(id, trimmed)
    finishProfilePageSave(session)
}

fun ApplicationController.setSelectedProfileAvatar(style: String, choice: Int, pin: String, householdPin: String = "") {
    val id = mutable.value.selectedProfile ?: return
    val change = avatarChange(id, style, choice)
    profileMutation(avatarAction(id), change.show, change.undo) {
        val session = sessionOwner()
        unlockHousehold(session.remote, householdPin)
        if (session.local != null) session.local.setProfileAvatar(id, style, choice, pin)
        else requireNotNull(session.remote).setProfileAvatar(id, style, choice)
        finishProfilePageSave(session)
    }
}

fun ApplicationController.setSelectedProfilePin(oldPin: String, newPin: String) = profileMutation(PROFILE_PIN) {
    val id = mutable.value.selectedProfile ?: throw LocalFailure("Choose a profile first.")
    val device = local ?: throw LocalFailure("This server uses a household PIN. Open Parental controls to manage it.")
    val session = sessionOwner()
    device.setProfilePin(id, oldPin, newPin)
    finishProfilePageSave(session)
}

fun ApplicationController.saveProfileKids(policy: KidsPolicy, pin: String, action: String = PROFILE_LIMITS) = profileMutation(action) {
    val session = sessionOwner()
    val id = session.profile ?: throw LocalFailure("Choose a profile first.")
    val remote = session.remote ?: throw LocalFailure("Connect to your account to manage kids restrictions.")
    if (policy.max_age !in 0..17) throw LocalFailure("Choose an age between 0 and 17.")
    val parent = (mutable.value.profileManagement ?: remote.profileManagement()).parent
    if (policy.enabled && !parent.pin_configured) throw LocalFailure("Set a household PIN before turning on Kids profile.")
    if (parent.pin_configured && !parent.unlocked && pin.isNotEmpty()) {
        if (!validParentPin(pin)) throw LocalFailure("Enter the household PIN to change this profile’s limits.")
        remote.unlockParent(pin)
    }
    if (owns(session)) invalidatePolicyContent()
    val written = remote.saveKidsPolicy(id, policy)
    val approvals = if (policy.enabled) remote.approvalCount(id) else null
    if (owns(session)) refreshPolicyContent(session)
    updateSession(session) { next -> next.copy(profileApprovals = approvals,
        parentControls = next.parentControls + (id to (next.parentControls[id] ?: ParentProfileControls()).copy(policy = written)),
        profilePageSaved = next.profilePageSaved + 1) }
}

fun ApplicationController.deleteSelectedProfile(pin: String, householdPin: String = "") = profileMutation(PROFILE_DELETE) {
    val id = mutable.value.selectedProfile ?: throw LocalFailure("Choose a profile first.")
    val session = sessionOwner()
    unlockHousehold(session.remote, householdPin)
    if (session.local != null) session.local.deleteProfile(id, pin) else requireNotNull(session.remote).deleteProfile(id)
    forgetProfileMemory(id)
    val next = session.bootstrap()
    if (!owns(session)) {
        updateSession(session) { it.withProfilesOf(next).copy(screen = Screen.Profiles, managingProfiles = true) }
        return@profileMutation
    }
    progressJob?.cancel(); subtitleDiscovery?.cancel(); liveGuideJob?.cancel(); liveGuideBatchJob?.cancel()
    releaseRemotePlayback()?.join()
    accept(next, screen = Screen.Profiles)
    updateState { current -> current.copy(managingProfiles = true) }
}

internal suspend fun ApplicationController.unlockHousehold(remote: RemoteConnection?, pin: String) {
    if (remote == null || pin.isEmpty()) return
    if (!validParentPin(pin)) throw LocalFailure("Enter a PIN with 4 to 8 digits.")
    remote.unlockParent(pin)
}

private suspend fun ApplicationController.finishProfilePageSave(session: SessionOwner) {
    val next = session.bootstrap()
    updateSession(session) { it.withProfilesOf(next).copy(profilePageSaved = it.profilePageSaved + 1) }
}

private suspend fun RemoteConnection.approvalCount(profile: String): Int? =
    readOr(null) { approvedTitles(profile).size }
