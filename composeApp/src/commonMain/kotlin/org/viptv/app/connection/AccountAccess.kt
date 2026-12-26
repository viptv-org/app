package org.viptv.app.connection

data class AccountAccess(val role: String, val manageAccount: Boolean, val manageIntegrations: Boolean? = null,
    val manageOwnAccount: Boolean? = null) {
    val member: Boolean get() = role == "member"
    private val legacyOwner: Boolean get() = role == "owner" && manageAccount
    val managesSources: Boolean get() = manageIntegrations ?: legacyOwner
    val managesOwnAccount: Boolean get() = manageOwnAccount ?: legacyOwner
    val sharesWithAllAccounts: Boolean get() = legacyOwner
}
