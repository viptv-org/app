package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.viptv.app.connection.AccountIdentity
import org.viptv.app.connection.RecoveryKit
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.adminSettings
import org.viptv.app.connection.ownerRequiredCode
import org.viptv.app.connection.updateAdminSettings

internal const val accountSection = "Account"
internal const val newRecoveryCodeSection = "Recovery code"
internal const val displayNameSavedNotice = "Display name saved."
internal const val recoveryCodeReplacedNotice = "New recovery code saved. Your old code no longer works."
internal const val recoveryCodeUnsavedWarning = "Tick “I saved this code” first. It won't be shown again."
internal val ALLOW_NEW_ACCOUNTS_TARGET = MutationTarget(MutationKind.Account, "Allow new accounts")
internal const val allowNewAccountsOnNote = "Anyone who can reach this server can create an account."
internal const val allowNewAccountsOffNote = "Nobody can create a new account on this server."
internal const val allowNewAccountsUnread = "Could not load this setting."
internal const val allowNewAccountsFailed = "Could not change who can create accounts."
internal const val allowNewAccountsOwnerOnly = "Only the server owner can do this."

internal fun usernameChangedNotice(username: String) = "Username changed to @$username."

data class NewRecoveryCode(val kit: RecoveryKit, val saved: Boolean = false, val warned: Boolean = false)

internal fun ApplicationController.accountChanged(identity: AccountIdentity, notice: String) {
    updateState { state ->
        val security = identity.security ?: state.accountIdentity?.security
        val updated = identity.copy(security = security)
        state.copy(accountIdentity = updated,
            accountDevices = state.accountDevices?.let { it.copy(account = it.account.copy(name = updated.name, username = updated.username)) })
    }
    showNotice(notice)
}

internal fun ApplicationController.showNewRecoveryCode(kit: RecoveryKit) {
    updateState { state ->
        state.copy(newRecoveryCode = NewRecoveryCode(kit),
            accountIdentity = state.accountIdentity?.let { identity ->
                identity.copy(security = identity.security?.copy(recoveryCodeSet = true, recoveryGeneratedAt = null)) })
    }
    showSettingsPage(SettingsPage(newRecoveryCodeSection))
}

fun ApplicationController.newRecoveryCodeSaved(saved: Boolean) {
    updateState { state -> state.copy(newRecoveryCode = state.newRecoveryCode?.copy(saved = saved, warned = state.newRecoveryCode.warned && !saved)) }
}

fun ApplicationController.leaveNewRecoveryCode() {
    val code = mutable.value.newRecoveryCode ?: return
    if (!code.saved) { updateState { it.copy(newRecoveryCode = code.copy(warned = true)) }; return }
    finishNewRecoveryCode()
    showSettingsPage(SettingsPage(accountSection))
}

private fun ApplicationController.finishNewRecoveryCode() {
    updateState { it.copy(newRecoveryCode = null) }
    showNotice(recoveryCodeReplacedNotice)
    refreshAccountAccess()
}

internal fun ApplicationController.holdsUnsavedRecoveryCode(page: SettingsPage): Boolean {
    val code = mutable.value.newRecoveryCode ?: return false
    if (page.section == newRecoveryCodeSection) return false
    if (code.saved) { finishNewRecoveryCode(); return false }
    updateState { it.copy(newRecoveryCode = code.copy(warned = true)) }
    return true
}

internal fun allowNewAccountsFailureMessage(error: Exception): String =
    if (error is RemoteFailure && error.code == ownerRequiredCode) allowNewAccountsOwnerOnly
    else couldNot(allowNewAccountsFailed, error)

fun ApplicationController.refreshAdminServerSettings() = askOnce("Admin settings") { loadAdminServerSettings(); adminSettingsJob }

private fun ApplicationController.loadAdminServerSettings() {
    val remote = connection ?: return
    if (mutable.value.localMode || !mutable.value.isServerOwner) return
    if (mutable.value.mutations.isPending(ALLOW_NEW_ACCOUNTS_TARGET)) return
    val request = ++adminSettingsRequest
    val accessEpoch = remote.accountAccessEpoch
    adminSettingsJob?.cancel()
    updateState { it.copy(serverRegistrationAsked = it.serverRegistrationUnread) }
    adminSettingsJob = scope.launch {
        var failed = false
        val settings = try { remote.adminSettings() }
        catch (error: CancellationException) { throw error }
        catch (failure: RemoteFailure) {
            if (failure.sessionExpired) return@launch expireSession(remote, null)
            failed = true
            null
        }
        catch (_: Exception) { failed = true; null }
        if (connection === remote && adminSettingsRequest == request) updateState { next ->
            when {
                failed -> next.copy(serverRegistrationAsked = false, serverRegistrationUnread = next.serverRegistrationEnabled == null)
                remote.accountAccessEpoch != accessEpoch || next.mutations.isPending(ALLOW_NEW_ACCOUNTS_TARGET) ->
                    next.copy(serverRegistrationAsked = false)
                else -> next.copy(
                    serverRegistrationEnabled = settings?.registrationEnabled,
                    serverRegistrationUnread = false, serverRegistrationAsked = false,
                    registrationEnabled = settings?.registrationEnabled ?: next.registrationEnabled,
                )
            }
        }
    }
}

fun ApplicationController.setAllowNewAccounts(enabled: Boolean) {
    if (connection == null || mutable.value.localMode || !mutable.value.isServerOwner) return
    val before = mutable.value.serverRegistrationEnabled ?: return
    if (before == enabled || mutable.value.mutations.isPending(ALLOW_NEW_ACCOUNTS_TARGET)) return
    ++adminSettingsRequest
    mutate(
        ALLOW_NEW_ACCOUNTS_TARGET,
        optimistic = { it.copy(serverRegistrationEnabled = enabled) },
        revert = { it.copy(serverRegistrationEnabled = before) },
        message = ::allowNewAccountsFailureMessage,
    ) {
        val remote = requireNotNull(connection)
        val saved = remote.updateAdminSettings(enabled)
        if (connection === remote) {
            updateState {
                it.copy(
                    serverRegistrationEnabled = saved.registrationEnabled,
                    registrationEnabled = saved.registrationEnabled,
                )
            }
        }
    }
}
