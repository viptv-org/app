package org.viptv.app.state

import org.viptv.app.connection.AccountAccess

internal val ApplicationState.integrationParentBlocked: Boolean
    get() {
        val management = profileManagement ?: parentSettings
        val parent = management?.parent
        val kids = management?.profiles?.find { it.id == selectedProfile }?.kids == true
        return parent?.let { it.restricted && !it.unlocked } == true || (kids && parent?.unlocked != true)
    }

internal val ApplicationState.managesOwnIntegrations: Boolean
    get() = !integrationParentBlocked &&
        (localMode || AccountAccess(accountRole, manageAccount, manageIntegrations).managesSources)

internal fun ApplicationState.sourcesReadOnlyNote(ownerOnly: String): String =
    if (integrationParentBlocked || (!localMode && manageIntegrations == false)) parentLockedNote else ownerOnly

internal val ApplicationState.unreadSourceAccess: PartRead?
    get() = accountAccessRead.takeIf { !localMode && accountAccess == null && !integrationParentBlocked && !managesOwnIntegrations }

internal val ApplicationState.unreadProfileAccess: PartRead?
    get() = profileConfigurationRead.takeIf { !localMode && addonsLoaded && profileConfiguration == null && !integrationParentBlocked }

internal enum class OwnAccountGate { Allowed, ParentLocked, OwnerOnly }

internal const val parentLockedNote = "Unlock parental controls or switch to an adult profile to change this."

internal val ApplicationState.ownAccountGate: OwnAccountGate
    get() = when {
        integrationParentBlocked -> OwnAccountGate.ParentLocked
        localMode -> OwnAccountGate.OwnerOnly
        manageOwnAccount == false -> OwnAccountGate.ParentLocked
        AccountAccess(accountRole, manageAccount, manageIntegrations, manageOwnAccount).managesOwnAccount -> OwnAccountGate.Allowed
        else -> OwnAccountGate.OwnerOnly
    }

internal val ApplicationState.managesOwnAccount: Boolean
    get() = ownAccountGate == OwnAccountGate.Allowed

internal val ApplicationState.isServerOwner: Boolean
    get() = !localMode && accountRole == "owner"

internal val ApplicationState.sharesGatewaysWithAllAccounts: Boolean
    get() = managesOwnAccount && AccountAccess(accountRole, manageAccount).sharesWithAllAccounts

internal val ApplicationState.managesProfileIntegrations: Boolean
    get() {
        if (integrationParentBlocked || selectedProfile == null) return false
        if (localMode) return true
        val scope = profileConfiguration?.scope ?: return false
        if (scope.profile_id != selectedProfile || accountIdentity?.id?.let { it != scope.account_id } == true) return false
        if (managesOwnIntegrations) return true
        val management = profileManagement ?: parentSettings ?: return false
        return management.profiles.any { it.id == selectedProfile }
    }
