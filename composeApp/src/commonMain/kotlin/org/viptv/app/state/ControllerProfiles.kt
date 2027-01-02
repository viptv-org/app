package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import org.viptv.app.connection.*

fun ApplicationController.selectProfile(id: String) {
    if (mutable.value.busy || mutable.value.mutations.running(MutationKind.Profile)) return
    if (mutable.value.offlinePicker) {
        if (id == mutable.value.currentProfile?.id) navigate(Screen.Downloads, record = false)
        return
    }
    if (mutable.value.profiles.any { it.id == id && it.locked }) {
        updateState { next -> next.copy(screen = Screen.ProfilePin, profileToOpen = id, leavePinFrom = null, error = null) }
        return
    }
    if (id != mutable.value.selectedProfile && householdWritesGated()) {
        askHouseholdPin("Switch profile") { openProfile(id) }
        return
    }
    val leaving = ProfileReturn(mutable.value)
    run(pending = { it.enteringHome(id) }) { openProfile(id, leaving = leaving) }
}

fun ApplicationController.submitProfilePin(pin: String) = run {
    val id = mutable.value.profileToOpen ?: throw LocalFailure("Choose a profile first.")
    if (mutable.value.leavePinFrom != null) {
        if (!validParentPin(pin)) throw LocalFailure("Enter a PIN with 4 to 8 digits.")
        openProfile(id, pin)
        return@run
    }
    if (local != null) {
        if (!requireNotNull(local).verifyProfilePin(id, pin)) throw LocalFailure("Incorrect PIN or too many attempts. Try again later.")
    } else requireNotNull(connection).unlockParent(pin)
    openProfile(id)
}

internal fun ApplicationController.beginHomeTransition(profile: String) {
    updateState { next -> next.enteringHome(profile) }
}

internal class ProfileReturn(val screen: Screen, val home: org.viptv.engine.wire.HomeSnapshot?, val homeGenres: HomeGenres?,
    val profileToOpen: String?) {
    constructor(state: ApplicationState) : this(state.screen, state.home, state.homeGenres, state.profileToOpen)
}

internal suspend fun ApplicationController.openProfile(id: String, pin: String? = null, leaving: ProfileReturn? = null) {
    endPlaybackBeside?.invoke()?.join()
    saveLeavingProgress()?.join()
    releasePlaybackSession()?.join()
    val device = local
    val result = if (device != null) {
        beginHomeTransition(id)
        device.bootstrap(id)
    } else switchRemoteProfile(id, pin, leaving) ?: return
    accept(result)
    if (device != null) {
        val start = readStart()
        val home = device.refreshHome(id)
        val continuation = device.continuation(id)
        publishRead(start) { next -> next.copy(home = home) }
        adoptContinuation(start, continuation)
    }
    resumeNavigation()
}

private suspend fun ApplicationController.switchRemoteProfile(id: String, pin: String?, leaving: ProfileReturn?): Bootstrap? {
    val remote = requireNotNull(connection)
    val from = leaving?.screen ?: mutable.value.screen
    try {
        remote.switchProfile(id, pin)
    } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
        leaving?.let { back -> updateState { next -> next.copy(screen = back.screen, home = back.home, homeGenres = back.homeGenres,
            profileToOpen = back.profileToOpen) } }
        if (failure !is RemoteFailure) throw failure
        when {
            failure.code == "leave_pin_required" -> {
                updateState { next -> next.copy(screen = Screen.ProfilePin, profileToOpen = id,
                    leavePinFrom = next.selectedProfile, error = null) }
                return null
            }
            failure.code == "leave_pin_invalid" -> throw LocalFailure("That PIN was not accepted. Try again.")
            failure.code == "parent_required" -> {
                if (from != Screen.Profiles) throw failure
                askHouseholdPin("Switch profile") { openProfile(id) }
                return null
            }
            failure.status == 429 -> throw LocalFailure("Too many PIN attempts. Try again in five minutes.")
            else -> throw failure
        }
    }
    beginHomeTransition(id)
    return remote.bootstrap()
}

