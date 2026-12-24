package org.viptv.app.state

import kotlinx.serialization.Serializable
import org.viptv.engine.wire.Card

internal const val ON_THIS_DEVICE = "local"

@Serializable
data class HomeScreenOwner(val server: String, val account: String, val profile: String)

internal class HomeScreenTitle(val owner: HomeScreenOwner, val card: Card)

internal fun ApplicationController.homeScreenOwner(state: ApplicationState = mutable.value): HomeScreenOwner? {
    val profile = state.selectedProfile ?: return null
    val server = connection?.origin ?: if (local != null) ON_THIS_DEVICE else return null
    return HomeScreenOwner(server, state.home?.scope?.account_id ?: return null, profile)
}

fun ApplicationController.openHomeScreenTitle(owner: HomeScreenOwner, card: Card) {
    pendingHomeScreenTitle = HomeScreenTitle(owner, card)
    resumeHomeScreenTitle()
}

internal fun ApplicationController.resumeHomeScreenTitle(): Boolean {
    val pending = pendingHomeScreenTitle ?: return false
    val state = mutable.value
    if (state.starting) return false
    val owner = homeScreenOwner(state) ?: return false
    pendingHomeScreenTitle = null
    if (owner != pending.owner || state.newRecoveryCode != null || state.screen == Screen.RecoveryCodes) return false
    navigationRestoreJob?.cancel()
    navigate(Screen.Home, record = false)
    updateState { it.copy(navBack = emptyList(), navForward = emptyList(), detailHistory = emptyList()) }
    open(pending.card)
    return true
}
