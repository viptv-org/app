package org.viptv.app.state

import org.viptv.app.connection.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin

fun ApplicationController.refreshParentControls() = runOnce("Parental controls") {
    updateState { next -> next.copy(parentSettingsNotice = null) }
    val operation = generation
    parentRequest { remote ->
        if (mutable.value.policyRefreshNeeded) {
            val profile = mutable.value.selectedProfile
            val snapshot = remote.bootstrapWholeHome()
            if (connection === remote && generation == operation && mutable.value.selectedProfile == profile)
                refreshSnapshot(snapshot, busy = true)
            snapshot.profileManagement ?: remote.profileManagement()
        } else remote.profileManagement()
    }
}

fun ApplicationController.unlockParentControls(pin: String) {
    if (mutable.value.busy) return
    run {
        if (!validParentPin(pin)) throw LocalFailure("Enter a PIN with 4 to 8 digits.")
        parentRequest("Parent access unlocked temporarily.", "The parent PIN was not accepted. Check it and try again.") { remote ->
            remote.unlockParent(pin)
            remote.profileManagement()
        }
        refreshAccountAccess()
    }
}

fun ApplicationController.changeParentPin(current: String, next: String) {
    val before = mutable.value
    mutate(preferenceTarget(PARENT_PIN_TARGET),
        revert = { it.copy(parentControls = before.parentControls, parentSettings = before.parentSettings) },
        prepare = {
            val status = it.parentSettings?.parent ?: throw LocalFailure("Refresh parental controls first.")
            if (status.pin_configured && !validParentPin(current)) throw LocalFailure("Enter the current parent PIN.")
            if (next.isNotEmpty() && !validParentPin(next)) throw LocalFailure("Use 4 to 8 digits for the new PIN.")
            if (next.isEmpty() && it.parentSettings?.profiles.orEmpty().any { profile -> profile.kids })
                throw LocalFailure("Turn off kids restrictions on every profile before removing the parent PIN.")
        },
        ownsControllerJob = true) {
        parentRequest(if (next.isEmpty()) "Parent PIN removed." else "Parent PIN saved.", "The current parent PIN was not accepted. Check it and try again.") { remote ->
            remote.saveParentPin(current, next)
            remote.profileManagement()
        }
    }
}

internal const val PARENT_PIN_TARGET = "Household PIN"

internal const val householdPinOwnerOnly = "Only the account owner can change household settings."

internal fun ApplicationController.householdWritesGated(): Boolean {
    val parent = mutable.value.profileManagement?.parent ?: return false
    return connection != null && parent.restricted && parent.pin_configured && !parent.unlocked
}

internal fun ApplicationController.askHouseholdPin(title: String, write: suspend () -> Unit) {
    householdPinAction = write
    updateState { it.copy(householdPinTitle = title, error = null, errorCode = null) }
}

fun ApplicationController.submitHouseholdPin(pin: String) {
    val write = householdPinAction ?: return
    if (!validParentPin(pin)) throw LocalFailure("Enter a PIN with 4 to 8 digits.")
    run {
        val remote = connection ?: throw LocalFailure("Connect to your account to change this profile.")
        remote.unlockParent(pin)
        val management = remote.profileManagement()
        householdPinAction = null
        updateState { it.copy(householdPinTitle = null, profileManagement = management,
            parentSettings = management, profiles = management.cards()) }
        write()
    }
}

fun ApplicationController.cancelHouseholdPin() {
    householdPinAction = null
    updateState { it.copy(householdPinTitle = null, error = null, errorCode = null) }
}

fun ApplicationController.changeKidsPolicy(profile: String, policy: KidsPolicy) {
    val before = mutable.value
    mutate(preferenceTarget(kidsPolicyTarget(profile)),
        optimistic = { state -> state.copy(parentControls = state.parentControls +
            (profile to (state.parentControls[profile] ?: ParentProfileControls()).copy(policy = policy))) },
        revert = { it.copy(parentControls = before.parentControls, parentSettings = before.parentSettings) },
        prepare = {
            val settings = it.parentSettings ?: throw LocalFailure("Refresh parental controls first.")
            if (settings.profiles.none { existing -> existing.id == profile }) throw LocalFailure("Choose one of this account’s profiles.")
            if (policy.enabled && !settings.parent.pin_configured) throw LocalFailure("Set a parent PIN before enabling kids restrictions.")
            if (policy.max_age !in 0..17) throw LocalFailure("Choose an age between 0 and 17.")
            val ratings = it.parentControls[profile]?.policy?.ratings
            if (policy.movie_rating != null && ratings != null && ratings.movie.none { limit -> limit.label == policy.movie_rating })
                throw LocalFailure("Choose one of the movie rating limits this server offers.")
            if (policy.series_rating != null && ratings != null && ratings.series.none { limit -> limit.label == policy.series_rating })
                throw LocalFailure("Choose one of the series rating limits this server offers.")
        },
        ownsControllerJob = true) {
        val operation = generation
        var saved: KidsPolicy? = null
        parentRequest("Profile restrictions saved.") { remote ->
            if (mutable.value.selectedProfile == profile) {
                invalidatePolicyContent()
            }
            saved = remote.saveKidsPolicy(profile, policy)
            if (mutable.value.selectedProfile == profile) {
                val snapshot = remote.bootstrapWholeHome()
                if (connection === remote && generation == operation && mutable.value.selectedProfile == profile)
                    refreshSnapshot(snapshot, busy = true)
                snapshot.profileManagement ?: remote.profileManagement()
            } else remote.profileManagement()
        }
        saved?.let { written ->
            updateState { next -> next.copy(parentControls = next.parentControls +
                (profile to (next.parentControls[profile] ?: ParentProfileControls()).copy(policy = written))) }
        }
    }
}