fun ApplicationController.manageProfiles() { updateState { next -> next.copy(managingProfiles=true,error=null) } }

fun ApplicationController.stopManagingProfiles() { updateState { next -> next.copy(managingProfiles=false,error=null) } }

fun ApplicationController.editProfile(id: String) = updateState { next ->
    val before = (profileEdits + profileAvatarTarget(id)).fold(next.mutations) { kept, target -> if (kept.failure(target) == null) kept else kept.settled(target) }
    next.copy(screen = Screen.ProfileEdit, profileToEdit = id, error = null, mutations = before)
}

fun ApplicationController.createProfile(name: String, householdPin: String = ""): Unit = profileMutation(PROFILE_CREATE) {
    if (local == null && householdPin.isEmpty() && householdWritesGated()) {
        askHouseholdPin("Add a profile") { createProfile(name) }
        return@profileMutation
    }
    unlockHousehold(connection, householdPin)
    if (local != null) requireNotNull(local).createProfile(name) else requireNotNull(connection).createProfile(name)
    val next=local?.bootstrap() ?: requireNotNull(connection).bootstrap()
    updateState { current -> current.copy(profiles=next.profiles, profileManagement=next.profileManagement,error=null) }
}

fun ApplicationController.renameProfile(name: String, pin: String, householdPin: String = ""): Unit = profileMutation(PROFILE_RENAME) {
    val id=mutable.value.profileToEdit ?: throw LocalFailure("Choose a profile first.")
    if (local == null && householdPin.isEmpty() && householdWritesGated()) {
        askHouseholdPin("Change this profile’s name") { renameProfile(name, pin) }
        return@profileMutation
    }
    unlockHousehold(connection, householdPin)
    if (local != null) requireNotNull(local).renameProfile(id,name,pin) else requireNotNull(connection).renameProfile(id,name)
    val next=local?.bootstrap() ?: requireNotNull(connection).bootstrap()
    updateState { current -> current.copy(profiles=next.profiles, profileManagement=next.profileManagement,screen=Screen.Profiles,managingProfiles=true) }
}

fun ApplicationController.setProfileAvatar(style: String, choice: Int, pin: String, householdPin: String = ""): Unit {
    val id = mutable.value.profileToEdit ?: return
    val gated = local == null && householdPin.isEmpty() && householdWritesGated()
    val change = if (gated) AvatarChange() else avatarChange(id, style, choice)
    profileMutation(avatarAction(id), change.show, change.undo) {
        if (local == null && householdPin.isEmpty() && householdWritesGated()) {
            askHouseholdPin("Change this profile’s avatar") { setProfileAvatar(style, choice, pin) }
            return@profileMutation
        }
        unlockHousehold(connection, householdPin)
        if (local != null) requireNotNull(local).setProfileAvatar(id,style,choice,pin) else requireNotNull(connection).setProfileAvatar(id,style,choice)
        val next=local?.bootstrap() ?: requireNotNull(connection).bootstrap()
        updateState { current -> current.copy(profiles=next.profiles, profileManagement=next.profileManagement) }
    }
}

fun ApplicationController.deleteProfile(pin: String, householdPin: String = ""): Unit = profileMutation(PROFILE_DELETE) {
    val id=mutable.value.profileToEdit ?: throw LocalFailure("Choose a profile first.")
    if (local == null && householdPin.isEmpty() && householdWritesGated()) {
        askHouseholdPin("Delete this profile") { deleteProfile(pin) }
        return@profileMutation
    }
    unlockHousehold(connection, householdPin)
    if (local != null) requireNotNull(local).deleteProfile(id,pin) else requireNotNull(connection).deleteProfile(id)
    forgetProfileMemory(id)
    val next=local?.bootstrap() ?: requireNotNull(connection).bootstrap()
    if (mutable.value.selectedProfile == id) {
        progressJob?.cancel(); subtitleDiscovery?.cancel(); liveGuideJob?.cancel(); liveGuideBatchJob?.cancel()
        cancelLiveFavoriteMutations()
        releaseRemotePlayback()?.join()
        accept(next, screen = Screen.Profiles)
        updateState { next -> next.copy(managingProfiles = true) }
    } else updateState { current -> current.copy(profiles=next.profiles, profileManagement=next.profileManagement,
        screen=Screen.Profiles,managingProfiles=true,profileToEdit=null,profileToOpen=null) }
}

