package org.viptv.app.state

import org.viptv.app.connection.TypedPassword

internal const val passwordChangedNotice = "Password changed. Other devices stay signed in."

internal fun ApplicationController.savePassword(password: String) {
    val username = (mutable.value.accountIdentity ?: mutable.value.accountDevices?.account)?.username ?: return
    passwordSaver.accepted(TypedPassword(username, password), formOpen = true)
}

fun ApplicationController.passwordChanged() {
    showSettingsPage(SettingsPage(accountSection))
    showNotice(passwordChangedNotice)
}
