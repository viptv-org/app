package org.viptv.app.state

import org.viptv.app.components.ServerMessages
import org.viptv.app.connection.*

internal const val SIGN_IN_AGAIN = "Save your recovery code, then sign in again."

fun ApplicationController.registerAccount(origin: String, username: String, name: String, password: String) =
    accountEntry(origin, username, name, password, null)

fun ApplicationController.recoverAccount(origin: String, username: String, code: String, password: String) =
    accountEntry(origin, username, null, password, code)

private fun ApplicationController.accountEntry(origin: String, username: String, name: String?, password: String, code: String?) {
    if (mutable.value.busy || mutable.value.recoveryKit != null || heldSession.value?.server?.restricted == true) return
    run {
        if (!validAccountUsername(username)) throw LocalFailure("Use a username with letters, numbers, dots, hyphens, underscores or @.")
        if (!validNewPassword(password)) throw LocalFailure("Choose a longer password, within the server’s password limit.")
        if (name != null && (name.trim().isEmpty() || name.trim().encodeToByteArray().size > 80)) throw LocalFailure("Enter a shorter display name.")
        if (code != null && (code.trim().isEmpty() || code.length > 256)) throw LocalFailure("Enter your account recovery code.")
        val browser = connection?.browserSession ?: (browserOrigin() != null)
        if (code != null && !browser) throw LocalFailure("Recover accounts through your server’s web sign-in page.")
        val created = connection == null
        val remote = connection ?: (if (browser) RemoteConnection(origin, sessionStore = sessionStore) else remoteFactory(origin, signInStore()))
            .also { connection = it }
        if (browser && !remote.browserSession) throw LocalFailure("Create or recover accounts through your server’s web sign-in page.")
        val owner = generation
        try {
            val kit = if (code == null) remote.registerAccount(username, requireNotNull(name), password)
                else remote.recoverAccount(username, code, password)
            if (!browser) passwordSaver.accepted(TypedPassword(username.trim(), password), formOpen = true)
            releaseHeldSession()
            if (connection === remote && generation == owner) mutable.value = ApplicationState(
                screen = Screen.RecoveryCodes, recoveryKit = kit, busy = true,
                profileSetup = name?.let { ProfileSetup(ProfileSetupPurpose.FirstProfile, it.trim()) })
        } catch (failure: Exception) {
            if (created && !browser && connection === remote) { connection = null; remote.close() }
            if (failure !is RemoteFailure) throw failure
            if (!browser && code == null && failure.status == 404) runCatching { openAccountAuthorization(origin) }
            throw LocalFailure(when {
                failure.status == 409 -> USERNAME_TAKEN
                failure.status == 401 -> "The username and recovery code did not match."
                failure.status == 429 -> "Too many attempts. Wait a moment and try again."
                failure.status == 404 && !browser -> "Create accounts through your server’s web sign-in page."
                else -> ServerMessages.human(failure.message, ServerMessages.GENERIC)
            })
        }
    }
}

fun ApplicationController.finishAccountEntry() {
    if (mutable.value.busy || mutable.value.recoveryKit == null) return
    run {
        val remote = requireNotNull(connection)
        val owner = generation
        val result = try { remote.bootstrap() } catch (failure: RemoteFailure) {
            throw LocalFailure(if (failure.status == 401) SIGN_IN_AGAIN else ServerMessages.human(failure.message, ServerMessages.GENERIC))
        }
        if (connection === remote && generation == owner) {
            val name = mutable.value.profileSetup?.name.orEmpty()
            accept(result)
            val setup = mutable.value.profileSetup
            if (result.selected == null && (setup != null || result.profiles.isEmpty()))
                updateState { it.copy(profileSetup = (setup ?: ProfileSetup(ProfileSetupPurpose.FirstProfile)).let { next ->
                    if (next.name.isBlank()) next.copy(name = name) else next }) }
        }
    }
}

