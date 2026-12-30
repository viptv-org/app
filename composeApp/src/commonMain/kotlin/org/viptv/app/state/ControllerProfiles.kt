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

private const val PROFILE_WRITES_MILLIS = 6_000L

internal suspend fun ApplicationController.openProfile(id: String, pin: String? = null, leaving: ProfileReturn? = null) {
    saveLeavingProgress()?.join()
    releasePlaybackSession()?.join()
    finishWrites(PROFILE_WRITES_MILLIS)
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
    val session = sessionOwner()
    unlockHousehold(session.remote, householdPin)
    if (session.local != null) session.local.createProfile(name) else requireNotNull(session.remote).createProfile(name)
    val next = session.bootstrap()
    updateSession(session) { it.withProfilesOf(next) }
}

internal suspend fun SessionOwner.bootstrap(): Bootstrap = local?.bootstrap() ?: requireNotNull(remote).bootstrap()

internal fun ApplicationState.withProfilesOf(next: Bootstrap) = copy(profiles = next.profiles, profileManagement = next.profileManagement)

/** Only the page that asked for the write goes back to the list: a viewer who has left it stays where they are. */
private fun ApplicationState.leavingEditor(id: String) =
    if (screen == Screen.ProfileEdit && profileToEdit == id) copy(screen = Screen.Profiles, managingProfiles = true) else this

fun ApplicationController.renameProfile(name: String, pin: String, householdPin: String = ""): Unit = profileEdit(PROFILE_RENAME) { id ->
    if (local == null && householdPin.isEmpty() && householdWritesGated()) {
        askHouseholdPin("Change this profile’s name") { renameProfile(name, pin) }
        return@profileEdit
    }
    val session = sessionOwner()
    unlockHousehold(session.remote, householdPin)
    if (session.local != null) session.local.renameProfile(id, name, pin) else requireNotNull(session.remote).renameProfile(id, name)
    val next = session.bootstrap()
    updateSession(session) { it.withProfilesOf(next).leavingEditor(id) }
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
        val session = sessionOwner()
        unlockHousehold(session.remote, householdPin)
        if (session.local != null) session.local.setProfileAvatar(id, style, choice, pin) else requireNotNull(session.remote).setProfileAvatar(id, style, choice)
        val next = session.bootstrap()
        updateSession(session) { it.withProfilesOf(next) }
    }
}

fun ApplicationController.deleteProfile(pin: String, householdPin: String = ""): Unit = profileEdit(PROFILE_DELETE) { id ->
    if (local == null && householdPin.isEmpty() && householdWritesGated()) {
        askHouseholdPin("Delete this profile") { deleteProfile(pin) }
        return@profileEdit
    }
    val session = sessionOwner()
    unlockHousehold(session.remote, householdPin)
    if (session.local != null) session.local.deleteProfile(id, pin) else requireNotNull(session.remote).deleteProfile(id)
    forgetProfileMemory(id)
    val next = session.bootstrap()
    if (owns(session) && session.profile == id) {
        progressJob?.cancel(); subtitleDiscovery?.cancel(); liveGuideJob?.cancel(); liveGuideBatchJob?.cancel()
        releaseRemotePlayback()?.join()
        accept(next, screen = Screen.Profiles)
        updateState { next -> next.copy(managingProfiles = true) }
    } else updateSession(session) { it.withProfilesOf(next).leavingEditor(id).copy(profileToEdit = it.profileToEdit.takeIf { edited -> edited != id },
        profileToOpen = it.profileToOpen.takeIf { opened -> opened != id }) }
}

fun ApplicationController.setProfilePin(oldPin: String, newPin: String) = profileEdit(PROFILE_PIN) { id ->
    val device = local ?: throw LocalFailure("This server uses an account parent PIN. Open Parental controls to manage it.")
    val session = sessionOwner()
    device.setProfilePin(id, oldPin, newPin)
    val next = session.bootstrap()
    updateSession(session) { it.withProfilesOf(next).leavingEditor(id) }
}

private fun ApplicationController.profileEdit(action: String, operation: suspend (String) -> Unit) {
    val edited = mutable.value.profileToEdit
    profileMutation(action) { operation(edited ?: throw LocalFailure("Choose a profile first.")) }
}

// The dialog that was confirmed names the write, so its button draws the pending state and a repeat press is dropped.
internal fun ApplicationController.profileMutation(action: String, optimistic: (ApplicationState) -> ApplicationState = { it },
    revert: (ApplicationState) -> ApplicationState = { it }, operation: suspend () -> Unit) {
    // One profile write at a time: a second dialog must not stack on, or replace, the write already running.
    if (mutable.value.mutations.running(MutationKind.Profile)) return
    mutate(profileMutationTarget(action), optimistic, revert, message = { notDone(profileNotDone(action), it) }, operation = operation)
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
