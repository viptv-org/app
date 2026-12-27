package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import org.viptv.app.connection.*

fun ApplicationController.refreshGateways() = runOnce("Gateways") { loadGateways() }

private suspend fun ApplicationController.loadGateways() {
    val remote = requireNotNull(connection)
    val session = sessionOwner()
    try {
        val snapshot = remote.gateways()
        if (owns(session))
            updateState { next -> next.copy(gateways = snapshot, gatewaysError = null) }
    } catch (error: CancellationException) { throw error }
    catch (error: Exception) {
        if (error is RemoteFailure && error.status == 401) throw error
        if (owns(session))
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
        val session = sessionOwner()
        requireNotNull(session.remote).updateGateway(id, enabled)
        if (owns(session)) loadGateways()
    }
}

fun ApplicationController.setGatewaySharing(id: String, shareWithAllAccounts: Boolean) {
    mutate(gatewayTarget(id, GATEWAY_SHARE_ACTION),
        optimistic = { state -> state.withGateway(id) { it.copy(share_with_all_accounts = shareWithAllAccounts) } },
        revert = { state -> state.withGateway(id) { it.copy(share_with_all_accounts = !shareWithAllAccounts) } },
        message = gatewayFailure(gatewayShareFailed)) {
        val session = sessionOwner()
        requireNotNull(session.remote).shareGateway(id, shareWithAllAccounts)
        if (owns(session)) loadGateways()
    }
}

fun ApplicationController.deleteGateway(id: String) {
    var before = emptyList<Gateway>()
    mutate(gatewayTarget(id, GATEWAY_DELETE_ACTION),
        optimistic = { state -> before = state.gateways?.items.orEmpty(); state.copy(gateways = state.gateways?.let { snapshot ->
            snapshot.copy(items = snapshot.items.filterNot { it.id == id }) }) },
        revert = { state -> state.copy(gateways = state.gateways?.let { snapshot -> snapshot.copy(items = snapshot.items.withBack(before) { it.id == id }) }) },
        message = gatewayFailure(gatewayDeleteFailed)) {
        val session = sessionOwner()
        val remote = requireNotNull(session.remote)
        removeUnlessGone("gateway_not_found") { remote.deleteGateway(id) }
        if (owns(session)) loadGateways()
    }
}

fun ApplicationController.checkGateway(id: String) = mutate(gatewayTarget(id, GATEWAY_CHECK_ACTION),
    message = gatewayFailure(gatewayCheckFailed)) {
    val session = sessionOwner()
    val result = requireNotNull(session.remote).checkGateway(id)
    updateSession(session) { next -> next.copy(gatewayChecks = next.gatewayChecks + (id to result)) }
}

fun ApplicationController.loadGatewayGrants(id: String) = run {
    publishGatewayGrants(sessionOwner(), id)
}

fun ApplicationController.grantGatewayAccess(id: String, accountId: Long, onSaved: () -> Unit = {}) =
    mutate(gatewayTarget(id, gatewayGrantTarget(accountId)),
        optimistic = { state -> state.copy(gatewayGrants = state.gatewayGrants + (id to (state.gatewayGrants[id].orEmpty() + accountId))) },
        revert = { it.copy(gatewayGrants = it.gatewayGrants + (id to it.gatewayGrants[id].orEmpty().filterNot { grant -> grant == accountId })) }) {
        val session = sessionOwner()
        requireNotNull(session.remote).grantGateway(id, accountId)
        onSaved()
        if (owns(session)) publishGatewayGrants(session, id)
    }

fun ApplicationController.revokeGatewayAccess(id: String, accountId: Long) =
    mutate(gatewayTarget(id, gatewayGrantTarget(accountId)),
        optimistic = { state -> state.copy(gatewayGrants = state.gatewayGrants + (id to state.gatewayGrants[id].orEmpty().filterNot { it == accountId })) },
        revert = { it.copy(gatewayGrants = it.gatewayGrants + (id to it.gatewayGrants[id].orEmpty() + accountId)) }) {
        val session = sessionOwner()
        requireNotNull(session.remote).revokeGateway(id, accountId)
        if (owns(session)) publishGatewayGrants(session, id)
    }

internal const val GATEWAY_ENABLE_ACTION = "Enable"
internal const val GATEWAY_DELETE_ACTION = "Delete"
internal const val GATEWAY_SHARE_ACTION = "Share"
internal const val GATEWAY_CHECK_ACTION = "Check capacity"
internal fun gatewayTarget(id: String, action: String) = MutationTarget(MutationKind.Gateway, "$id $action")
internal fun gatewayGrantTarget(accountId: Long) = "Access $accountId"

private suspend fun ApplicationController.publishGatewayGrants(session: SessionOwner, id: String) {
    val grants = requireNotNull(session.remote).gatewayGrants(id)
    updateSession(session) { next -> next.copy(gatewayGrants = next.gatewayGrants + (id to grants.items.map { it.account_id })) }
}

fun ApplicationController.openGatewaysSettings() {
    if (!mutable.value.settingsSectionListed("Gateways")) return
    updateState { it.copy(settingsEntrySection = "Gateways", settingsPage = null) }
    navigate(Screen.Settings)
}

internal fun ApplicationController.openGatewaysLink(): (() -> Unit)? =
    ::openGatewaysSettings.takeIf { mutable.value.settingsSectionListed("Gateways") }