package org.viptv.app.state

import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.viptv.app.connection.*

fun ApplicationController.refreshAccountIdentity() = runOnce("Account") { loadAccountIdentity() }

private const val ACCOUNT_ACCESS = "Account access"

fun ApplicationController.refreshAccountAccess() = askAnew(ACCOUNT_ACCESS) { readAccountAccess() }

fun ApplicationController.askForAccountAccess() = askOnce(ACCOUNT_ACCESS) { readAccountAccess() }

private fun ApplicationController.readAccountAccess(): Job? {
    val remote = connection ?: return null
    val request = ++accountIdentityRequest
    updateState { it.copy(accountAccessRead = it.accountAccessRead.askedAgain()) }
    return scope.launch {
        try { readOr(null) { loadAccountIdentity(request) } }
        catch (_: RemoteFailure) { expireSession(remote, null) }
    }
}

private suspend fun ApplicationController.loadAccountIdentity(request: Long = ++accountIdentityRequest) {
    val remote = requireNotNull(connection)
    val accessEpoch = remote.accountAccessEpoch
    val profile = mutable.value.selectedProfile
    fun settle(change: (ApplicationState) -> ApplicationState) {
        if (connection === remote && accountIdentityRequest == request && remote.accountAccessEpoch == accessEpoch &&
            mutable.value.selectedProfile == profile) updateState(change)
    }
    val identity = try { remote.accountIdentity() }
        catch (error: Exception) { settle { it.copy(accountAccessRead = PartRead.Failed) }; throw error }
    settle { next -> next.copy(accountIdentity = identity,
        manageAccount = remote.accountManagementEnabled, manageIntegrations = remote.integrationManagementEnabled,
        manageOwnAccount = remote.ownAccountManagementReported, accountOwner = remote.accountOwner, accountRole = remote.accountRole,
        accountAccess = remote.accountAccess, accountAccessRead = PartRead.Reading) }
}

fun ApplicationController.refreshAccounts() = runOnce("Account") { loadAccountIdentity() }
