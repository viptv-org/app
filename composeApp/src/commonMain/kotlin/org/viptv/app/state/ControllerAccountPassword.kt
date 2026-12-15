package org.viptv.app.state

internal const val passwordChangedNotice = "Password changed. Other devices stay signed in."

fun ApplicationController.passwordChanged() {
    showSettingsPage(SettingsPage(accountSection))
    showNotice(passwordChangedNotice)
}
