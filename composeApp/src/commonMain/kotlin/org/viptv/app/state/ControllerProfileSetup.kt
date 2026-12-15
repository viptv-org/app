package org.viptv.app.state

import org.viptv.app.connection.ProfileSetupNeed
import org.viptv.app.connection.completeProfile
import org.viptv.app.connection.createProfile
import org.viptv.app.features.entry.DEFAULT_AVATAR
import org.viptv.app.features.entry.ProfileLimit

enum class ProfileSetupStep { Name, Avatar }

enum class ProfileSetupPurpose { FirstProfile, AddProfile }

data class ProfileSetup(
    val purpose: ProfileSetupPurpose,
    val name: String = "",
    val step: ProfileSetupStep = ProfileSetupStep.Name,
    val avatarStyle: String? = null,
    val avatarChoice: Int? = null,
    val profileId: String? = null,
) {
    val canGoBack get() = step == ProfileSetupStep.Avatar || purpose == ProfileSetupPurpose.AddProfile
}

internal const val PROFILE_SETUP = "Save profile"
internal const val PROFILE_NAME_LIMIT = 80

internal fun profileNameError(name: String): String? = when {
    name.isBlank() -> "Enter a name."
    name.trim().length > PROFILE_NAME_LIMIT -> "Use at most 80 characters."
    else -> null
}

internal fun ProfileSetupNeed.firstProfileSetup() = ProfileSetup(ProfileSetupPurpose.FirstProfile, name, profileId = profileId)

fun ApplicationController.beginAddProfile() {
    val state = mutable.value
    if (state.busy || state.mutations.running(MutationKind.Profile) || state.profiles.size >= ProfileLimit) return
    updateState { it.copy(profileSetup = ProfileSetup(ProfileSetupPurpose.AddProfile), managingProfiles = false, error = null) }
}

fun ApplicationController.nameProfileSetup(name: String) {
    val setup = mutable.value.profileSetup ?: return
    if (profileNameError(name) != null) return
    updateState { it.copy(profileSetup = setup.copy(name = name.trim(), step = ProfileSetupStep.Avatar), error = null) }
}

fun ApplicationController.pickProfileSetupAvatar(style: String, choice: Int) {
    val setup = mutable.value.profileSetup ?: return
    updateState { it.copy(profileSetup = setup.copy(avatarStyle = style, avatarChoice = choice)) }
}

fun ApplicationController.backProfileSetup() {
    val setup = mutable.value.profileSetup ?: return
    if (mutable.value.mutations.running(MutationKind.Profile)) return
    when {
        setup.step == ProfileSetupStep.Avatar -> updateState { it.copy(profileSetup = setup.copy(step = ProfileSetupStep.Name), error = null) }
        setup.purpose == ProfileSetupPurpose.AddProfile -> updateState { it.copy(profileSetup = null, error = null) }
    }
}

fun ApplicationController.finishProfileSetup(skip: Boolean = false, householdPin: String = ""): Unit = profileMutation(PROFILE_SETUP) {
    val setup = mutable.value.profileSetup ?: return@profileMutation
    val style = setup.avatarStyle.takeUnless { skip } ?: DEFAULT_AVATAR.style
    val choice = setup.avatarChoice.takeUnless { skip } ?: DEFAULT_AVATAR.choice
    if (setup.purpose == ProfileSetupPurpose.AddProfile && local == null && householdPin.isEmpty() && householdWritesGated()) {
        askHouseholdPin("Add a profile") { finishProfileSetup(skip) }
        return@profileMutation
    }
    unlockHousehold(connection, householdPin)
    val device = local
    val id = if (device != null) {
        setup.profileId?.also {
            device.renameProfile(it, setup.name, "")
            device.setProfileAvatar(it, style, choice, "")
        } ?: device.createProfile(setup.name, style, choice).id
    } else {
        val remote = requireNotNull(connection)
        setup.profileId?.also { remote.completeProfile(it, setup.name, style, choice) } ?: remote.createProfile(setup.name, style, choice)
    }
    if (setup.purpose == ProfileSetupPurpose.AddProfile || id == null) {
        val next = device?.bootstrap() ?: requireNotNull(connection).bootstrap()
        updateState { it.copy(profiles = next.profiles, profileManagement = next.profileManagement, profileSetup = null,
            screen = Screen.Profiles, error = null) }
        return@profileMutation
    }
    updateState { it.copy(profileSetup = setup.copy(profileId = id, avatarStyle = style, avatarChoice = choice)) }
    openProfile(id)
}