fun ApplicationController.changeProfileLeavePin(profile: String, current: String, next: String) {
    val before = mutable.value
    mutate(preferenceTarget(leavePinTarget(profile)),
        optimistic = { state -> state.copy(parentControls = state.parentControls +
            (profile to (state.parentControls[profile] ?: ParentProfileControls()).copy(leavePin = next.isNotEmpty()))) },
        revert = { it.copy(parentControls = before.parentControls, parentSettings = before.parentSettings) },
        prepare = {
            val settings = it.parentSettings ?: throw LocalFailure("Refresh parental controls first.")
            if (settings.profiles.none { existing -> existing.id == profile }) throw LocalFailure("Choose one of this account’s profiles.")
            if (!settings.profilePinAvailable) throw LocalFailure("This server does not support a PIN for leaving a profile.")
            if (it.parentControls[profile]?.leavePin != false && !validParentPin(current))
                throw LocalFailure("Enter the profile’s current PIN.")
            if (next.isNotEmpty() && !validParentPin(next)) throw LocalFailure("Use 4 to 8 digits for the new PIN.")
        },
        ownsControllerJob = true) {
        parentRequest(if (next.isEmpty()) "Leave PIN removed." else "Leave PIN saved.",
            "The current PIN for this profile was not accepted. Check it and try again.") { remote ->
            remote.saveProfilePin(profile, current, next)
            remote.profileManagement()
        }
    }
}

internal fun kidsPolicyTarget(profile: String) = "Restrictions $profile"
internal fun leavePinTarget(profile: String) = "Leave PIN $profile"

private suspend fun ApplicationController.parentRequest(notice: String? = null, forbidden: String = "Unlock parental controls and try again.",
    action: suspend (RemoteConnection) -> ProfileManagement) {
    val remote = connection ?: throw LocalFailure("Connect to your account to manage parental controls.")
    val owner = generation
    try {
        val result = action(remote)
        val controls = loadParentControls(remote, result)
        if (connection === remote && generation == owner) updateState { next -> next.copy(
            parentSettings = result, parentSettingsNotice = notice, parentControls = controls,
            parentSettingsSaved = next.parentSettingsSaved + if (notice != null) 1 else 0,
            profiles = result.cards(), profileManagement = result) }
    } catch (failure: RemoteFailure) {
        val refreshed = if (failure.status in setOf(403, 409)) try { remote.profileManagement() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            else mutable.value.parentSettings
        if (connection === remote && generation == owner) updateState { next -> next.copy(parentSettingsNotice = null,
            parentSettings = refreshed) }
        if (failure.status == 403) {
            throw LocalFailure(if (failure.code == "owner_required") householdPinOwnerOnly else forbidden)
        }
        if (failure.status == 409) throw LocalFailure("These settings changed. Check the current profile restrictions and try again.")
        throw failure
    }
}

internal suspend fun ApplicationController.loadParentControls(remote: RemoteConnection,
    management: ProfileManagement): Map<String, ParentProfileControls> {
    if (management.parent.restricted && !management.parent.unlocked) return mutable.value.parentControls
    val pins = management.profilePinAvailable
    val current = mutable.value.parentControls
    return management.profiles.associate { profile ->
        val previous = current[profile.id]
        val policy = try { remote.kidsPolicy(profile.id) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { previous?.policy }
        val leavePin = if (!pins) null else try { remote.profilePin(profile.id).configured }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { previous?.leavePin }
        profile.id to ParentProfileControls(policy, leavePin)
    }
}

internal suspend fun ApplicationController.invalidatePolicyContent() {
    libraryHydration?.cancelAndJoin(); libraryHydration = null
    libraryImportRefresh?.cancelAndJoin(); libraryImportRefresh = null
    calendarReread?.cancelAndJoin(); calendarReread = null
    liveGuideJob?.cancelAndJoin(); liveGuideJob = null
    liveGuideBatchJob?.cancelAndJoin(); liveGuideBatchJob = null
    cancelDiscoveryMediaTypesRefresh()
    cancelDetailPaging()
    dropListedTitles()
    val current = mutable.value
    mutable.value = current.keepShell().copy(screen = Screen.Settings, selectedProfile = current.selectedProfile,
        profiles = current.profiles, profileManagement = current.profileManagement,
        parentSettings = current.parentSettings, parentControls = current.parentControls,
        parentTitles = current.parentTitles, parentSettingsSaved = current.parentSettingsSaved,
        busy = true, policyRefreshNeeded = true, listingRules = current.listingRules)
}
