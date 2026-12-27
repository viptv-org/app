package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import org.viptv.app.connection.*

fun ApplicationController.refreshGateways() = runOnce("Gateways") { loadGateways() }

private suspend fun ApplicationController.loadGateways() {
    val remote = requireNotNull(connection)
    val owner = generation
    try {
        val snapshot = remote.gateways()
        if (connection === remote && generation == owner)
            updateState { next -> next.copy(gateways = snapshot, gatewaysError = null) }
    } catch (error: CancellationException) { throw error }
    catch (error: Exception) {
        if (error is RemoteFailure && error.status == 401) throw error
        if (connection === remote && generation == owner)
            updateState { next -> next.copy(gatewaysError =
                if (error is RemoteFailure && error.status == 403) error.message else "Could not load gateways. Try again.") }
    }
}

private fun ApplicationState.withGateway(id: String, change: (Gateway) -> Gateway) = copy(gateways = gateways?.let { snapshot ->
    snapshot.copy(items = snapshot.items.map { if (it.id == id) change(it) else it }) })

private fun gatewayFailure(what: String): (Exception) -> String = { error ->
    (error as? RemoteFailure)?.let { gatewayCodeMessage(it.code) } ?: couldNot(what, error)
}

fun ApplicationController.setGatewayEnabled(id: String, enabled: Boolean) {
    mutate(gatewayTarget(id, GATEWAY_ENABLE_ACTION),
        optimistic = { state -> state.withGateway(id) { it.copy(enabled = enabled) } },
        revert = { state -> state.withGateway(id) { it.copy(enabled = !enabled) } },
        message = gatewayFailure(gatewayChangeFailed)) {
        val remote = requireNotNull(connection)
        remote.updateGateway(id, enabled)
        loadGateways()
    }
}

fun ApplicationController.setGatewaySharing(id: String, shareWithAllAccounts: Boolean) {
    mutate(gatewayTarget(id, GATEWAY_SHARE_ACTION),
        optimistic = { state -> state.withGateway(id) { it.copy(share_with_all_accounts = shareWithAllAccounts) } },
        revert = { state -> state.withGateway(id) { it.copy(share_with_all_accounts = !shareWithAllAccounts) } },
        message = gatewayFailure(gatewayShareFailed)) {
        val remote = requireNotNull(connection)
        remote.shareGateway(id, shareWithAllAccounts)
        loadGateways()
    }
}

fun ApplicationController.deleteGateway(id: String) {
    var before = emptyList<Gateway>()
    mutate(gatewayTarget(id, GATEWAY_DELETE_ACTION),
        optimistic = { state -> before = state.gateways?.items.orEmpty(); state.copy(gateways = state.gateways?.let { snapshot ->
            snapshot.copy(items = snapshot.items.filterNot { it.id == id }) }) },
        revert = { state -> state.copy(gateways = state.gateways?.let { snapshot -> snapshot.copy(items = snapshot.items.withBack(before) { it.id == id }) }) },
        message = gatewayFailure(gatewayDeleteFailed)) {
        val remote = requireNotNull(connection)
        removeUnlessGone("gateway_not_found") { remote.deleteGateway(id) }
        loadGateways()
    }
}

fun ApplicationController.checkGateway(id: String) = mutate(gatewayTarget(id, GATEWAY_CHECK_ACTION),
    message = gatewayFailure(gatewayCheckFailed)) {
    val remote = requireNotNull(connection)
    val result = remote.checkGateway(id)
    updateState { next -> next.copy(gatewayChecks = next.gatewayChecks + (id to result)) }
}

fun ApplicationController.loadGatewayGrants(id: String) = run {
    val remote = requireNotNull(connection)
    publishGatewayGrants(remote, id)
}

fun ApplicationController.grantGatewayAccess(id: String, accountId: Long, onSaved: () -> Unit = {}) =
    mutate(gatewayTarget(id, gatewayGrantTarget(accountId)),
        optimistic = { state -> state.copy(gatewayGrants = state.gatewayGrants + (id to (state.gatewayGrants[id].orEmpty() + accountId))) },
        revert = { it.copy(gatewayGrants = it.gatewayGrants + (id to it.gatewayGrants[id].orEmpty().filterNot { grant -> grant == accountId })) }) {
        val remote = requireNotNull(connection)
        remote.grantGateway(id, accountId)
        onSaved()
        publishGatewayGrants(remote, id)
    }

fun ApplicationController.revokeGatewayAccess(id: String, accountId: Long) =
    mutate(gatewayTarget(id, gatewayGrantTarget(accountId)),
        optimistic = { state -> state.copy(gatewayGrants = state.gatewayGrants + (id to state.gatewayGrants[id].orEmpty().filterNot { it == accountId })) },
        revert = { it.copy(gatewayGrants = it.gatewayGrants + (id to it.gatewayGrants[id].orEmpty() + accountId)) }) {
        val remote = requireNotNull(connection)
        remote.revokeGateway(id, accountId)
        publishGatewayGrants(remote, id)
    }

internal const val GATEWAY_ENABLE_ACTION = "Enable"
internal const val GATEWAY_DELETE_ACTION = "Delete"
internal const val GATEWAY_SHARE_ACTION = "Share"
internal const val GATEWAY_CHECK_ACTION = "Check capacity"
internal fun gatewayTarget(id: String, action: String) = MutationTarget(MutationKind.Gateway, "$id $action")
internal fun gatewayGrantTarget(accountId: Long) = "Access $accountId"

private suspend fun ApplicationController.publishGatewayGrants(remote: RemoteConnection, id: String) {
    val grants = remote.gatewayGrants(id)
    updateState { next -> next.copy(gatewayGrants = next.gatewayGrants + (id to grants.items.map { it.account_id })) }
}

fun ApplicationController.openGatewaysSettings() {
    if (!mutable.value.settingsSectionListed("Gateways")) return
    updateState { it.copy(settingsEntrySection = "Gateways", settingsPage = null) }
    navigate(Screen.Settings)
}

internal fun ApplicationController.openGatewaysLink(): (() -> Unit)? =
    ::openGatewaysSettings.takeIf { mutable.value.settingsSectionListed("Gateways") }