package org.viptv.app.state

import org.viptv.app.connection.AccountIdentity
import org.viptv.app.connection.RecoveryKit

internal const val accountSection = "Account"
internal const val newRecoveryCodeSection = "Recovery code"
internal const val displayNameSavedNotice = "Display name saved."
internal const val recoveryCodeReplacedNotice = "New recovery code saved. Your old code no longer works."
internal const val recoveryCodeUnsavedWarning = "Tick “I saved this code” first. It won't be shown again."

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
