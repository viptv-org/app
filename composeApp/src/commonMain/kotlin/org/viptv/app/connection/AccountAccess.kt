package org.viptv.app.connection

import kotlinx.serialization.json.*

data class AccountAccess(val role: String, val manageAccount: Boolean, val manageIntegrations: Boolean? = null,
    val manageOwnAccount: Boolean? = null) {
    val member: Boolean get() = role == "member"
    private val accountSession: Boolean get() = role == "owner" || role == "member"
    private val legacyOwner: Boolean get() = role == "owner" && manageAccount
    val managesSources: Boolean get() = accountSession && (manageIntegrations ?: legacyOwner)
    val managesOwnAccount: Boolean get() = accountSession && (manageOwnAccount ?: legacyOwner)
    val sharesWithAllAccounts: Boolean get() = legacyOwner
}

internal suspend fun RemoteConnection.accountAccess(): AccountAccess {
    val value = identityCall()
    val account = value["account"]?.jsonObject ?: throw RemoteFailure(502, "The server did not provide account information.")
    val role = value["role"]?.jsonPrimitive?.contentOrNull ?: account["role"]?.jsonPrimitive?.contentOrNull ?: "member"
    val manage = value["capabilities"]?.jsonObject?.get("manage_account")?.jsonPrimitive?.booleanOrNull
    val integrations = value["capabilities"]?.jsonObject?.get("manage_integrations")?.jsonPrimitive?.booleanOrNull
    val own = value["capabilities"]?.jsonObject?.get("manage_own_account")?.jsonPrimitive?.booleanOrNull
    return AccountAccess(role, manage ?: true, integrations, own)
}