fun ApplicationController.setProfilePin(oldPin: String, newPin: String) = profileMutation(PROFILE_PIN) {
    val id=mutable.value.profileToEdit ?: throw LocalFailure("Choose a profile first.")
    val device = local ?: throw LocalFailure("This server uses an account parent PIN. Open Parental controls to manage it.")
    device.setProfilePin(id,oldPin,newPin)
    val next=local?.bootstrap() ?: requireNotNull(connection).bootstrap()
    updateState { current -> current.copy(profiles=next.profiles, profileManagement=next.profileManagement,screen=Screen.Profiles,managingProfiles=true) }
}

// The dialog that was confirmed names the write, so its button draws the pending state and a repeat press is dropped.
internal fun ApplicationController.profileMutation(action: String, optimistic: (ApplicationState) -> ApplicationState = { it },
    revert: (ApplicationState) -> ApplicationState = { it }, operation: suspend () -> Unit) {
    // One profile write at a time: a second dialog must not stack on, or replace, the write already running.
    if (mutable.value.mutations.running(MutationKind.Profile)) return
    mutate(profileMutationTarget(action), optimistic, revert, message = { notDone(profileNotDone(action), it) }, ownsControllerJob = true, operation = operation)
}

private fun profileNotDone(action: String) = when (action) {
    PROFILE_CREATE -> "Could not add this profile."
    PROFILE_DELETE -> "Could not delete this profile."
    else -> COULD_NOT_SAVE
}

internal class AvatarChange(val show: (ApplicationState) -> ApplicationState = { it }, val undo: (ApplicationState) -> ApplicationState = { it })

internal fun ApplicationController.avatarChange(id: String, style: String, choice: Int): AvatarChange {
    val before = mutable.value.profiles.find { it.id == id } ?: return AvatarChange()
    return AvatarChange(show = { state -> state.copy(profiles = state.profiles.map { profile ->
        if (profile.id == id) profile.copy(avatarStyle = style, avatarChoice = choice, avatarId = null) else profile }) },
        undo = { state -> state.copy(profiles = state.profiles.map { profile ->
            if (profile.id == id && profile.avatarStyle == style && profile.avatarChoice == choice)
                profile.copy(avatarStyle = before.avatarStyle, avatarChoice = before.avatarChoice, avatarId = before.avatarId) else profile }) })
}

internal fun profileMutationTarget(action: String) = MutationTarget(MutationKind.Profile, action)

internal fun avatarAction(profile: String) = "$PROFILE_AVATAR $profile"

internal fun profileAvatarTarget(profile: String) = profileMutationTarget(avatarAction(profile))

private val profileEdits get() = listOf(PROFILE_RENAME, PROFILE_PIN, PROFILE_DELETE).map(::profileMutationTarget)

internal const val PROFILE_CREATE = "Create profile"
internal const val PROFILE_RENAME = "Rename profile"
private const val PROFILE_AVATAR = "Set avatar"
internal const val PROFILE_DELETE = "Delete profile"
internal const val PROFILE_PIN = "Profile PIN"
internal const val PROFILE_LIMITS = "Profile limits"
internal const val PROFILE_KIDS = "Kids profile"

fun ApplicationController.profileSettings(section: String) {
    if (mutable.value.busy || section !in listOf("Subtitles & audio", "Parental controls")) return
    if (section == "Subtitles & audio" && mutable.value.profileToEdit != mutable.value.selectedProfile) {
        updateState { next -> next.copy(screen = Screen.Profiles, managingProfiles = false, error = null, settingsEntrySection = null) }
        return
    }
    updateState { next -> next.copy(settingsEntrySection = section) }
    navigate(Screen.Settings)
    if (section == "Subtitles & audio" && mutable.value.preferences == null) refreshPreferences()
}
